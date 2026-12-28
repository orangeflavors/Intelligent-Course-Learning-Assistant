package cn.icla.content;

import cn.icla.common.Ids;
import cn.icla.common.Json;
import cn.icla.common.Times;
import cn.icla.config.IclaProperties;
import cn.icla.security.AuthFilter;
import cn.icla.security.JwtService;
import cn.icla.service.AccessService;
import cn.icla.web.CachedBodyFilter;
import cn.icla.web.ResponseCaptureFilter;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.core.env.MapPropertySource;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.mock.web.MockServletContext;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.support.AnnotationConfigWebApplicationContext;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.greaterThan;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.nullValue;
import static org.hamcrest.Matchers.startsWith;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * End-to-end tests for E1–E17 against a private in-memory H2 database and a minimal Spring
 * context (shared infrastructure + the content module only, independent of other feature modules).
 */
class ContentFlowIntegrationTest {
    private static final String AUTH = "Authorization";
    private static final String IK = "Idempotency-Key";
    private static final String CONFIRM = "X-Confirm-Resource";
    private static final MediaType JSON = MediaType.APPLICATION_JSON;
    private static final Path DATA_DIR = Path.of("target/content-test-data").toAbsolutePath().normalize();

    @Configuration
    @EnableAutoConfiguration
    @EnableConfigurationProperties(IclaProperties.class)
    @ComponentScan(basePackages = {
            "cn.icla.common", "cn.icla.config", "cn.icla.idempotency", "cn.icla.security",
            "cn.icla.audit", "cn.icla.web", "cn.icla.content"
    })
    @Import({AccessService.class})
    static class TestApp {}

    private static AnnotationConfigWebApplicationContext context;
    private static MockMvc mvc;
    private static JdbcTemplate jdbc;
    private static JwtService jwt;

    private record User(String id, String username, String displayName, String role, String token) {}

    @BeforeAll
    static void bootContext() {
        AnnotationConfigWebApplicationContext ctx = new AnnotationConfigWebApplicationContext();
        ctx.setServletContext(new MockServletContext());
        Map<String, Object> properties = new LinkedHashMap<>();
        properties.put("spring.datasource.url",
                "jdbc:h2:mem:icla_content_it;MODE=MySQL;DATABASE_TO_LOWER=TRUE;"
                        + "CASE_INSENSITIVE_IDENTIFIERS=TRUE;DB_CLOSE_DELAY=-1;DB_CLOSE_ON_EXIT=FALSE");
        properties.put("spring.datasource.driver-class-name", "org.h2.Driver");
        properties.put("spring.datasource.username", "sa");
        properties.put("spring.datasource.password", "");
        properties.put("spring.flyway.enabled", "true");
        properties.put("icla.data-dir", DATA_DIR.toString());
        properties.put("icla.security.hmac-secret", "content-integration-hmac-secret");
        ctx.getEnvironment().getPropertySources().addFirst(new MapPropertySource("contentTest", properties));
        ctx.register(TestApp.class);
        ctx.refresh();
        context = ctx;
        jdbc = ctx.getBean(JdbcTemplate.class);
        jwt = ctx.getBean(JwtService.class);
        mvc = MockMvcBuilders.webAppContextSetup(ctx)
                .addFilters(ctx.getBean(CachedBodyFilter.class), ctx.getBean(ResponseCaptureFilter.class),
                        ctx.getBean(AuthFilter.class))
                .build();
    }

    @AfterAll
    static void shutdownContext() {
        if (context != null) {
            context.close();
            context = null;
        }
    }

    @BeforeEach
    void resetData() {
        for (String table : List.of("qa_citation", "qa_attempt_event", "qa_attempt", "qa_retrieval_record",
                "qa_snapshot_version", "qa_snapshot", "qa_turn", "qa_session", "version_chunk", "ingest_task",
                "material_version", "material", "purge_job", "audit_event", "idempotency_record", "knowledge_base",
                "course_member", "course_invite", "course", "auth_refresh_token", "auth_session", "app_user")) {
            jdbc.update("DELETE FROM " + table);
        }
    }

    // ================================================================== main flow

    @Test
    void uploadPreviewPublishAndRevisionMainFlow() throws Exception {
        User teacher = seedUser("ct_teacher", "TEACHER");
        User otherTeacher = seedUser("ct_other_teacher", "TEACHER");
        User student = seedUser("ct_student", "STUDENT");
        User admin = seedUser("ct_admin", "ADMIN");
        String courseId = seedCourse(teacher.id, "内容入库测试课程");
        seedMember(courseId, student.id, "STUDENT", "ACTIVE");
        String kbId = seedKb(courseId, teacher.id, "课程资料");
        String kbId2 = seedKb(courseId, teacher.id, "其他资料");

        byte[] txt = txtContent().getBytes(StandardCharsets.UTF_8);
        String uploadKey = key();
        String uploadRid = "req-content-e2-0001";
        MvcResult uploadRes = mvc.perform(multipart("/api/v1/courses/" + courseId + "/materials")
                        .file(new MockMultipartFile("file", "课程笔记.txt", "text/plain", txt))
                        .param("kbId", kbId).param("title", "课程笔记")
                        .header(AUTH, bearer(teacher)).header(IK, uploadKey).header("X-Request-Id", uploadRid))
                .andExpect(status().isCreated())
                .andExpect(header().exists("Location"))
                .andExpect(jsonPath("$.reused").value(false))
                .andExpect(jsonPath("$.material.status").value("UNPUBLISHED"))
                .andExpect(jsonPath("$.material.title").value("课程笔记"))
                .andExpect(jsonPath("$.material.kbId").value(kbId))
                .andExpect(jsonPath("$.material.kbName").value("课程资料"))
                .andExpect(jsonPath("$.material.fileType").value("TXT"))
                .andExpect(jsonPath("$.material.effectiveVersion").value(nullValue()))
                .andExpect(jsonPath("$.material.draftVersion.status").value("PENDING"))
                .andExpect(jsonPath("$.material.versionCount").value(1))
                .andExpect(jsonPath("$.version.versionNo").value(1))
                .andExpect(jsonPath("$.version.status").value("PENDING"))
                .andExpect(jsonPath("$.version.canPublish").value(false))
                .andExpect(jsonPath("$.version.isEffective").value(false))
                .andExpect(jsonPath("$.version.originalFilename").value("课程笔记.txt"))
                .andExpect(jsonPath("$.version.previewRevision").value(1))
                .andExpect(jsonPath("$.version.warnings").isEmpty())
                .andExpect(jsonPath("$.task.status").value("QUEUED"))
                .andExpect(jsonPath("$.task.stage").value("QUEUED"))
                .andExpect(jsonPath("$.task.progress").value(0))
                .andExpect(jsonPath("$.task.attemptNo").value(1))
                .andExpect(jsonPath("$.task.materialTitle").value("课程笔记"))
                .andExpect(jsonPath("$.task.requestId").value(uploadRid))
                .andReturn();
        String uploadBody = uploadRes.getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertFalse(uploadBody.contains("storage_key"), "storage key must never leak");
        assertFalse(uploadBody.contains("storageKey"), "storage key must never leak");
        JsonNode uploaded = json(uploadRes);
        String materialId = uploaded.get("material").get("id").asText();
        String versionId = uploaded.get("version").get("id").asText();
        String taskId = uploaded.get("task").get("id").asText();

        // ---- registration transaction side effects
        // The async worker may already have completed by the time we query (the response snapshot above
        // is authoritative for the accepted state: PENDING/QUEUED); only immutable registration data is checked here.
        Map<String, Object> vRow = jdbc.queryForMap("SELECT * FROM material_version WHERE id = ?", versionId);
        assertEquals(1, ((Number) vRow.get("preview_revision")).intValue());
        assertEquals("[]", vRow.get("warnings_json"));
        String storageKey = String.valueOf(vRow.get("storage_key"));
        assertTrue(storageKey.startsWith(versionId + "/"));
        assertFalse(storageKey.contains("课程笔记"));
        assertTrue(Files.exists(DATA_DIR.resolve("files").resolve(storageKey)), "original file stored privately");
        Map<String, Object> tRow = jdbc.queryForMap("SELECT * FROM ingest_task WHERE id = ?", taskId);
        assertEquals(uploadRid, tRow.get("request_id"));
        assertTrue(((Number) tRow.get("run_epoch")).intValue() >= 1, "run_epoch is at least 1 and may be incremented on claim");
        assertEquals(1, ((Number) tRow.get("attempt_no")).intValue());
        assertEquals(materialId, jdbc.queryForObject("SELECT id FROM material WHERE id = ?", String.class, materialId));
        assertEquals("UNPUBLISHED", jdbc.queryForObject("SELECT status FROM material WHERE id = ?", String.class, materialId));
        assertNull(jdbc.queryForObject("SELECT effective_version_id FROM material WHERE id = ?", String.class, materialId));
        assertEquals(1, count("SELECT COUNT(*) FROM audit_event WHERE action='MATERIAL_UPLOADED' AND object_type='MATERIAL' "
                + "AND object_id=? AND course_id=? AND audience='COURSE' AND result='SUCCESS' AND request_id=?",
                materialId, courseId, uploadRid));

        // ---- same-key replay returns the first snapshot with 200, no duplicate rows
        mvc.perform(multipart("/api/v1/courses/" + courseId + "/materials")
                        .file(new MockMultipartFile("file", "课程笔记.txt", "text/plain", txt))
                        .param("kbId", kbId).param("title", "课程笔记")
                        .header(AUTH, bearer(teacher)).header(IK, uploadKey))
                .andExpect(status().isOk())
                .andExpect(header().string("Idempotency-Replayed", "true"))
                .andExpect(jsonPath("$.material.id").value(materialId))
                .andExpect(jsonPath("$.version.id").value(versionId))
                .andExpect(jsonPath("$.task.id").value(taskId));
        assertEquals(1, count("SELECT COUNT(*) FROM material WHERE course_id=?", courseId));
        assertEquals(1, count("SELECT COUNT(*) FROM material_version WHERE material_id=?", materialId));
        assertEquals(1, count("SELECT COUNT(*) FROM ingest_task WHERE version_id=?", versionId));

        // ---- async pipeline completes
        JsonNode taskDone = awaitTask(teacher, taskId, "SUCCEEDED");
        assertEquals("DONE", taskDone.get("stage").asText());
        assertEquals(100, taskDone.get("progress").asInt());
        assertTrue(taskDone.get("durationMs").isNumber());
        assertTrue(taskDone.get("startedAt").isTextual());
        assertTrue(taskDone.get("finishedAt").isTextual());

        String buildId = jdbc.queryForObject("SELECT build_id FROM ingest_task WHERE id = ?", String.class, taskId);
        int chunkCount = count("SELECT COUNT(*) FROM version_chunk WHERE version_id=?", versionId);
        assertTrue(chunkCount >= 2, "long TXT must be split into several chunks, got " + chunkCount);
        Map<String, Object> vReady = jdbc.queryForMap("SELECT * FROM material_version WHERE id = ?", versionId);
        assertEquals("PENDING_PUBLISH", vReady.get("status"));
        assertEquals(buildId, vReady.get("index_build_id"));
        assertEquals("local-hash-1024", vReady.get("embedding_space_id"));
        assertEquals(chunkCount, ((Number) vReady.get("chunk_count")).intValue());
        assertEquals(0, ((Number) vReady.get("warning_count")).intValue());
        assertEquals(Json.sha256Hex("[]"), vReady.get("warning_digest"));
        assertEquals("[]", vReady.get("warnings_json"));
        assertTrue(((Number) vReady.get("extracted_char_count")).intValue() > 500);
        assertNotNull(vReady.get("processed_at"));
        assertNotNull(vReady.get("processing_started_at"));
        assertEquals(0, count("SELECT COUNT(*) FROM version_chunk WHERE version_id=? AND (index_build_id<>? OR embedding_space_id<>'local-hash-1024' OR index_build_id IS NULL OR embedding_space_id IS NULL)", versionId, buildId));
        assertEquals(chunkCount, count("SELECT COUNT(DISTINCT chunk_no) FROM version_chunk WHERE version_id=?", versionId));
        assertEquals(1, count("SELECT COUNT(*) FROM audit_event WHERE action='TASK_SUCCEEDED' AND object_type='TASK' AND object_id=? AND audience='COURSE' AND result='SUCCESS' AND request_id=?", taskId, uploadRid));

        // stored chunk fields are coherent
        List<Map<String, Object>> dbChunks = jdbc.queryForList(
                "SELECT * FROM version_chunk WHERE version_id=? ORDER BY chunk_no", versionId);
        for (int i = 0; i < dbChunks.size(); i++) {
            Map<String, Object> c = dbChunks.get(i);
            assertEquals(i + 1, ((Number) c.get("chunk_no")).intValue());
            String text = String.valueOf(c.get("text"));
            assertEquals(Json.sha256Hex(text), c.get("content_hash"));
            assertEquals("TXT", c.get("locator_type"));
            assertTrue(c.get("locator_label").toString().startsWith("第 "));
            assertNotNull(c.get("locator_label"));
            assertTrue(((Number) c.get("line_start")).intValue() >= 1);
            assertTrue(((Number) c.get("line_end")).intValue() >= ((Number) c.get("line_start")).intValue());
            assertTrue(((Number) c.get("char_end")).intValue() > ((Number) c.get("char_start")).intValue());
            assertTrue(((Number) c.get("token_count")).intValue() > 0);
            assertTrue(String.valueOf(c.get("search_text")).length() > 0);
            assertTrue(text.codePointCount(0, text.length()) <= 800);
            assertNull(c.get("heading_path"));
            assertNull(c.get("page_start"));
        }

        // ---- role gates before publish
        mvc.perform(get("/api/v1/courses/" + courseId + "/materials").header(AUTH, bearer(student)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.total").value(0));
        mvc.perform(get("/api/v1/materials/" + materialId).header(AUTH, bearer(student)))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("MATERIAL_NOT_FOUND"));
        mvc.perform(get("/api/v1/courses/" + courseId + "/materials?status=UNPUBLISHED").header(AUTH, bearer(student)))
                .andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.details.fields[0].field").value("status"));
        mvc.perform(get("/api/v1/courses/" + courseId + "/materials").header(AUTH, bearer(otherTeacher)))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("RESOURCE_NOT_FOUND"));
        mvc.perform(get("/api/v1/courses/" + courseId + "/materials").header(AUTH, bearer(admin)))
                .andExpect(status().isForbidden());
        mvc.perform(get("/api/v1/versions/" + versionId).header(AUTH, bearer(student)))
                .andExpect(status().isForbidden());
        mvc.perform(get("/api/v1/versions/" + versionId).header(AUTH, bearer(otherTeacher)))
                .andExpect(status().isNotFound());
        mvc.perform(get("/api/v1/versions/" + versionId).header(AUTH, bearer(admin)))
                .andExpect(status().isForbidden());
        mvc.perform(get("/api/v1/versions/" + versionId + "/preview").header(AUTH, bearer(student)))
                .andExpect(status().isForbidden());
        mvc.perform(get("/api/v1/versions/" + versionId + "/preview").header(AUTH, bearer(admin)))
                .andExpect(status().isForbidden());

        // ---- E7 version detail
        mvc.perform(get("/api/v1/versions/" + versionId).header(AUTH, bearer(teacher)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(versionId))
                .andExpect(jsonPath("$.materialId").value(materialId))
                .andExpect(jsonPath("$.courseId").value(courseId))
                .andExpect(jsonPath("$.materialTitle").value("课程笔记"))
                .andExpect(jsonPath("$.kbId").value(kbId))
                .andExpect(jsonPath("$.status").value("PENDING_PUBLISH"))
                .andExpect(jsonPath("$.fileType").value("TXT"))
                .andExpect(jsonPath("$.chunkCount").value(chunkCount))
                .andExpect(jsonPath("$.warningCount").value(0))
                .andExpect(jsonPath("$.warningCount").value(0))
                .andExpect(jsonPath("$.extractedCharCount").value(greaterThan(500)))
                .andExpect(jsonPath("$.failureCode").value(nullValue()))
                .andExpect(jsonPath("$.failureStage").value(nullValue()))
                .andExpect(jsonPath("$.retryable").value(false))
                .andExpect(jsonPath("$.canPublish").value(true))
                .andExpect(jsonPath("$.isEffective").value(false))
                .andExpect(jsonPath("$.previewRevision").value(1))
                .andExpect(jsonPath("$.warnings").isEmpty())
                .andExpect(jsonPath("$.originalFilename").value("课程笔记.txt"));

        // ---- E8 preview + ETag
        MvcResult previewRes = mvc.perform(get("/api/v1/versions/" + versionId + "/preview")
                        .header(AUTH, bearer(teacher)))
                .andExpect(status().isOk())
                .andExpect(header().exists("ETag"))
                .andExpect(header().string("Cache-Control", containsString("no-store")))
                .andExpect(jsonPath("$.version.id").value(versionId))
                .andExpect(jsonPath("$.version.canPublish").value(true))
                .andExpect(jsonPath("$.material.id").value(materialId))
                .andExpect(jsonPath("$.material.title").value("课程笔记"))
                .andExpect(jsonPath("$.material.kbId").value(kbId))
                .andExpect(jsonPath("$.material.kbName").value("课程资料"))
                .andExpect(jsonPath("$.material.status").value("UNPUBLISHED"))
                .andExpect(jsonPath("$.effectiveVersionId").value(nullValue()))
                .andExpect(jsonPath("$.previewRevision").value(1))
                .andExpect(jsonPath("$.warnings").isEmpty())
                .andExpect(jsonPath("$.warningCount").value(0))
                .andExpect(jsonPath("$.canPublish").value(true))
                .andExpect(jsonPath("$.blockingReasons").isEmpty())
                .andExpect(jsonPath("$.chunks.page").value(1))
                .andExpect(jsonPath("$.chunks.pageSize").value(20))
                .andExpect(jsonPath("$.chunks.total").value(chunkCount))
                .andExpect(jsonPath("$.chunks.items[0].chunkNo").value(1))
                .andExpect(jsonPath("$.chunks.items[0].locator.type").value("TXT"))
                .andExpect(jsonPath("$.chunks.items[0].locatorLabel", startsWith("第 ")))
                .andExpect(jsonPath("$.chunks.items[0].charCount").isNumber())
                .andExpect(jsonPath("$.chunks.items[0].text").value(String.valueOf(dbChunks.get(0).get("text"))))
                .andReturn();
        String etag = previewRes.getResponse().getHeader("ETag");
        assertTrue(etag.matches("^\"pv1-[0-9a-f]{32}\"$"), "strong preview ETag expected, got " + etag);
        assertEquals(PreviewEtag.quoted(versionId, Json.sha256Hex(txt), 1, Json.sha256Hex("[]"), null, "UNPUBLISHED"), etag);
        assertEquals(1, count("SELECT COUNT(*) FROM audit_event WHERE action='VERSION_PREVIEWED' AND object_type='VERSION' "
                + "AND object_id=? AND course_id=? AND audience='COURSE' AND result='SUCCESS'", versionId, courseId));
        assertEquals(1, ((Number) jdbc.queryForMap("SELECT preview_revision FROM material_version WHERE id=?", versionId)
                .get("preview_revision")).intValue(), "preview must not change previewRevision");

        // pagination and validation
        mvc.perform(get("/api/v1/versions/" + versionId + "/preview?page=2&pageSize=1").header(AUTH, bearer(teacher)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.chunks.page").value(2))
                .andExpect(jsonPath("$.chunks.pageSize").value(1))
                .andExpect(jsonPath("$.chunks.total").value(chunkCount))
                .andExpect(jsonPath("$.chunks.items.length()").value(1))
                .andExpect(jsonPath("$.chunks.items[0].chunkNo").value(2));
        mvc.perform(get("/api/v1/versions/" + versionId + "/preview?pageSize=101").header(AUTH, bearer(teacher)))
                .andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
        mvc.perform(get("/api/v1/versions/" + versionId + "/preview?page=0").header(AUTH, bearer(teacher)))
                .andExpect(status().isUnprocessableEntity());

        // ---- E9 If-Match validation (400) and stale ETag (409) before the real publish
        String publishBody = "{\"acknowledgeWarnings\":false}";
        mvc.perform(post("/api/v1/versions/" + versionId + "/publish").header(AUTH, bearer(teacher))
                        .header(IK, key()).contentType(JSON).content(publishBody))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.details.fields[0].field").value("If-Match"))
                .andExpect(jsonPath("$.details.fields[0].code").value("REQUIRED"));
        mvc.perform(post("/api/v1/versions/" + versionId + "/publish").header(AUTH, bearer(teacher))
                        .header(IK, key()).header("If-Match", "W/" + etag).contentType(JSON).content(publishBody))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
        mvc.perform(post("/api/v1/versions/" + versionId + "/publish").header(AUTH, bearer(teacher))
                        .header(IK, key()).header("If-Match", "*").contentType(JSON).content(publishBody))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/api/v1/versions/" + versionId + "/publish").header(AUTH, bearer(teacher))
                        .header(IK, key()).header("If-Match", etag + ", " + etag).contentType(JSON).content(publishBody))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/api/v1/versions/" + versionId + "/publish").header(AUTH, bearer(teacher))
                        .header(IK, key()).header("If-Match", "\"pv1-" + "0".repeat(32) + "\"")
                        .contentType(JSON).content(publishBody))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("STALE_PREVIEW"))
                .andExpect(jsonPath("$.retryable").value(false))
                .andExpect(jsonPath("$.details.currentEffectiveVersionId").value(nullValue()))
                .andExpect(jsonPath("$.details.currentVersionStatus").value("PENDING_PUBLISH"));
        assertEquals("PENDING_PUBLISH", jdbc.queryForObject("SELECT status FROM material_version WHERE id=?", String.class, versionId),
                "stale publish must not change state");
        assertEquals(0, count("SELECT COUNT(*) FROM audit_event WHERE action='VERSION_PUBLISHED'"));

        // ---- E9 publish (no warnings, acknowledgeWarnings=false allowed)
        String publishKey = key();
        String publishRid = "req-content-publish-1";
        MvcResult publishRes = mvc.perform(post("/api/v1/versions/" + versionId + "/publish")
                        .header(AUTH, bearer(teacher)).header(IK, publishKey).header("If-Match", etag)
                        .header("X-Request-Id", publishRid).contentType(JSON).content(publishBody))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", containsString("no-store")))
                .andExpect(jsonPath("$.previousEffectiveVersionId").value(nullValue()))
                .andExpect(jsonPath("$.material.status").value("PUBLISHED"))
                .andExpect(jsonPath("$.material.effectiveVersion.id").value(versionId))
                .andExpect(jsonPath("$.material.effectiveVersion.versionNo").value(1))
                .andExpect(jsonPath("$.material.draftVersion").value(nullValue()))
                .andExpect(jsonPath("$.material.versionCount").value(1))
                .andExpect(jsonPath("$.version.status").value("PUBLISHED"))
                .andExpect(jsonPath("$.version.isEffective").value(true))
                .andExpect(jsonPath("$.version.canPublish").value(false))
                .andExpect(jsonPath("$.version.publishedBy").value(teacher.id))
                .andExpect(jsonPath("$.version.publishedAt").isNotEmpty())
                .andReturn();
        String oldEtag = etag;
        String publishedBody = publishRes.getResponse().getContentAsString(StandardCharsets.UTF_8);
        mvc.perform(get("/api/v1/versions/" + versionId).header(AUTH, bearer(teacher)))
                .andExpect(jsonPath("$.status").value("PUBLISHED"))
                .andExpect(jsonPath("$.isEffective").value(true))
                .andExpect(jsonPath("$.canPublish").value(false));
        assertEquals(1, count("SELECT COUNT(*) FROM audit_event WHERE action='VERSION_PUBLISHED' AND object_type='VERSION' "
                + "AND object_id=? AND course_id=? AND result='SUCCESS' AND request_id=?", versionId, courseId, publishRid));

        // same-key replay returns the original 200 body and does not write a second audit
        mvc.perform(post("/api/v1/versions/" + versionId + "/publish").header(AUTH, bearer(teacher))
                        .header(IK, publishKey).header("If-Match", oldEtag).contentType(JSON).content(publishBody))
                .andExpect(status().isOk())
                .andExpect(header().string("Idempotency-Replayed", "true"))
                .andExpect(jsonPath("$.version.id").value(versionId))
                .andExpect(jsonPath("$.version.status").value("PUBLISHED"));
        assertEquals(publishedBody, mvc.perform(post("/api/v1/versions/" + versionId + "/publish")
                        .header(AUTH, bearer(teacher)).header(IK, publishKey).header("If-Match", oldEtag)
                        .contentType(JSON).content(publishBody))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8));
        assertEquals(1, count("SELECT COUNT(*) FROM audit_event WHERE action='VERSION_PUBLISHED'"), "replay must not audit again");

        // a new key with the now-stale ETag -> 409 STALE_PREVIEW with current pointers
        mvc.perform(post("/api/v1/versions/" + versionId + "/publish").header(AUTH, bearer(teacher))
                        .header(IK, key()).header("If-Match", oldEtag).contentType(JSON).content(publishBody))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("STALE_PREVIEW"))
                .andExpect(jsonPath("$.details.currentEffectiveVersionId").value(versionId))
                .andExpect(jsonPath("$.details.currentVersionStatus").value("PUBLISHED"));
        assertEquals(1, count("SELECT COUNT(*) FROM audit_event WHERE action='VERSION_PUBLISHED'"));

        // ---- student now sees the published material; teacher counters are correct
        MvcResult studentListRes = mvc.perform(get("/api/v1/courses/" + courseId + "/materials")
                        .header(AUTH, bearer(student)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.items[0].id").value(materialId))
                .andExpect(jsonPath("$.items[0].status").value("PUBLISHED"))
                .andExpect(jsonPath("$.items[0].fileType").value("TXT"))
                .andExpect(jsonPath("$.items[0].effectiveVersion.id").value(versionId))
                .andExpect(jsonPath("$.items[0].effectiveVersion.versionNo").value(1))
                .andExpect(jsonPath("$.items[0].kbName").value("课程资料"))
                .andReturn();
        JsonNode studentItem = json(studentListRes).get("items").get(0);
        assertFalse(studentItem.has("draftVersion"), "student view must not contain draftVersion");
        assertFalse(studentItem.has("versionCount"), "student view must not contain versionCount");
        mvc.perform(get("/api/v1/materials/" + materialId).header(AUTH, bearer(student)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(materialId))
                .andExpect(jsonPath("$.status").value("PUBLISHED"))
                .andExpect(jsonPath("$.effectiveVersion.id").value(versionId));
        JsonNode studentDetail = json(mvc.perform(get("/api/v1/materials/" + materialId)
                .header(AUTH, bearer(student))).andReturn());
        assertFalse(studentDetail.has("draftVersion"));
        assertFalse(studentDetail.has("versionCount"));
        mvc.perform(get("/api/v1/materials/" + materialId).header(AUTH, bearer(teacher)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.draftVersion").value(nullValue()))
                .andExpect(jsonPath("$.versionCount").value(1))
                .andExpect(jsonPath("$.effectiveVersion.id").value(versionId));

        // E1 filters/validation
        mvc.perform(get("/api/v1/courses/" + courseId + "/materials?fileType=TXT").header(AUTH, bearer(teacher)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.total").value(1));
        mvc.perform(get("/api/v1/courses/" + courseId + "/materials?fileType=PDF").header(AUTH, bearer(teacher)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.total").value(0));
        mvc.perform(get("/api/v1/courses/" + courseId + "/materials?keyword=课程").header(AUTH, bearer(teacher)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.total").value(1));
        mvc.perform(get("/api/v1/courses/" + courseId + "/materials?keyword=%25").header(AUTH, bearer(teacher)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.total").value(0));
        mvc.perform(get("/api/v1/courses/" + courseId + "/materials?kbId=" + kbId).header(AUTH, bearer(teacher)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.total").value(1));
        mvc.perform(get("/api/v1/courses/" + courseId + "/materials?kbId=" + kbId2).header(AUTH, bearer(teacher)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.total").value(0));
        mvc.perform(get("/api/v1/courses/" + courseId + "/materials?status=UNPUBLISHED").header(AUTH, bearer(teacher)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.total").value(0));
        mvc.perform(get("/api/v1/courses/" + courseId + "/materials?status=DELETED").header(AUTH, bearer(teacher)))
                .andExpect(status().isUnprocessableEntity());
        mvc.perform(get("/api/v1/courses/" + courseId + "/materials?fileType=EXE").header(AUTH, bearer(teacher)))
                .andExpect(status().isUnprocessableEntity());
        mvc.perform(get("/api/v1/courses/" + courseId + "/materials?kbId=not-a-uuid").header(AUTH, bearer(teacher)))
                .andExpect(status().isUnprocessableEntity());
        mvc.perform(get("/api/v1/courses/" + courseId + "/materials?pageSize=101").header(AUTH, bearer(teacher)))
                .andExpect(status().isUnprocessableEntity());

        // E5 version history (teacher only, full details)
        mvc.perform(get("/api/v1/materials/" + materialId + "/versions").header(AUTH, bearer(teacher)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.items[0].id").value(versionId))
                .andExpect(jsonPath("$.items[0].status").value("PUBLISHED"))
                .andExpect(jsonPath("$.items[0].isEffective").value(true))
                .andExpect(jsonPath("$.items[0].warnings").isArray())
                .andExpect(jsonPath("$.items[0].previewRevision").value(1));
        mvc.perform(get("/api/v1/materials/" + materialId + "/versions").header(AUTH, bearer(student)))
                .andExpect(status().isForbidden());

        // F-style read check: effective chunks are consistent with the version build/space
        List<Map<String, Object>> searchable = jdbc.queryForList(
                "SELECT vc.id, vc.chunk_no FROM version_chunk vc JOIN material_version v ON v.id = vc.version_id "
                        + "JOIN material m ON m.id = v.material_id WHERE m.course_id=? AND m.status='PUBLISHED' "
                        + "AND m.deleted_at IS NULL AND m.effective_version_id=v.id AND v.status='PUBLISHED' "
                        + "AND v.deleted_at IS NULL AND vc.index_build_id=v.index_build_id "
                        + "AND vc.embedding_space_id=v.embedding_space_id ORDER BY vc.chunk_no", courseId);
        assertEquals(chunkCount, searchable.size());

        // ---- E6 revision (Markdown) -> async success -> preview -> publish (supersedes v1)
        String md = mdContent();
        byte[] mdBytes = md.getBytes(StandardCharsets.UTF_8);
        String revKey = key();
        MvcResult revRes = mvc.perform(multipart("/api/v1/materials/" + materialId + "/versions")
                        .file(new MockMultipartFile("file", "修订版.md", "text/markdown", mdBytes))
                        .header(AUTH, bearer(teacher)).header(IK, revKey))
                .andExpect(status().isCreated())
                .andExpect(header().exists("Location"))
                .andExpect(jsonPath("$.reused").value(false))
                .andExpect(jsonPath("$.version.versionNo").value(2))
                .andExpect(jsonPath("$.version.status").value("PENDING"))
                .andExpect(jsonPath("$.version.fileType").value("MARKDOWN"))
                .andExpect(jsonPath("$.material.status").value("PUBLISHED"))
                .andExpect(jsonPath("$.material.effectiveVersion.id").value(versionId))
                .andExpect(jsonPath("$.material.draftVersion.versionNo").value(2))
                .andExpect(jsonPath("$.material.versionCount").value(2))
                .andReturn();
        JsonNode rev = json(revRes);
        String v2 = rev.get("version").get("id").asText();
        String t2 = rev.get("task").get("id").asText();
        assertNotEquals(versionId, v2);
        awaitTask(teacher, t2, "SUCCEEDED");
        mvc.perform(get("/api/v1/versions/" + v2).header(AUTH, bearer(teacher)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("PENDING_PUBLISH"))
                .andExpect(jsonPath("$.versionNo").value(2))
                .andExpect(jsonPath("$.fileType").value("MARKDOWN"))
                .andExpect(jsonPath("$.canPublish").value(true))
                .andExpect(jsonPath("$.isEffective").value(false));
        MvcResult preview2Res = mvc.perform(get("/api/v1/versions/" + v2 + "/preview").header(AUTH, bearer(teacher)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.material.status").value("PUBLISHED"))
                .andExpect(jsonPath("$.effectiveVersionId").value(versionId))
                .andExpect(jsonPath("$.canPublish").value(true))
                .andExpect(jsonPath("$.chunks.items[0].headingPath[0]").value("第一章 总评"))
                .andExpect(jsonPath("$.chunks.items[0].locator.headingPath[0]").value("第一章 总评"))
                .andExpect(jsonPath("$.chunks.items[0].locator.type").value("MARKDOWN"))
                .andReturn();
        String etag2 = preview2Res.getResponse().getHeader("ETag");
        assertEquals(PreviewEtag.quoted(v2, Json.sha256Hex(mdBytes), 1, Json.sha256Hex("[]"), versionId, "PUBLISHED"), etag2);
        assertNotEquals(oldEtag, etag2);

        String publishKey2 = key();
        mvc.perform(post("/api/v1/versions/" + v2 + "/publish").header(AUTH, bearer(teacher))
                        .header(IK, publishKey2).header("If-Match", etag2).contentType(JSON).content(publishBody))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.previousEffectiveVersionId").value(versionId))
                .andExpect(jsonPath("$.material.effectiveVersion.id").value(v2))
                .andExpect(jsonPath("$.material.effectiveVersion.versionNo").value(2))
                .andExpect(jsonPath("$.material.draftVersion").value(nullValue()))
                .andExpect(jsonPath("$.version.status").value("PUBLISHED"))
                .andExpect(jsonPath("$.version.isEffective").value(true));
        mvc.perform(get("/api/v1/versions/" + versionId).header(AUTH, bearer(teacher)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("SUPERSEDED"))
                .andExpect(jsonPath("$.isEffective").value(false))
                .andExpect(jsonPath("$.canPublish").value(false))
                .andExpect(jsonPath("$.supersededAt").isNotEmpty());
        mvc.perform(get("/api/v1/materials/" + materialId + "/versions").header(AUTH, bearer(teacher)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(2))
                .andExpect(jsonPath("$.items[0].id").value(v2))
                .andExpect(jsonPath("$.items[1].id").value(versionId));
        // old chunks are retained for history, but only the effective version is searchable
        assertEquals(chunkCount, count("SELECT COUNT(*) FROM version_chunk WHERE version_id=?", versionId));
        int searchable2 = count("SELECT COUNT(*) FROM version_chunk vc JOIN material_version v ON v.id=vc.version_id "
                + "WHERE v.id=? AND vc.index_build_id=v.index_build_id AND vc.embedding_space_id=v.embedding_space_id", v2);
        assertTrue(searchable2 >= 3);
        assertEquals(searchable2, count("SELECT COUNT(*) FROM version_chunk vc JOIN material_version v ON v.id=vc.version_id "
                + "JOIN material m ON m.id=v.material_id WHERE m.course_id=? AND m.status='PUBLISHED' AND m.deleted_at IS NULL "
                + "AND m.effective_version_id=v.id AND v.status='PUBLISHED' AND vc.index_build_id=v.index_build_id "
                + "AND vc.embedding_space_id=v.embedding_space_id", courseId));

        // ---- E6 same content as current effective -> 200 reused, no new version/task/audit
        int versionsBefore = count("SELECT COUNT(*) FROM material_version WHERE material_id=?", materialId);
        int tasksBefore = count("SELECT COUNT(*) FROM ingest_task WHERE version_id IN (SELECT id FROM material_version WHERE material_id=?)", materialId);
        mvc.perform(multipart("/api/v1/materials/" + materialId + "/versions")
                        .file(new MockMultipartFile("file", "再次上传.md", "text/markdown", mdBytes))
                        .header(AUTH, bearer(teacher)).header(IK, key()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.reused").value(true))
                .andExpect(jsonPath("$.version.id").value(v2))
                .andExpect(jsonPath("$.version.versionNo").value(2))
                .andExpect(jsonPath("$.task.id").value(t2))
                .andExpect(jsonPath("$.material.effectiveVersion.id").value(v2));
        assertEquals(versionsBefore, count("SELECT COUNT(*) FROM material_version WHERE material_id=?", materialId));
        assertEquals(tasksBefore, count("SELECT COUNT(*) FROM ingest_task WHERE version_id IN (SELECT id FROM material_version WHERE material_id=?)", materialId));

        // ---- E6 same as a superseded version -> 409 DUPLICATE_CONTENT with revision suggestion
        mvc.perform(multipart("/api/v1/materials/" + materialId + "/versions")
                        .file(new MockMultipartFile("file", "旧内容.txt", "text/plain", txt))
                        .header(AUTH, bearer(teacher)).header(IK, key()))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("DUPLICATE_CONTENT"))
                .andExpect(jsonPath("$.details.existingMaterialId").value(materialId))
                .andExpect(jsonPath("$.details.existingVersionId").value(versionId))
                .andExpect(jsonPath("$.details.existingVersionNo").value(1))
                .andExpect(jsonPath("$.details.status").value("SUPERSEDED"))
                .andExpect(jsonPath("$.details.suggestion").value("UPLOAD_REVISED_FILE"));

        // ---- E2 duplicate content in the same KB (new title, same bytes) and title conflict
        mvc.perform(multipart("/api/v1/courses/" + courseId + "/materials")
                        .file(new MockMultipartFile("file", "副本.md", "text/markdown", mdBytes))
                        .param("kbId", kbId).param("title", "另一份资料")
                        .header(AUTH, bearer(teacher)).header(IK, key()))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("DUPLICATE_CONTENT"))
                .andExpect(jsonPath("$.details.existingMaterialId").value(materialId))
                .andExpect(jsonPath("$.details.existingVersionId").value(v2))
                .andExpect(jsonPath("$.details.existingVersionNo").value(2))
                .andExpect(jsonPath("$.details.status").value("PUBLISHED"))
                .andExpect(jsonPath("$.details.title").value("课程笔记"))
                .andExpect(jsonPath("$.details.suggestion").value("USE_EXISTING_MATERIAL"));
        mvc.perform(multipart("/api/v1/courses/" + courseId + "/materials")
                        .file(new MockMultipartFile("file", "新内容.txt", "text/plain", "完全不同的课程内容，用来触发同名冲突。".getBytes(StandardCharsets.UTF_8)))
                        .param("kbId", kbId).param("title", "课程笔记")
                        .header(AUTH, bearer(teacher)).header(IK, key()))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("MATERIAL_TITLE_EXISTS"))
                .andExpect(jsonPath("$.details.existingMaterialId").value(materialId));
        // different KB is a separate duplicate scope and allows a same-title, same-content upload
        mvc.perform(multipart("/api/v1/courses/" + courseId + "/materials")
                        .file(new MockMultipartFile("file", "副本.md", "text/markdown", mdBytes))
                        .param("kbId", kbId2).param("title", "课程笔记")
                        .header(AUTH, bearer(teacher)).header(IK, key()))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.reused").value(false));
    }

    // ================================================================== conflicts, retry, draft deletion

    @Test
    void conflictsRetryAndDraftDeletion() throws Exception {
        User teacher = seedUser("ct2_teacher", "TEACHER");
        User otherTeacher = seedUser("ct2_other_teacher", "TEACHER");
        String courseId = seedCourse(teacher.id, "冲突与重试测试课程");
        String kbId = seedKb(courseId, teacher.id, "资料库");
        String kb2 = seedKb(courseId, teacher.id, "第二资料库");

        // ---- synchronous upload validation never creates rows
        mvc.perform(multipart("/api/v1/courses/" + courseId + "/materials")
                        .param("kbId", kbId).param("title", "没有文件")
                        .header(AUTH, bearer(teacher)).header(IK, key()))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.details.fields[0].field").value("file"));
        mvc.perform(multipart("/api/v1/courses/" + courseId + "/materials")
                        .file(new MockMultipartFile("file", "payload.exe", "application/octet-stream", new byte[]{1, 2, 3}))
                        .param("kbId", kbId).param("title", "可执行文件")
                        .header(AUTH, bearer(teacher)).header(IK, key()))
                .andExpect(status().isUnsupportedMediaType())
                .andExpect(jsonPath("$.code").value("FILE_TYPE_UNSUPPORTED"));
        mvc.perform(multipart("/api/v1/courses/" + courseId + "/materials")
                        .file(new MockMultipartFile("file", "fake.pdf", "application/pdf", "not a pdf".getBytes(StandardCharsets.UTF_8)))
                        .param("kbId", kbId).param("title", "假PDF")
                        .header(AUTH, bearer(teacher)).header(IK, key()))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("FILE_FORMAT_MISMATCH"));
        mvc.perform(multipart("/api/v1/courses/" + courseId + "/materials")
                        .file(new MockMultipartFile("file", "empty.txt", "text/plain", "  \n\t \n".getBytes(StandardCharsets.UTF_8)))
                        .param("kbId", kbId).param("title", "空文本")
                        .header(AUTH, bearer(teacher)).header(IK, key()))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("FILE_EMPTY"));
        mvc.perform(multipart("/api/v1/courses/" + courseId + "/materials")
                        .file(new MockMultipartFile("file", "ok.txt", "text/plain", "有效文本内容。".getBytes(StandardCharsets.UTF_8)))
                        .param("kbId", Ids.newId()).param("title", "不存在知识库")
                        .header(AUTH, bearer(teacher)).header(IK, key()))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("KB_NOT_FOUND"));
        mvc.perform(multipart("/api/v1/courses/" + courseId + "/materials")
                        .file(new MockMultipartFile("file", "ok.txt", "text/plain", "有效文本内容。".getBytes(StandardCharsets.UTF_8)))
                        .param("kbId", kbId).param("title", "布尔字面量错误").param("allowDuplicateTitle", "yes")
                        .header(AUTH, bearer(teacher)).header(IK, key()))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.details.fields[0].field").value("allowDuplicateTitle"));
        mvc.perform(multipart("/api/v1/courses/" + courseId + "/materials")
                        .file(new MockMultipartFile("file", "a.txt", "text/plain", "内容".getBytes(StandardCharsets.UTF_8)))
                        .param("kbId", kbId).param("title", "x".repeat(151))
                        .header(AUTH, bearer(teacher)).header(IK, key()))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.details.fields[0].field").value("title"))
                .andExpect(jsonPath("$.details.fields[0].code").value("TOO_LONG"));
        assertEquals(0, count("SELECT COUNT(*) FROM material WHERE course_id=?", courseId));
        assertEquals(0, count("SELECT COUNT(*) FROM ingest_task"));
        int failures = count("SELECT COUNT(*) FROM audit_event WHERE action='MATERIAL_UPLOADED' AND result='FAILED' AND audience='COURSE'");
        assertTrue(failures >= 3, "sync file validation failures are audited as failed MATERIAL_UPLOADED, got " + failures);
        for (String meta : jdbc.queryForList("SELECT metadata_json FROM audit_event WHERE action='MATERIAL_UPLOADED' AND result='FAILED'", String.class)) {
            assertFalse(meta.contains("payload.exe"));
            assertFalse(meta.contains("可执行文件"));
        }

        // ---- E2 title conflict / duplicate content / allowDuplicateTitle
        byte[] contentA = "资料甲：课程总评成绩由过程考核成绩与期末考试成绩共同构成，过程考核占比百分之四十。".getBytes(StandardCharsets.UTF_8);
        byte[] contentB = "资料乙：实验成绩由实验报告与课堂演示两部分构成，实验报告占比百分之六十。".getBytes(StandardCharsets.UTF_8);
        byte[] contentC = "资料丙：期末考试采用闭卷形式，重点考查课程核心概念、基本方法与综合应用能力。".getBytes(StandardCharsets.UTF_8);
        byte[] contentD = "资料丁：请同学们合理安排复习计划，诚信应考，并在考试前完成所有实验报告。".getBytes(StandardCharsets.UTF_8);
        MvcResult r1 = upload(teacher, courseId, kbId, "资料甲", "资料甲.txt", contentA, key());
        JsonNode j1 = json(r1);
        String m1 = j1.get("material").get("id").asText();
        String v1 = j1.get("version").get("id").asText();
        String t1 = j1.get("task").get("id").asText();
        awaitTask(teacher, t1, "SUCCEEDED");

        mvc.perform(multipart("/api/v1/courses/" + courseId + "/materials")
                        .file(new MockMultipartFile("file", "资料乙.txt", "text/plain", contentB))
                        .param("kbId", kbId).param("title", "资料甲")
                        .header(AUTH, bearer(teacher)).header(IK, key()))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("MATERIAL_TITLE_EXISTS"))
                .andExpect(jsonPath("$.details.existingMaterialId").value(m1))
                .andExpect(jsonPath("$.details.title").value("资料甲"));
        // same title explicitly allowed, but content is identical -> DUPLICATE_CONTENT (title check passed)
        mvc.perform(multipart("/api/v1/courses/" + courseId + "/materials")
                        .file(new MockMultipartFile("file", "资料甲副本.txt", "text/plain", contentA))
                        .param("kbId", kbId).param("title", "资料甲").param("allowDuplicateTitle", "true")
                        .header(AUTH, bearer(teacher)).header(IK, key()))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("DUPLICATE_CONTENT"))
                .andExpect(jsonPath("$.details.existingMaterialId").value(m1))
                .andExpect(jsonPath("$.details.existingVersionId").value(v1))
                .andExpect(jsonPath("$.details.existingVersionNo").value(1))
                .andExpect(jsonPath("$.details.status").value("PENDING_PUBLISH"))
                .andExpect(jsonPath("$.details.suggestion").value("USE_EXISTING_MATERIAL"));
        // same title allowed and different content -> new material
        MvcResult r2 = upload(teacher, courseId, kbId, "资料甲", "资料丙.txt", contentC, key(), "true");
        assertEquals(201, r2.getResponse().getStatus());
        String m2 = json(r2).get("material").get("id").asText();
        String t21 = json(r2).get("task").get("id").asText();
        assertNotEquals(m1, m2);
        awaitTask(teacher, t21, "SUCCEEDED");

        // ---- E6 active-draft conflict (different content) and same-content reuse
        mvc.perform(multipart("/api/v1/materials/" + m1 + "/versions")
                        .file(new MockMultipartFile("file", "资料乙.txt", "text/plain", contentB))
                        .header(AUTH, bearer(teacher)).header(IK, key()))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("DRAFT_VERSION_EXISTS"))
                .andExpect(jsonPath("$.details.existingVersionId").value(v1))
                .andExpect(jsonPath("$.details.existingStatus").value("PENDING_PUBLISH"));
        mvc.perform(multipart("/api/v1/materials/" + m1 + "/versions")
                        .file(new MockMultipartFile("file", "资料甲再次.txt", "text/plain", contentA))
                        .header(AUTH, bearer(teacher)).header(IK, key()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.reused").value(true))
                .andExpect(jsonPath("$.version.id").value(v1))
                .andExpect(jsonPath("$.task.id").value(t1))
                .andExpect(jsonPath("$.material.versionCount").value(1));
        assertEquals(1, count("SELECT COUNT(*) FROM material_version WHERE material_id=?", m1));

        // ---- publish v1 so a following revision gets a real previous effective id
        String etag1 = etagOf(teacher, v1);
        publishOk(teacher, v1, etag1, "{\"acknowledgeWarnings\":false}");

        // ---- revision -> v2; draft exists; delete draft E11
        MvcResult revRes = mvc.perform(multipart("/api/v1/materials/" + m1 + "/versions")
                        .file(new MockMultipartFile("file", "资料乙.txt", "text/plain", contentB))
                        .header(AUTH, bearer(teacher)).header(IK, key()))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.version.versionNo").value(2))
                .andReturn();
        String v2 = json(revRes).get("version").get("id").asText();
        String t2 = json(revRes).get("task").get("id").asText();
        awaitTask(teacher, t2, "SUCCEEDED");
        String v2StorageKey = jdbc.queryForObject("SELECT storage_key FROM material_version WHERE id=?", String.class, v2);
        assertTrue(Files.exists(DATA_DIR.resolve("files").resolve(v2StorageKey)));
        mvc.perform(multipart("/api/v1/materials/" + m1 + "/versions")
                        .file(new MockMultipartFile("file", "资料丁.txt", "text/plain", contentD))
                        .header(AUTH, bearer(teacher)).header(IK, key()))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("DRAFT_VERSION_EXISTS"))
                .andExpect(jsonPath("$.details.existingVersionId").value(v2))
                .andExpect(jsonPath("$.details.existingStatus").value("PENDING_PUBLISH"));

        // E11 cannot delete the effective published version
        mvc.perform(delete("/api/v1/versions/" + v1).header(AUTH, bearer(teacher)).header(IK, key())
                        .header(CONFIRM, v1))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("VERSION_NOT_DELETABLE"));
        // confirmation header is mandatory and must equal the path id
        mvc.perform(delete("/api/v1/versions/" + v2).header(AUTH, bearer(teacher)).header(IK, key()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("CONFIRMATION_REQUIRED"))
                .andExpect(jsonPath("$.details.header").value("X-Confirm-Resource"));
        mvc.perform(delete("/api/v1/versions/" + v2).header(AUTH, bearer(teacher)).header(IK, key())
                        .header(CONFIRM, v1))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("CONFIRMATION_REQUIRED"))
                .andExpect(jsonPath("$.details").value(org.hamcrest.Matchers.not(containsString(v1))));
        String delKey = key();
        mvc.perform(delete("/api/v1/versions/" + v2).header(AUTH, bearer(teacher)).header(IK, delKey)
                        .header(CONFIRM, v2))
                .andExpect(status().isNoContent());
        assertEquals(1, count("SELECT COUNT(*) FROM audit_event WHERE action='VERSION_DELETED' AND object_id=? AND audience='COURSE'", v2));
        Map<String, Object> v2Row = jdbc.queryForMap("SELECT * FROM material_version WHERE id=?", v2);
        assertEquals("CANCELLED", v2Row.get("status"));
        assertNotNull(v2Row.get("deleted_at"));
        assertNotNull(v2Row.get("cancelled_at"));
        assertEquals("SUCCEEDED", jdbc.queryForObject("SELECT status FROM ingest_task WHERE id=?", String.class, t2),
                "the already-succeeded parse task is preserved; only active tasks are cancelled on version deletion");
        assertEquals(0, count("SELECT COUNT(*) FROM version_chunk WHERE version_id=?", v2));
        assertFalse(Files.exists(DATA_DIR.resolve("files").resolve(v2StorageKey)), "draft file removed immediately");
        assertEquals(1, count("SELECT COUNT(*) FROM purge_job WHERE target_type='MATERIAL_VERSION' AND target_id=?", v2));
        awaitPurgeSuccess("MATERIAL_VERSION", v2);
        mvc.perform(delete("/api/v1/versions/" + v2).header(AUTH, bearer(teacher)).header(IK, delKey)
                        .header(CONFIRM, v2))
                .andExpect(status().isNoContent())
                .andExpect(header().string("Idempotency-Replayed", "true"));
        assertEquals(1, count("SELECT COUNT(*) FROM audit_event WHERE action='VERSION_DELETED' AND object_id=?", v2),
                "replay must not duplicate VERSION_DELETED");
        mvc.perform(delete("/api/v1/versions/" + v2).header(AUTH, bearer(teacher)).header(IK, key())
                        .header(CONFIRM, v2))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("VERSION_NOT_FOUND"));
        assertEquals(1, count("SELECT COUNT(*) FROM material_version WHERE material_id=? AND deleted_at IS NULL", m1),
                "soft-deleted version disappeared from active history");

        // cancelled content can be uploaded again, and version numbers are not reused (max includes soft-deleted v2)
        MvcResult v3Res = mvc.perform(multipart("/api/v1/materials/" + m1 + "/versions")
                        .file(new MockMultipartFile("file", "资料乙重传.txt", "text/plain", contentB))
                        .header(AUTH, bearer(teacher)).header(IK, key()))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.version.versionNo").value(3))
                .andReturn();
        String v3 = json(v3Res).get("version").get("id").asText();
        awaitTask(teacher, json(v3Res).get("task").get("id").asText(), "SUCCEEDED");
        // a non-latest / non-failed version cannot be retried
        mvc.perform(post("/api/v1/versions/" + v3 + "/retry").header(AUTH, bearer(teacher)).header(IK, key()))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("VERSION_NOT_RETRYABLE"));

        // ---- scanned PDF without text: async FAILED/NO_EXTRACTABLE_TEXT, non-retryable, draft deletable
        MvcResult pdfRes = upload(teacher, courseId, kb2, "扫描件", "扫描件.pdf", emptyPdfBytes(), key());
        String m3 = json(pdfRes).get("material").get("id").asText();
        String v31 = json(pdfRes).get("version").get("id").asText();
        String t31 = json(pdfRes).get("task").get("id").asText();
        awaitTask(teacher, t31, "FAILED");
        mvc.perform(get("/api/v1/versions/" + v31).header(AUTH, bearer(teacher)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("FAILED"))
                .andExpect(jsonPath("$.failureCode").value("NO_EXTRACTABLE_TEXT"))
                .andExpect(jsonPath("$.failureStage").value("PARSING"))
                .andExpect(jsonPath("$.retryable").value(false))
                .andExpect(jsonPath("$.canPublish").value(false))
                .andExpect(jsonPath("$.chunkCount").value(0))
                .andExpect(jsonPath("$.extractedCharCount").value(0));
        mvc.perform(get("/api/v1/versions/" + v31 + "/preview").header(AUTH, bearer(teacher)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.canPublish").value(false))
                .andExpect(jsonPath("$.blockingReasons[0].code").value("VERSION_NOT_PENDING_PUBLISH"))
                .andExpect(jsonPath("$.chunks.total").value(0));
        mvc.perform(post("/api/v1/versions/" + v31 + "/retry").header(AUTH, bearer(teacher)).header(IK, key()))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("TASK_NOT_RETRYABLE"));
        mvc.perform(get("/api/v1/courses/" + courseId + "/materials?kbId=" + kb2).header(AUTH, bearer(teacher)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.items[0].id").value(m3))
                .andExpect(jsonPath("$.items[0].status").value("UNPUBLISHED"))
                .andExpect(jsonPath("$.items[0].draftVersion.status").value("FAILED"))
                .andExpect(jsonPath("$.items[0].versionCount").value(1));
        mvc.perform(delete("/api/v1/versions/" + v31).header(AUTH, bearer(teacher)).header(IK, key())
                        .header(CONFIRM, v31))
                .andExpect(status().isNoContent());
        awaitPurgeSuccess("MATERIAL_VERSION", v31);
        mvc.perform(get("/api/v1/courses/" + courseId + "/materials?kbId=" + kb2).header(AUTH, bearer(teacher)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.items[0].id").value(m3))
                .andExpect(jsonPath("$.items[0].draftVersion").value(nullValue()))
                .andExpect(jsonPath("$.items[0].versionCount").value(0))
                .andExpect(jsonPath("$.items[0].effectiveVersion").value(nullValue()));
        mvc.perform(get("/api/v1/materials/" + m3 + "/versions").header(AUTH, bearer(teacher)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items").isEmpty());

        // ---- retryable infrastructure failure -> E10 creates attempt 2 / new build and reprocesses
        byte[] retryBytes = "重试资料：过程考核成绩包括实验成绩与作业成绩，实验成绩占比百分之六十，作业成绩占比百分之四十。".getBytes(StandardCharsets.UTF_8);
        MvcResult retryRes = upload(teacher, courseId, kb2, "重试资料", "重试资料.txt", retryBytes, key());
        String m4 = json(retryRes).get("material").get("id").asText();
        String v41 = json(retryRes).get("version").get("id").asText();
        String t41 = json(retryRes).get("task").get("id").asText();
        awaitTask(teacher, t41, "SUCCEEDED");
        String oldBuild = jdbc.queryForObject("SELECT build_id FROM ingest_task WHERE id=?", String.class, t41);
        String now = Times.now();
        jdbc.update("DELETE FROM version_chunk WHERE version_id=?", v41);
        jdbc.update("UPDATE material_version SET status='FAILED', failure_code='INTERNAL_ERROR', failure_stage='PARSING', "
                + "retryable=1, chunk_count=0, warning_count=0, warnings_json='[]', warning_digest='', "
                + "extracted_char_count=0, index_build_id=NULL, embedding_space_id=NULL, processed_at=?, updated_at=?, "
                + "row_version=row_version+1 WHERE id=?", now, now, v41);
        jdbc.update("UPDATE ingest_task SET status='FAILED', stage='PARSING', error_code='INTERNAL_ERROR', "
                + "error_detail='模拟可重试失败', retryable=1, finished_at=?, updated_at=? WHERE id=?", now, now, t41);
        mvc.perform(get("/api/v1/versions/" + v41).header(AUTH, bearer(teacher)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("FAILED"))
                .andExpect(jsonPath("$.failureCode").value("INTERNAL_ERROR"))
                .andExpect(jsonPath("$.retryable").value(true))
                .andExpect(jsonPath("$.canPublish").value(false));
        mvc.perform(post("/api/v1/versions/" + v41 + "/retry").header(AUTH, bearer(teacher)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("IDEMPOTENCY_KEY_REQUIRED"));
        mvc.perform(post("/api/v1/versions/" + v41 + "/retry").header(AUTH, bearer(otherTeacher)).header(IK, key()))
                .andExpect(status().isNotFound());
        String retryKey = key();
        MvcResult accepted = mvc.perform(post("/api/v1/versions/" + v41 + "/retry")
                        .header(AUTH, bearer(teacher)).header(IK, retryKey))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.version.status").value("PENDING"))
                .andExpect(jsonPath("$.version.failureCode").value(nullValue()))
                .andExpect(jsonPath("$.version.failureStage").value(nullValue()))
                .andExpect(jsonPath("$.version.retryable").value(false))
                .andExpect(jsonPath("$.version.chunkCount").value(0))
                .andExpect(jsonPath("$.task.attemptNo").value(2))
                .andExpect(jsonPath("$.task.status").value("QUEUED"))
                .andExpect(jsonPath("$.task.stage").value("QUEUED"))
                .andReturn();
        String t42 = json(accepted).get("task").get("id").asText();
        assertNotEquals(t41, t42);
        assertEquals(oldBuild, jdbc.queryForObject("SELECT build_id FROM ingest_task WHERE id=?", String.class, t41), "old task is preserved");
        assertNotEquals(oldBuild, jdbc.queryForObject("SELECT build_id FROM ingest_task WHERE id=?", String.class, t42));
        assertEquals(1, count("SELECT COUNT(*) FROM audit_event WHERE action='VERSION_RETRY_REQUESTED' AND object_id=? AND audience='COURSE'", v41));
        awaitTask(teacher, t42, "SUCCEEDED");
        mvc.perform(get("/api/v1/versions/" + v41).header(AUTH, bearer(teacher)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("PENDING_PUBLISH"))
                .andExpect(jsonPath("$.canPublish").value(true))
                .andExpect(jsonPath("$.chunkCount").value(greaterThan(0)))
                .andExpect(jsonPath("$.failureCode").value(nullValue()));
        assertEquals(2, count("SELECT COUNT(*) FROM ingest_task WHERE version_id=?", v41));
        assertEquals(1, count("SELECT COUNT(*) FROM ingest_task WHERE version_id=? AND status='FAILED'", v41));
        // same-key replay of E10 returns the original 202 acceptance snapshot (PENDING/QUEUED, attempt 2)
        mvc.perform(post("/api/v1/versions/" + v41 + "/retry").header(AUTH, bearer(teacher)).header(IK, retryKey))
                .andExpect(status().isAccepted())
                .andExpect(header().string("Idempotency-Replayed", "true"))
                .andExpect(jsonPath("$.task.attemptNo").value(2))
                .andExpect(jsonPath("$.task.status").value("QUEUED"))
                .andExpect(jsonPath("$.version.status").value("PENDING"));
        // a fresh key on the now-pending version is a state conflict
        mvc.perform(post("/api/v1/versions/" + v41 + "/retry").header(AUTH, bearer(teacher)).header(IK, key()))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("VERSION_NOT_RETRYABLE"));
        assertEquals(m4, jdbc.queryForObject("SELECT id FROM material WHERE id=?", String.class, m4));
    }

    // ================================================================== withdraw / restore / delete / tasks / audit

    @Test
    void withdrawRestoreDeleteTasksAuditAndAdminView() throws Exception {
        User teacher = seedUser("ct3_teacher", "TEACHER");
        User otherTeacher = seedUser("ct3_other_teacher", "TEACHER");
        User student = seedUser("ct3_student", "STUDENT");
        User admin = seedUser("ct3_admin", "ADMIN");
        String courseId = seedCourse(teacher.id, "撤回删除审计测试课程");
        seedMember(courseId, student.id, "STUDENT", "ACTIVE");
        String kbId = seedKb(courseId, teacher.id, "测试资料");

        byte[] contentA = ("第一章 课程总评\n"
                + "课程总评成绩 = 过程考核成绩 × 40% + 期末考试成绩 × 60%。\n"
                + "第二章 考试安排\n"
                + "期末考试采用闭卷形式，考试时间为一百二十分钟。\n").getBytes(StandardCharsets.UTF_8);
        byte[] contentB = ("第一章 课程总评\n"
                + "课程总评成绩 = 过程考核成绩 × 40% + 期末考试成绩 × 60%。\n"
                + "第二章 考试安排\n"
                + "期末考试采用闭卷形式，考试时间为一百二十分钟，请诚信应考。\n").getBytes(StandardCharsets.UTF_8);
        MvcResult up = upload(teacher, courseId, kbId, "课程笔记", "课程笔记.txt", contentA, key());
        JsonNode upj = json(up);
        String m1 = upj.get("material").get("id").asText();
        String v1 = upj.get("version").get("id").asText();
        String t1 = upj.get("task").get("id").asText();
        awaitTask(teacher, t1, "SUCCEEDED");
        String etag1 = etagOf(teacher, v1);
        String pubRid = "req-ct3-publish-0001";
        mvc.perform(post("/api/v1/versions/" + v1 + "/publish").header(AUTH, bearer(teacher)).header(IK, key())
                        .header("If-Match", etag1).header("X-Request-Id", pubRid)
                        .contentType(JSON).content("{\"acknowledgeWarnings\":false}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.material.status").value("PUBLISHED"));

        // ---- E4 rename (idempotent, teacher-only, validation)
        mvc.perform(patch("/api/v1/materials/" + m1).header(AUTH, bearer(teacher))
                        .contentType(JSON).content("{\"title\":\"新标题\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("IDEMPOTENCY_KEY_REQUIRED"));
        mvc.perform(patch("/api/v1/materials/" + m1).header(AUTH, bearer(student)).header(IK, key())
                        .contentType(JSON).content("{\"title\":\"新标题\"}"))
                .andExpect(status().isForbidden());
        mvc.perform(patch("/api/v1/materials/" + m1).header(AUTH, bearer(otherTeacher)).header(IK, key())
                        .contentType(JSON).content("{\"title\":\"新标题\"}"))
                .andExpect(status().isNotFound());
        mvc.perform(patch("/api/v1/materials/" + m1).header(AUTH, bearer(teacher)).header(IK, key())
                        .contentType(JSON).content("{\"title\":\"   \"}"))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.details.fields[0].field").value("title"));
        mvc.perform(patch("/api/v1/materials/" + m1).header(AUTH, bearer(teacher)).header(IK, key())
                        .contentType(JSON).content("{\"title\":\"" + "x".repeat(151) + "\"}"))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.details.fields[0].code").value("TOO_LONG"));
        mvc.perform(patch("/api/v1/materials/" + m1).header(AUTH, bearer(teacher)).header(IK, key())
                        .contentType(JSON).content("{}"))
                .andExpect(status().isUnprocessableEntity());
        String renameKey = key();
        mvc.perform(patch("/api/v1/materials/" + m1).header(AUTH, bearer(teacher)).header(IK, renameKey)
                        .contentType(JSON).content("{\"title\":\" 课程笔记（修订） \"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(m1))
                .andExpect(jsonPath("$.title").value("课程笔记（修订）"))
                .andExpect(jsonPath("$.status").value("PUBLISHED"))
                .andExpect(jsonPath("$.effectiveVersion.id").value(v1))
                .andExpect(jsonPath("$.versionCount").value(1));
        mvc.perform(patch("/api/v1/materials/" + m1).header(AUTH, bearer(teacher)).header(IK, renameKey)
                        .contentType(JSON).content("{\"title\":\" 课程笔记（修订） \"}"))
                .andExpect(status().isOk())
                .andExpect(header().string("Idempotency-Replayed", "true"))
                .andExpect(jsonPath("$.title").value("课程笔记（修订）"));
        assertEquals(1, count("SELECT COUNT(*) FROM audit_event WHERE action='MATERIAL_RENAMED' AND object_id=? AND audience='COURSE'", m1));
        mvc.perform(get("/api/v1/materials/" + m1).header(AUTH, bearer(student)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.title").value("课程笔记（修订）"));

        // ---- a revision draft exists when the material is withdrawn
        MvcResult revRes = mvc.perform(multipart("/api/v1/materials/" + m1 + "/versions")
                        .file(new MockMultipartFile("file", "修订版.txt", "text/plain", contentB))
                        .header(AUTH, bearer(teacher)).header(IK, key()))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.version.versionNo").value(2))
                .andReturn();
        String v2 = json(revRes).get("version").get("id").asText();
        String t2 = json(revRes).get("task").get("id").asText();
        awaitTask(teacher, t2, "SUCCEEDED");
        String v1StorageKey = jdbc.queryForObject("SELECT storage_key FROM material_version WHERE id=?", String.class, v1);
        String v2StorageKey = jdbc.queryForObject("SELECT storage_key FROM material_version WHERE id=?", String.class, v2);
        int v1Chunks = count("SELECT COUNT(*) FROM version_chunk WHERE version_id=?", v1);
        assertTrue(v1Chunks >= 1);

        // ---- E12 withdraw
        mvc.perform(post("/api/v1/materials/" + m1 + "/withdraw").header(AUTH, bearer(teacher)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("IDEMPOTENCY_KEY_REQUIRED"));
        mvc.perform(post("/api/v1/materials/" + m1 + "/withdraw").header(AUTH, bearer(student)).header(IK, key()))
                .andExpect(status().isForbidden());
        mvc.perform(post("/api/v1/materials/" + m1 + "/withdraw").header(AUTH, bearer(otherTeacher)).header(IK, key()))
                .andExpect(status().isNotFound());
        mvc.perform(post("/api/v1/materials/" + m1 + "/withdraw").header(AUTH, bearer(admin)).header(IK, key()))
                .andExpect(status().isForbidden());
        String withdrawKey = key();
        MvcResult withdrawRes = mvc.perform(post("/api/v1/materials/" + m1 + "/withdraw")
                        .header(AUTH, bearer(teacher)).header(IK, withdrawKey))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.material.status").value("WITHDRAWN"))
                .andExpect(jsonPath("$.effectiveVersionId").value(v1))
                .andExpect(jsonPath("$.material.effectiveVersion.id").value(v1))
                .andExpect(jsonPath("$.material.draftVersion").value(nullValue()))
                .andExpect(jsonPath("$.material.versionCount").value(2))
                .andExpect(jsonPath("$.affectedVersions.length()").value(1))
                .andExpect(jsonPath("$.affectedVersions[0].versionId").value(v2))
                .andExpect(jsonPath("$.affectedVersions[0].versionNo").value(2))
                .andExpect(jsonPath("$.affectedVersions[0].fromStatus").value("PENDING_PUBLISH"))
                .andExpect(jsonPath("$.affectedVersions[0].toStatus").value("CANCELLED"))
                .andExpect(jsonPath("$.withdrawnAt").isNotEmpty())
                .andExpect(jsonPath("$.restoredAt").value(nullValue()))
                .andReturn();
        String withdrawnAt = json(withdrawRes).get("withdrawnAt").asText();
        assertEquals("WITHDRAWN", jdbc.queryForObject("SELECT status FROM material WHERE id=?", String.class, m1));
        assertEquals(teacher.id, jdbc.queryForObject("SELECT withdrawn_by FROM material WHERE id=?", String.class, m1));
        assertNull(jdbc.queryForObject("SELECT restored_at FROM material WHERE id=?", String.class, m1));
        assertEquals("PUBLISHED", jdbc.queryForObject("SELECT status FROM material_version WHERE id=?", String.class, v1));
        assertEquals("CANCELLED", jdbc.queryForObject("SELECT status FROM material_version WHERE id=?", String.class, v2));
        assertNotNull(jdbc.queryForObject("SELECT cancelled_at FROM material_version WHERE id=?", String.class, v2));
        assertEquals("SUCCEEDED", jdbc.queryForObject("SELECT status FROM ingest_task WHERE id=?", String.class, t2),
                "withdraw cancels active tasks only; the already-succeeded parse task stays as history");
        assertEquals(1, count("SELECT COUNT(*) FROM audit_event WHERE action='MATERIAL_WITHDRAWN' AND object_id=? AND audience='COURSE'", m1));
        // withdrawal keeps chunks/files for restore
        assertEquals(v1Chunks, count("SELECT COUNT(*) FROM version_chunk WHERE version_id=?", v1));
        assertTrue(Files.exists(DATA_DIR.resolve("files").resolve(v1StorageKey)));

        // student loses visibility; teacher still sees it; withdrawn preview is read-only and not publishable
        mvc.perform(get("/api/v1/courses/" + courseId + "/materials").header(AUTH, bearer(student)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.total").value(0));
        mvc.perform(get("/api/v1/materials/" + m1).header(AUTH, bearer(student)))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("MATERIAL_NOT_FOUND"));
        mvc.perform(get("/api/v1/courses/" + courseId + "/materials?status=WITHDRAWN").header(AUTH, bearer(teacher)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.items[0].title").value("课程笔记（修订）"));
        mvc.perform(get("/api/v1/courses/" + courseId + "/materials?status=PUBLISHED").header(AUTH, bearer(teacher)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.total").value(0));
        mvc.perform(get("/api/v1/materials/" + m1).header(AUTH, bearer(teacher)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("WITHDRAWN"))
                .andExpect(jsonPath("$.effectiveVersion.id").value(v1))
                .andExpect(jsonPath("$.versionCount").value(2));
        mvc.perform(get("/api/v1/versions/" + v1 + "/preview").header(AUTH, bearer(teacher)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.material.status").value("WITHDRAWN"))
                .andExpect(jsonPath("$.effectiveVersionId").value(v1))
                .andExpect(jsonPath("$.canPublish").value(false))
                .andExpect(jsonPath("$.blockingReasons[*].code", hasItem("VERSION_NOT_PENDING_PUBLISH")))
                .andExpect(jsonPath("$.blockingReasons[*].code", hasItem("MATERIAL_WITHDRAWN")))
                .andExpect(jsonPath("$.chunks.total").value(v1Chunks));
        String etagWithdrawn = etagOf(teacher, v1);
        assertEquals(PreviewEtag.quoted(v1, Json.sha256Hex(contentA), 1, Json.sha256Hex("[]"), v1, "WITHDRAWN"), etagWithdrawn);
        // the cancelled draft can still be previewed but cannot be published (ETag current -> state conflict)
        String etagV2 = etagOf(teacher, v2);
        mvc.perform(post("/api/v1/versions/" + v2 + "/publish").header(AUTH, bearer(teacher)).header(IK, key())
                        .header("If-Match", etagV2).contentType(JSON).content("{\"acknowledgeWarnings\":true}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("VERSION_STATE_CONFLICT"));
        // natural idempotency: a repeated withdraw in the same state returns the current 200 result without a new audit
        mvc.perform(post("/api/v1/materials/" + m1 + "/withdraw").header(AUTH, bearer(teacher)).header(IK, key()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.material.status").value("WITHDRAWN"))
                .andExpect(jsonPath("$.effectiveVersionId").value(v1))
                .andExpect(jsonPath("$.affectedVersions").isEmpty())
                .andExpect(jsonPath("$.withdrawnAt").value(withdrawnAt));
        assertEquals(1, count("SELECT COUNT(*) FROM audit_event WHERE action='MATERIAL_WITHDRAWN'"));

        // ---- E13 restore
        mvc.perform(post("/api/v1/materials/" + m1 + "/restore").header(AUTH, bearer(student)).header(IK, key()))
                .andExpect(status().isForbidden());
        String restoreKey = key();
        MvcResult restoreRes = mvc.perform(post("/api/v1/materials/" + m1 + "/restore")
                        .header(AUTH, bearer(teacher)).header(IK, restoreKey))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.material.status").value("PUBLISHED"))
                .andExpect(jsonPath("$.effectiveVersionId").value(v1))
                .andExpect(jsonPath("$.material.effectiveVersion.id").value(v1))
                .andExpect(jsonPath("$.affectedVersions").isEmpty())
                .andExpect(jsonPath("$.withdrawnAt").value(withdrawnAt))
                .andExpect(jsonPath("$.restoredAt").isNotEmpty())
                .andReturn();
        assertNotNull(jdbc.queryForObject("SELECT restored_at FROM material WHERE id=?", String.class, m1));
        assertEquals("PUBLISHED", jdbc.queryForObject("SELECT status FROM material_version WHERE id=?", String.class, v1));
        assertEquals("CANCELLED", jdbc.queryForObject("SELECT status FROM material_version WHERE id=?", String.class, v2),
                "cancelled drafts must not be restored");
        assertEquals(1, count("SELECT COUNT(*) FROM audit_event WHERE action='MATERIAL_RESTORED' AND object_id=? AND audience='COURSE'", m1));
        mvc.perform(get("/api/v1/courses/" + courseId + "/materials").header(AUTH, bearer(student)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.items[0].effectiveVersion.id").value(v1));
        mvc.perform(get("/api/v1/materials/" + m1).header(AUTH, bearer(student)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("PUBLISHED"));
        mvc.perform(post("/api/v1/materials/" + m1 + "/restore").header(AUTH, bearer(teacher)).header(IK, key()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.material.status").value("PUBLISHED"))
                .andExpect(jsonPath("$.restoredAt").value(json(restoreRes).get("restoredAt").asText()));
        assertEquals(1, count("SELECT COUNT(*) FROM audit_event WHERE action='MATERIAL_RESTORED'"));

        // ---- E15 task list
        mvc.perform(get("/api/v1/courses/" + courseId + "/tasks").header(AUTH, bearer(teacher)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(2))
                .andExpect(jsonPath("$.items[0].materialId").value(m1))
                .andExpect(jsonPath("$.items[0].materialTitle").value("课程笔记（修订）"))
                .andExpect(jsonPath("$.items[0].versionNo").value(2))
                .andExpect(jsonPath("$.items[0].courseId").value(courseId))
                .andExpect(jsonPath("$.items[0].attemptNo").value(1))
                .andExpect(jsonPath("$.items[0].durationMs").isNumber());
        mvc.perform(get("/api/v1/courses/" + courseId + "/tasks?versionId=" + v1).header(AUTH, bearer(teacher)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.items[0].id").value(t1))
                .andExpect(jsonPath("$.items[0].versionNo").value(1))
                .andExpect(jsonPath("$.items[0].status").value("SUCCEEDED"))
                .andExpect(jsonPath("$.items[0].stage").value("DONE"))
                .andExpect(jsonPath("$.items[0].progress").value(100));
        mvc.perform(get("/api/v1/courses/" + courseId + "/tasks?status=SUCCEEDED&stage=DONE").header(AUTH, bearer(teacher)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.total").value(2));
        mvc.perform(get("/api/v1/courses/" + courseId + "/tasks?status=FAILED").header(AUTH, bearer(teacher)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.total").value(0));
        String from = Times.format(Instant.now().minusSeconds(3600));
        String to = Times.format(Instant.now().plusSeconds(3600));
        mvc.perform(get("/api/v1/courses/" + courseId + "/tasks?createdFrom=" + from + "&createdTo=" + to)
                        .header(AUTH, bearer(teacher)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.total").value(2));
        mvc.perform(get("/api/v1/courses/" + courseId + "/tasks?status=NOPE").header(AUTH, bearer(teacher)))
                .andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.details.fields[0].field").value("status"));
        mvc.perform(get("/api/v1/courses/" + courseId + "/tasks?materialId=bad").header(AUTH, bearer(teacher)))
                .andExpect(status().isUnprocessableEntity());
        mvc.perform(get("/api/v1/courses/" + courseId + "/tasks?createdFrom=not-a-date").header(AUTH, bearer(teacher)))
                .andExpect(status().isUnprocessableEntity());
        mvc.perform(get("/api/v1/courses/" + courseId + "/tasks?createdFrom=" + to + "&createdTo=" + from)
                        .header(AUTH, bearer(teacher)))
                .andExpect(status().isUnprocessableEntity());
        mvc.perform(get("/api/v1/courses/" + courseId + "/tasks?pageSize=101").header(AUTH, bearer(teacher)))
                .andExpect(status().isUnprocessableEntity());
        mvc.perform(get("/api/v1/courses/" + courseId + "/tasks").header(AUTH, bearer(student)))
                .andExpect(status().isForbidden());
        mvc.perform(get("/api/v1/courses/" + courseId + "/tasks").header(AUTH, bearer(otherTeacher)))
                .andExpect(status().isNotFound());
        mvc.perform(get("/api/v1/courses/" + courseId + "/tasks").header(AUTH, bearer(admin)))
                .andExpect(status().isForbidden());

        // ---- E16 task detail: teacher vs admin metadata view
        mvc.perform(get("/api/v1/tasks/" + t1).header(AUTH, bearer(teacher)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(t1))
                .andExpect(jsonPath("$.versionId").value(v1))
                .andExpect(jsonPath("$.materialId").value(m1))
                .andExpect(jsonPath("$.materialTitle").value("课程笔记（修订）"))
                .andExpect(jsonPath("$.versionNo").value(1))
                .andExpect(jsonPath("$.courseId").value(courseId))
                .andExpect(jsonPath("$.attemptNo").value(1))
                .andExpect(jsonPath("$.status").value("SUCCEEDED"))
                .andExpect(jsonPath("$.stage").value("DONE"))
                .andExpect(jsonPath("$.progress").value(100))
                .andExpect(jsonPath("$.retryable").value(false))
                .andExpect(jsonPath("$.requestId").value(json(up).get("task").get("requestId").asText()));
        mvc.perform(get("/api/v1/tasks/" + t1).header(AUTH, bearer(otherTeacher)))
                .andExpect(status().isNotFound());
        mvc.perform(get("/api/v1/tasks/" + t1).header(AUTH, bearer(student)))
                .andExpect(status().isForbidden());
        mvc.perform(get("/api/v1/tasks/" + Ids.newId()).header(AUTH, bearer(teacher)))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("TASK_NOT_FOUND"));
        mvc.perform(get("/api/v1/tasks/" + Ids.newId()).header(AUTH, bearer(admin)))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("TASK_NOT_FOUND"));
        MvcResult adminTaskRes = mvc.perform(get("/api/v1/tasks/" + t1).header(AUTH, bearer(admin)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(t1))
                .andExpect(jsonPath("$.courseId").value(courseId))
                .andExpect(jsonPath("$.versionId").value(v1))
                .andExpect(jsonPath("$.status").value("SUCCEEDED"))
                .andReturn();
        JsonNode adminTask = json(adminTaskRes);
        assertFalse(adminTask.has("materialId"), "admin task view must not expose materialId");
        assertFalse(adminTask.has("materialTitle"), "admin task view must not expose materialTitle");
        assertFalse(adminTask.has("versionNo"), "admin task view must not expose versionNo");

        // ---- E17 course audit
        MvcResult auditRes = mvc.perform(get("/api/v1/courses/" + courseId + "/audit-events")
                        .header(AUTH, bearer(teacher)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].action").isNotEmpty())
                .andExpect(jsonPath("$.items[0].requestId").isNotEmpty())
                .andExpect(jsonPath("$.items[0].audience").value("COURSE"))
                .andReturn();
        JsonNode auditJson = json(auditRes);
        int courseAuditCount = count("SELECT COUNT(*) FROM audit_event WHERE course_id=? AND audience='COURSE'", courseId);
        assertEquals(courseAuditCount, auditJson.get("total").asInt());
        List<String> actions = new ArrayList<>();
        for (JsonNode e : auditJson.get("items")) actions.add(e.get("action").asText());
        for (String expected : List.of("MATERIAL_UPLOADED", "MATERIAL_RENAMED", "MATERIAL_VERSION_UPLOADED",
                "VERSION_PREVIEWED", "VERSION_PUBLISHED", "MATERIAL_WITHDRAWN", "MATERIAL_RESTORED", "TASK_SUCCEEDED")) {
            assertTrue(actions.contains(expected), "missing audit action " + expected + " in " + actions);
        }
        for (JsonNode e : auditJson.get("items")) {
            assertFalse(e.toString().contains("课程笔记.txt"), "audit must not contain the original filename");
            assertFalse(e.toString().contains("课程总评成绩"), "audit must not contain document text");
        }
        mvc.perform(get("/api/v1/courses/" + courseId + "/audit-events?action=VERSION_PUBLISHED")
                        .header(AUTH, bearer(teacher)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.items[0].objectId").value(v1))
                .andExpect(jsonPath("$.items[0].requestId").value(pubRid))
                .andExpect(jsonPath("$.items[0].result").value("SUCCESS"));
        mvc.perform(get("/api/v1/courses/" + courseId + "/audit-events?action=MATERIAL_RENAMED")
                        .header(AUTH, bearer(teacher)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.total").value(1));
        mvc.perform(get("/api/v1/courses/" + courseId + "/audit-events?result=FAILED")
                        .header(AUTH, bearer(teacher)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.total").value(0));
        mvc.perform(get("/api/v1/courses/" + courseId + "/audit-events?occurredFrom=" + to + "&occurredTo=" + from)
                        .header(AUTH, bearer(teacher)))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("AUDIT_QUERY_RANGE_INVALID"));
        long longAgo = Instant.now().minusSeconds(200L * 24 * 3600).toEpochMilli();
        mvc.perform(get("/api/v1/courses/" + courseId + "/audit-events?occurredFrom="
                        + Times.format(Instant.ofEpochMilli(longAgo)))
                        .header(AUTH, bearer(teacher)))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("AUDIT_QUERY_RANGE_INVALID"));
        mvc.perform(get("/api/v1/courses/" + courseId + "/audit-events?occurredFrom=not-a-date")
                        .header(AUTH, bearer(teacher)))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
        mvc.perform(get("/api/v1/courses/" + courseId + "/audit-events").header(AUTH, bearer(student)))
                .andExpect(status().isForbidden());
        mvc.perform(get("/api/v1/courses/" + courseId + "/audit-events").header(AUTH, bearer(otherTeacher)))
                .andExpect(status().isNotFound());
        mvc.perform(get("/api/v1/courses/" + courseId + "/audit-events").header(AUTH, bearer(admin)))
                .andExpect(status().isForbidden());

        // ---- seed a QA attempt that cites this material (plus an unrelated attempt) for E14 redaction
        String chunkId = jdbc.queryForObject("SELECT id FROM version_chunk WHERE version_id=? ORDER BY chunk_no LIMIT 1",
                String.class, v1);
        String qaSession = Ids.newId();
        String turnId = Ids.newId();
        String snapshotId = Ids.newId();
        String attemptCited = Ids.newId();
        String attemptOther = Ids.newId();
        String citationId = Ids.newId();
        String nowIso = Times.now();
        jdbc.update("INSERT INTO qa_session (id,user_id,course_id,title,title_source,knowledge_base_ids,turn_count,"
                        + "status,row_version,created_at,updated_at) VALUES (?,?,?,?,'AUTO',?,1,'ACTIVE',0,?,?)",
                qaSession, student.id, courseId, "考试安排问答", "[\"" + kbId + "\"]", nowIso, nowIso);
        jdbc.update("INSERT INTO qa_snapshot (id,turn_id,course_id,knowledge_base_ids,snapshot_hash,captured_at) "
                + "VALUES (?,?,?,?,?,?)", snapshotId, turnId, courseId, "[\"" + kbId + "\"]", "snap-hash", nowIso);
        jdbc.update("INSERT INTO qa_turn (id,session_id,turn_no,question,snapshot_id,current_attempt_id,attempt_count,"
                        + "created_at,updated_at) VALUES (?,?,1,?,?,?,1,?,?)",
                turnId, qaSession, "期末考试怎么考？", snapshotId, attemptCited, nowIso, nowIso);
        jdbc.update("INSERT INTO qa_snapshot_version (snapshot_id,version_id,material_id,kb_id,material_title,version_no,"
                        + "file_type,content_hash,embedding_space_id,index_build_id) VALUES (?,?,?,?,?,?,?,?,?,?)",
                snapshotId, v1, m1, kbId, "课程笔记（修订）", 1, "TXT", Json.sha256Hex(contentA),
                "local-hash-1024", jdbc.queryForObject("SELECT index_build_id FROM material_version WHERE id=?", String.class, v1));
        jdbc.update("INSERT INTO qa_attempt (id,turn_id,attempt_no,snapshot_id,request_id,status,stage,result_type,"
                        + "answer_markdown,draft_markdown,accepted_at,completed_at,updated_at,run_epoch,row_version,created_at) "
                        + "VALUES (?,?,1,?,?,'COMPLETED','DONE','GROUNDED',?,?,?,?,?,0,0,?)",
                attemptCited, turnId, snapshotId, "qa-request-cited-0001", "secret answer one", "secret draft one",
                nowIso, nowIso, nowIso, nowIso);
        jdbc.update("INSERT INTO qa_attempt (id,turn_id,attempt_no,snapshot_id,request_id,status,stage,result_type,"
                        + "answer_markdown,draft_markdown,accepted_at,completed_at,updated_at,run_epoch,row_version,created_at) "
                        + "VALUES (?,?,2,?,?,'COMPLETED','DONE','GROUNDED',?,?,?,?,?,0,0,?)",
                attemptOther, turnId, snapshotId, "qa-request-other-0002", "unrelated answer", null,
                nowIso, nowIso, nowIso, nowIso);
        jdbc.update("INSERT INTO qa_citation (id,attempt_id,ref_no,chunk_id,version_id,material_id,material_title_snapshot,"
                        + "version_no_snapshot,file_type_snapshot,locator_json,locator_label,quote_text,quote_truncated,created_at) "
                        + "VALUES (?,?,1,?,?,?,?,1,'TXT',?,?,?,0,?)",
                citationId, attemptCited, chunkId, v1, m1, "课程笔记（修订）",
                "{\"type\":\"TXT\",\"lineStart\":1,\"lineEnd\":1}", "第 1 行", "课程总评成绩 = 过程考核成绩 × 40% + 期末考试成绩 × 60%。", nowIso);

        // ---- E14 permanent delete
        mvc.perform(delete("/api/v1/materials/" + m1).header(AUTH, bearer(teacher)).header(CONFIRM, m1))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("IDEMPOTENCY_KEY_REQUIRED"));
        mvc.perform(delete("/api/v1/materials/" + m1).header(AUTH, bearer(teacher)).header(IK, key()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("CONFIRMATION_REQUIRED"))
                .andExpect(jsonPath("$.details.header").value("X-Confirm-Resource"));
        mvc.perform(delete("/api/v1/materials/" + m1).header(AUTH, bearer(teacher)).header(IK, key())
                        .header(CONFIRM, v1))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("CONFIRMATION_REQUIRED"))
                .andExpect(jsonPath("$.details").value(org.hamcrest.Matchers.not(containsString(v1))));
        mvc.perform(delete("/api/v1/materials/" + m1).header(AUTH, bearer(otherTeacher)).header(IK, key())
                        .header(CONFIRM, m1))
                .andExpect(status().isNotFound());
        mvc.perform(delete("/api/v1/materials/" + m1).header(AUTH, bearer(student)).header(IK, key())
                        .header(CONFIRM, m1))
                .andExpect(status().isForbidden());
        String deleteKey = key();
        String deleteRid = "req-ct3-delete-0001";
        mvc.perform(delete("/api/v1/materials/" + m1).header(AUTH, bearer(teacher)).header(IK, deleteKey)
                        .header(CONFIRM, m1).header("X-Request-Id", deleteRid))
                .andExpect(status().isNoContent());

        Map<String, Object> deleted = jdbc.queryForMap("SELECT * FROM material WHERE id=?", m1);
        assertEquals("DELETED", deleted.get("status"));
        assertNotNull(deleted.get("deleted_at"));
        assertEquals(teacher.id, deleted.get("deleted_by"));
        assertNull(deleted.get("effective_version_id"));
        assertEquals(0, count("SELECT COUNT(*) FROM version_chunk WHERE version_id IN (SELECT id FROM material_version WHERE material_id=?)", m1));
        assertEquals("SUCCEEDED", jdbc.queryForObject("SELECT status FROM ingest_task WHERE id=?", String.class, t1),
                "terminal task history is preserved; only active tasks are cancelled");
        assertEquals("SUCCEEDED", jdbc.queryForObject("SELECT status FROM ingest_task WHERE id=?", String.class, t2));
        assertFalse(Files.exists(DATA_DIR.resolve("files").resolve(v1StorageKey)), "deleted material file removed");
        assertFalse(Files.exists(DATA_DIR.resolve("files").resolve(v2StorageKey)), "deleted material file removed");
        assertEquals(1, count("SELECT COUNT(*) FROM purge_job WHERE target_type='MATERIAL' AND target_id=?", m1));
        assertEquals(1, count("SELECT COUNT(*) FROM audit_event WHERE action='MATERIAL_DELETED' AND object_id=? AND audience='COURSE' AND request_id=?", m1, deleteRid));
        // attempts that cited the deleted material are redacted; unrelated attempts are untouched
        Map<String, Object> citedRow = jdbc.queryForMap("SELECT * FROM qa_attempt WHERE id=?", attemptCited);
        assertNull(citedRow.get("answer_markdown"));
        assertNull(citedRow.get("draft_markdown"));
        assertNotNull(citedRow.get("redacted_at"));
        assertEquals("SOURCE_DELETED", citedRow.get("redaction_reason"));
        Map<String, Object> otherRow = jdbc.queryForMap("SELECT * FROM qa_attempt WHERE id=?", attemptOther);
        assertEquals("unrelated answer", otherRow.get("answer_markdown"));
        assertNull(otherRow.get("redacted_at"));
        // all entries blocked immediately
        mvc.perform(get("/api/v1/courses/" + courseId + "/materials").header(AUTH, bearer(teacher)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.total").value(0));
        mvc.perform(get("/api/v1/materials/" + m1).header(AUTH, bearer(teacher)))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("MATERIAL_NOT_FOUND"));
        mvc.perform(get("/api/v1/materials/" + m1 + "/versions").header(AUTH, bearer(teacher)))
                .andExpect(status().isNotFound());
        mvc.perform(get("/api/v1/versions/" + v1).header(AUTH, bearer(teacher)))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("VERSION_NOT_FOUND"));
        mvc.perform(get("/api/v1/versions/" + v1 + "/preview").header(AUTH, bearer(teacher)))
                .andExpect(status().isNotFound());
        mvc.perform(get("/api/v1/courses/" + courseId + "/tasks").header(AUTH, bearer(teacher)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.total").value(0));
        mvc.perform(get("/api/v1/tasks/" + t1).header(AUTH, bearer(teacher)))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("TASK_NOT_FOUND"));
        // admin still reads task metadata for a deleted material, without material fields
        mvc.perform(get("/api/v1/tasks/" + t1).header(AUTH, bearer(admin)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(t1))
                .andExpect(jsonPath("$.courseId").value(courseId))
                .andExpect(jsonPath("$.materialTitle").doesNotExist());
        // replay 204; new key is 404; audit is not duplicated
        mvc.perform(delete("/api/v1/materials/" + m1).header(AUTH, bearer(teacher)).header(IK, deleteKey)
                        .header(CONFIRM, m1))
                .andExpect(status().isNoContent())
                .andExpect(header().string("Idempotency-Replayed", "true"));
        assertEquals(1, count("SELECT COUNT(*) FROM audit_event WHERE action='MATERIAL_DELETED'"));
        mvc.perform(delete("/api/v1/materials/" + m1).header(AUTH, bearer(teacher)).header(IK, key())
                        .header(CONFIRM, m1))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("MATERIAL_NOT_FOUND"));
        // purge job completes and verifies files/chunks are gone
        awaitPurgeSuccess("MATERIAL", m1);
        assertEquals(0, count("SELECT COUNT(*) FROM version_chunk WHERE version_id IN (SELECT id FROM material_version WHERE material_id=?)", m1));
        // course audit remains readable after deletion and includes MATERIAL_DELETED
        mvc.perform(get("/api/v1/courses/" + courseId + "/audit-events?action=MATERIAL_DELETED")
                        .header(AUTH, bearer(teacher)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.items[0].objectId").value(m1))
                .andExpect(jsonPath("$.items[0].requestId").value(deleteRid))
                .andExpect(jsonPath("$.items[0].metadata.previousStatus").value("PUBLISHED"));
    }

    // ================================================================== helpers

    private MvcResult upload(User actor, String courseId, String kbId, String title, String filename,
                             byte[] bytes, String ik) throws Exception {
        return upload(actor, courseId, kbId, title, filename, bytes, ik, null);
    }

    private MvcResult upload(User actor, String courseId, String kbId, String title, String filename,
                             byte[] bytes, String ik, String allowDuplicateTitle) throws Exception {
        var req = multipart("/api/v1/courses/" + courseId + "/materials")
                .file(new MockMultipartFile("file", filename, "application/octet-stream", bytes))
                .param("kbId", kbId).param("title", title)
                .header(AUTH, bearer(actor)).header(IK, ik);
        if (allowDuplicateTitle != null) req.param("allowDuplicateTitle", allowDuplicateTitle);
        MvcResult res = mvc.perform(req).andReturn();
        assertEquals(201, res.getResponse().getStatus(), "upload failed: " + res.getResponse().getContentAsString(StandardCharsets.UTF_8));
        return res;
    }

    private String etagOf(User actor, String versionId) throws Exception {
        MvcResult res = mvc.perform(get("/api/v1/versions/" + versionId + "/preview")
                        .header(AUTH, bearer(actor)))
                .andExpect(status().isOk()).andReturn();
        return res.getResponse().getHeader("ETag");
    }

    private void publishOk(User actor, String versionId, String etag, String body) throws Exception {
        mvc.perform(post("/api/v1/versions/" + versionId + "/publish").header(AUTH, bearer(actor))
                        .header(IK, key()).header("If-Match", etag).contentType(JSON).content(body))
                .andExpect(status().isOk());
    }

    private static byte[] emptyPdfBytes() throws Exception {
        try (org.apache.pdfbox.pdmodel.PDDocument document = new org.apache.pdfbox.pdmodel.PDDocument();
             java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream()) {
            document.addPage(new org.apache.pdfbox.pdmodel.PDPage());
            document.save(bos);
            return bos.toByteArray();
        }
    }

    private static String key() {
        return Ids.newId();
    }

    private static String bearer(User user) {
        return "Bearer " + user.token();
    }

    private static JsonNode json(MvcResult result) throws Exception {
        return Json.mapper().readTree(result.getResponse().getContentAsString(StandardCharsets.UTF_8));
    }

    private static String txtContent() {
        StringBuilder sb = new StringBuilder();
        sb.append("第一章 课程安排与学习目标\n");
        for (int i = 1; i <= 6; i++) {
            sb.append("第").append(i).append("节：学习本课程需要认真阅读教材并按时完成作业，掌握课程核心概念与基本分析方法，形成完整的知识体系。\n");
        }
        sb.append("\n第二章 过程考核\n");
        for (int i = 1; i <= 6; i++) {
            sb.append("第").append(i).append("节：过程考核成绩包括实验成绩与作业成绩两部分，实验成绩占比百分之六十，作业成绩占比百分之四十。\n");
        }
        sb.append("\n第三章 期末考试\n");
        for (int i = 1; i <= 6; i++) {
            sb.append("第").append(i).append("节：期末考试采用闭卷形式，重点考查课程核心概念、基本方法与综合应用能力，考试时间为一百二十分钟。\n");
        }
        return sb.toString();
    }

    private static String mdContent() {
        return String.join("\n",
                "# 第一章 总评",
                "课程总评成绩 = 过程考核成绩 × 40% + 期末考试成绩 × 60%。",
                "## 1.1 过程考核",
                "过程考核成绩由实验成绩与作业成绩构成，实验成绩占比百分之六十。",
                "## 1.2 期末考试",
                "期末考试采用闭卷形式，重点考查课程核心概念与综合应用能力。",
                "# 第二章 考试安排",
                "考试时间为一百二十分钟，请同学们合理安排复习计划并诚信应考。");
    }

    private User seedUser(String username, String role) {
        String id = Ids.newId();
        String now = Times.now();
        jdbc.update("INSERT INTO app_user (id, username, username_normalized, display_name, password_hash, "
                        + "platform_role, status, auth_version, must_change_password, created_at, updated_at) "
                        + "VALUES (?, ?, ?, ?, 'not-a-real-hash', ?, 'ACTIVE', 0, 0, ?, ?)",
                id, username, username.toLowerCase(Locale.ROOT), username, role, now, now);
        String sessionId = Ids.newId();
        jdbc.update("INSERT INTO auth_session (id, user_id, family_id, status, refresh_expires_at, created_at, updated_at) "
                        + "VALUES (?, ?, ?, 'ACTIVE', ?, ?, ?)",
                sessionId, id, Ids.newId(), Times.format(Instant.now().plusSeconds(86_400)), now, now);
        String token = jwt.issueAccessToken(id, sessionId, 0, Instant.now());
        return new User(id, username, username, role, token);
    }

    private String seedCourse(String teacherId, String name) {
        String id = Ids.newId();
        String now = Times.now();
        jdbc.update("INSERT INTO course (id, name, description, teacher_id, status, row_version, created_at, updated_at) "
                + "VALUES (?, ?, '', ?, 'ACTIVE', 0, ?, ?)", id, name, teacherId, now, now);
        jdbc.update("INSERT INTO course_member (id, course_id, user_id, member_role, status, joined_at, created_at, updated_at) "
                + "VALUES (?, ?, ?, 'TEACHER', 'ACTIVE', ?, ?, ?)", Ids.newId(), id, teacherId, now, now, now);
        return id;
    }

    private String seedKb(String courseId, String teacherId, String name) {
        String id = Ids.newId();
        String now = Times.now();
        jdbc.update("INSERT INTO knowledge_base (id, course_id, name, description, created_by, created_at, updated_at) "
                + "VALUES (?, ?, ?, '', ?, ?, ?)", id, courseId, name, teacherId, now, now);
        return id;
    }

    private void seedMember(String courseId, String userId, String role, String status) {
        String now = Times.now();
        jdbc.update("INSERT INTO course_member (id, course_id, user_id, member_role, status, joined_at, created_at, updated_at) "
                + "VALUES (?, ?, ?, ?, ?, ?, ?, ?)", Ids.newId(), courseId, userId, role, status, now, now, now);
    }

    private JsonNode awaitTask(User actor, String taskId, String expectedStatus) throws Exception {
        long deadline = System.currentTimeMillis() + 20_000;
        JsonNode last = null;
        while (System.currentTimeMillis() < deadline) {
            MvcResult res = mvc.perform(get("/api/v1/tasks/" + taskId).header(AUTH, bearer(actor)))
                    .andExpect(status().isOk()).andReturn();
            last = json(res);
            String status = last.get("status").asText();
            if (List.of("SUCCEEDED", "FAILED", "CANCELLED").contains(status)) {
                assertEquals(expectedStatus, status, "unexpected task terminal state: " + last);
                return last;
            }
            Thread.sleep(40);
        }
        throw new AssertionError("task " + taskId + " did not finish in time; last=" + last);
    }

    private void awaitPurgeSuccess(String targetType, String targetId) throws Exception {
        long deadline = System.currentTimeMillis() + 20_000;
        while (System.currentTimeMillis() < deadline) {
            List<Map<String, Object>> rows = jdbc.queryForList(
                    "SELECT * FROM purge_job WHERE target_type=? AND target_id=?", targetType, targetId);
            if (!rows.isEmpty()) {
                String state = String.valueOf(rows.get(0).get("state"));
                if ("SUCCEEDED".equals(state)) {
                    assertNotNull(rows.get(0).get("finished_at"));
                    assertTrue(((Number) rows.get(0).get("attempt_count")).intValue() >= 1);
                    return;
                }
                if ("FAILED".equals(state)) throw new AssertionError("purge job failed: " + rows.get(0));
            }
            Thread.sleep(80);
        }
        throw new AssertionError("purge job did not succeed for " + targetType + " " + targetId);
    }

    private int count(String sql, Object... args) {
        Integer n = jdbc.queryForObject(sql, Integer.class, args);
        return n == null ? 0 : n;
    }
}
