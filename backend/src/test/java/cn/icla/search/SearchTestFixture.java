package cn.icla.search;

import cn.icla.common.AuthContext;
import cn.icla.common.Db;
import cn.icla.common.Ids;
import cn.icla.common.Json;
import cn.icla.common.RequestContext;
import cn.icla.common.Text;
import cn.icla.common.Times;
import cn.icla.config.IclaProperties;
import cn.icla.security.RateLimiter;
import cn.icla.service.AccessService;
import cn.icla.web.GlobalExceptionHandler;
import org.flywaydb.core.Flyway;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.concurrent.atomic.AtomicInteger;

/**
 * Fresh in-memory H2 (MySQL mode) database + real Flyway schema, real services and a standalone
 * MockMvc (controller + real GlobalExceptionHandler) per test. No Spring context is started, so
 * this test is independent of other modules' in-progress beans.
 */
final class SearchTestFixture {
    static final String SPACE = "local-hash-1024";
    private static final AtomicInteger DB_SEQ = new AtomicInteger();

    static final String TEACHER_ID = id(1);
    static final String STUDENT_ID = id(2);
    static final String OUTSIDER_ID = id(3);
    static final String ADMIN_ID = id(4);

    static final String COURSE_ID = id(11);
    static final String OTHER_COURSE_ID = id(12);
    static final String DISABLED_COURSE_ID = id(13);

    static final String KB_A = id(21);
    static final String KB_B = id(22);
    static final String KB_OTHER = id(23);
    static final String KB_DELETED = id(24);

    static String id(int n) {
        return String.format("0190c0de-%04x-7000-8000-%012x", n, n);
    }

    final JdbcTemplate jdbc;
    final Db db;
    final IclaProperties props;
    final TextAnalyzer analyzer;
    final EmbeddingService embeddings;
    final HybridRanker ranker;
    final ChunkRepository repository;
    final SearchScopeBuilder scopeBuilder;
    final AccessService access;
    final RateLimiter rateLimiter;
    final SnippetBuilder snippets;
    final SearchService searchService;
    final RetrievalService retrievalService;
    final MockMvc mockMvc;

    SearchTestFixture() {
        String dbName = "icla_search_" + DB_SEQ.incrementAndGet() + "_" + Long.toHexString(System.nanoTime());
        DriverManagerDataSource ds = new DriverManagerDataSource();
        ds.setDriverClassName("org.h2.Driver");
        ds.setUrl("jdbc:h2:mem:" + dbName
                + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;CASE_INSENSITIVE_IDENTIFIERS=TRUE;DB_CLOSE_DELAY=-1");
        ds.setUsername("sa");
        ds.setPassword("");
        Flyway.configure().dataSource(ds).locations("classpath:db/migration").load().migrate();
        jdbc = new JdbcTemplate(ds);
        db = new Db(jdbc);
        props = new IclaProperties();
        analyzer = new TextAnalyzer();
        embeddings = new EmbeddingService(analyzer);
        ranker = new HybridRanker(analyzer, embeddings, props);
        repository = new ChunkRepository(db);
        scopeBuilder = new SearchScopeBuilder(repository);
        access = new AccessService(db);
        rateLimiter = new RateLimiter();
        snippets = new SnippetBuilder();
        searchService = new SearchService(access, rateLimiter, props, scopeBuilder, repository, ranker, snippets, analyzer);
        retrievalService = new RetrievalService(repository, ranker, props);
        mockMvc = MockMvcBuilders.standaloneSetup(new SearchController(searchService))
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();
        RequestContext.set(new RequestContext.Data("req-search-test", "POST",
                "/api/v1/courses/" + COURSE_ID + "/search", "127.0.0.1", "http://localhost"));
    }

    // ---------------------------------------------------------------- auth context

    void loginStudent() {
        AuthContext.set(new AuthContext.AuthUser(STUDENT_ID, "student", "学生甲", "STUDENT", "sid-student", 1, false));
    }

    void loginTeacher() {
        AuthContext.set(new AuthContext.AuthUser(TEACHER_ID, "teacher", "教师甲", "TEACHER", "sid-teacher", 1, false));
    }

    void loginOutsider() {
        AuthContext.set(new AuthContext.AuthUser(OUTSIDER_ID, "outsider", "外校学生", "STUDENT", "sid-outsider", 1, false));
    }

    void loginAdmin() {
        AuthContext.set(new AuthContext.AuthUser(ADMIN_ID, "admin", "管理员", "ADMIN", "sid-admin", 1, false));
    }

    void logout() {
        AuthContext.clear();
    }

    // ---------------------------------------------------------------- seed: course / members / KBs

    void course(String courseId, String teacherId, String status) {
        String now = Times.now();
        jdbc.update("INSERT INTO course (id,name,description,teacher_id,status,row_version,created_at,updated_at) "
                + "VALUES (?,?,?,?,?,1,?,?)", courseId, "课程 " + courseId.substring(31), "课程说明", teacherId, status, now, now);
        member(courseId, teacherId, "TEACHER");
    }

    void member(String courseId, String userId, String role) {
        String now = Times.now();
        jdbc.update("INSERT INTO course_member (id,course_id,user_id,member_role,status,joined_at,created_at,updated_at) "
                        + "VALUES (?,?,?,?,'ACTIVE',?,?,?)",
                Ids.newId(), courseId, userId, role, now, now, now);
    }

    /** Standard ACTIVE course with teacher + student members. */
    void seedBaseCourse() {
        course(COURSE_ID, TEACHER_ID, "ACTIVE");
        member(COURSE_ID, STUDENT_ID, "STUDENT");
    }

    void kb(String kbId, String courseId, String name) {
        String now = Times.now();
        jdbc.update("INSERT INTO knowledge_base (id,course_id,name,description,created_by,created_at,updated_at) "
                + "VALUES (?,?,?,?,?,?,?)", kbId, courseId, name, "", TEACHER_ID, now, now);
    }

    void deleteKb(String kbId) {
        jdbc.update("UPDATE knowledge_base SET deleted_at = ?, updated_at = ? WHERE id = ?", Times.now(), Times.now(), kbId);
    }

    // ---------------------------------------------------------------- seed: material / version / chunks

    void material(String materialId, String courseId, String kbId, String title, String status, String effectiveVersionId) {
        String now = Times.now();
        jdbc.update("INSERT INTO material (id,course_id,kb_id,title,status,effective_version_id,row_version,created_at,updated_at) "
                        + "VALUES (?,?,?,?,?,?,1,?,?)",
                materialId, courseId, kbId, title, status, effectiveVersionId, now, now);
    }

    void withdrawMaterial(String materialId) {
        String now = Times.now();
        jdbc.update("UPDATE material SET status='WITHDRAWN', withdrawn_at=?, updated_at=? WHERE id=?", now, now, materialId);
    }

    void deleteMaterial(String materialId) {
        String now = Times.now();
        jdbc.update("UPDATE material SET status='DELETED', deleted_at=?, updated_at=? WHERE id=?", now, now, materialId);
    }

    void version(String versionId, String materialId, int versionNo, String fileType, String status,
                 String indexBuildId, String spaceId) {
        String now = Times.now();
        String publishedAt = "PUBLISHED".equals(status) || "SUPERSEDED".equals(status) ? now : null;
        jdbc.update("INSERT INTO material_version (id,material_id,version_no,original_filename,file_type,mime_type,"
                        + "size_bytes,sha256,extracted_char_count,status,index_build_id,embedding_space_id,chunk_count,"
                        + "warning_count,warnings_json,warning_digest,preview_revision,failure_code,failure_stage,retryable,"
                        + "retry_count,storage_key,created_by,published_by,published_at,superseded_at,cancelled_at,deleted_at,"
                        + "row_version,created_at,updated_at) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
                versionId, materialId, versionNo, "file." + fileType.toLowerCase(), fileType,
                "application/octet-stream", 100L, Json.sha256Hex(versionId), 100, status, indexBuildId, spaceId, 0,
                0, null, "0".repeat(64), 1, null, null, 0, 0, null, TEACHER_ID,
                "PUBLISHED".equals(status) ? TEACHER_ID : null, publishedAt,
                "SUPERSEDED".equals(status) ? now : null, "CANCELLED".equals(status) ? now : null, null, 1, now, now);
    }

    void deleteVersion(String versionId) {
        jdbc.update("UPDATE material_version SET deleted_at = ? WHERE id = ?", Times.now(), versionId);
    }

    String pdfChunk(String id, String versionId, int chunkNo, String text, String buildId, String spaceId,
                    int page, String label) {
        return chunk(id, versionId, chunkNo, text, buildId, spaceId, "PDF", page, page, null, label);
    }

    String docxChunk(String id, String versionId, int chunkNo, String text, String buildId, String spaceId,
                     int paragraphStart, int paragraphEnd, String headingPath, String label) {
        return chunk(id, versionId, chunkNo, text, buildId, spaceId, "DOCX", paragraphStart, paragraphEnd,
                headingPath, label);
    }

    String textChunk(String id, String versionId, int chunkNo, String text, String buildId, String spaceId,
                     String fileType, int lineStart, int lineEnd, String headingPath, String label) {
        return chunk(id, versionId, chunkNo, text, buildId, spaceId, fileType, lineStart, lineEnd,
                headingPath, label);
    }

    String chunk(String id, String versionId, int chunkNo, String text, String buildId, String spaceId,
                 String type, Integer start, Integer end, String headingPath, String label) {
        Integer pageStart = null, pageEnd = null, paraStart = null, paraEnd = null;
        Integer slideStart = null, slideEnd = null, lineStart = null, lineEnd = null;
        switch (type) {
            case "PDF" -> { pageStart = start; pageEnd = end; }
            case "DOCX" -> { paraStart = start; paraEnd = end; }
            case "PPTX" -> { slideStart = start; slideEnd = end; }
            default -> { lineStart = start; lineEnd = end; }
        }
        String now = Times.now();
        jdbc.update("INSERT INTO version_chunk (id,version_id,chunk_no,text,search_text,locator_type,page_start,page_end,"
                        + "paragraph_start,paragraph_end,slide_start,slide_end,line_start,line_end,heading_path,char_start,"
                        + "char_end,content_hash,index_build_id,embedding_space_id,token_count,locator_label,created_at) "
                        + "VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
                id, versionId, chunkNo, text, text, type, pageStart, pageEnd, paraStart, paraEnd, slideStart, slideEnd,
                lineStart, lineEnd, headingPath, 0, Text.cpLength(text), Json.sha256Hex(text), buildId, spaceId,
                analyzer.indexTerms(text).size(), label, now);
        return id;
    }

    /** Shortcut: publish one material + version and seed a list of PDF chunks (pages = 1..n). */
    java.util.List<String> seedPdfMaterial(String materialId, String versionId, String kbId, String title,
                                           String buildId, java.util.List<String> texts) {
        material(materialId, COURSE_ID, kbId, title, "PUBLISHED", versionId);
        version(versionId, materialId, 1, "PDF", "PUBLISHED", buildId, SPACE);
        java.util.List<String> ids = new java.util.ArrayList<>();
        for (int i = 0; i < texts.size(); i++) {
            ids.add(pdfChunk(id(1000 + i), versionId, i + 1, texts.get(i), buildId, SPACE, i + 1, "第 " + (i + 1) + " 页"));
        }
        return ids;
    }
}
