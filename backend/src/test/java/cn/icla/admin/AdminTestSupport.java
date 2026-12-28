package cn.icla.admin;

import cn.icla.audit.AuditQueryService;
import cn.icla.audit.AuditService;
import cn.icla.common.AuthContext;
import cn.icla.common.Db;
import cn.icla.common.RequestContext;
import cn.icla.config.IclaProperties;
import cn.icla.security.PasswordService;
import cn.icla.service.AccessService;
import org.flywaydb.core.Flyway;
import org.h2.jdbcx.JdbcDataSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Independent H2 in-memory harness for the admin services. It boots only the shared public
 * infrastructure (Db, PasswordService, AuditService, AccessService, transactions) plus the
 * admin services themselves, so it neither needs the full Spring context nor depends on other
 * teams' modules, seed data or a running server.
 */
final class AdminTestSupport {
    static final String ADMIN_ID = "00000000-0000-7000-8000-000000000001";
    static final String ADMIN2_ID = "00000000-0000-7000-8000-000000000002";
    static final String TEACHER_ID = "00000000-0000-7000-8000-000000000101";
    static final String TEACHER2_ID = "00000000-0000-7000-8000-000000000102";
    static final String STUDENT_ID = "00000000-0000-7000-8000-000000000201";
    static final String STUDENT2_ID = "00000000-0000-7000-8000-000000000202";
    static final String COURSE_ID = "00000000-0000-7000-8000-000000000301";
    static final String COURSE2_ID = "00000000-0000-7000-8000-000000000302";
    static final String COURSE3_ID = "00000000-0000-7000-8000-000000000303";
    static final String KB_ID = "00000000-0000-7000-8000-000000000401";
    static final String KB2_ID = "00000000-0000-7000-8000-000000000402";
    static final String MATERIAL_ID = "00000000-0000-7000-8000-000000000501";
    static final String MATERIAL2_ID = "00000000-0000-7000-8000-000000000502";
    static final String MATERIAL3_ID = "00000000-0000-7000-8000-000000000503";
    static final String VERSION_ID = "00000000-0000-7000-8000-000000000601";
    static final String VERSION2_ID = "00000000-0000-7000-8000-000000000602";
    static final String TASK_ID = "00000000-0000-7000-8000-000000000701";
    static final String TASK2_ID = "00000000-0000-7000-8000-000000000702";
    static final String TASK3_ID = "00000000-0000-7000-8000-000000000703";
    static final String TASK4_ID = "00000000-0000-7000-8000-000000000704";

    final JdbcDataSource dataSource;
    final JdbcTemplate jdbc;
    final Db db;
    final PasswordService passwords;
    final AuditService audit;
    final AuditQueryService auditQuery;
    final AccessService access;
    final AdminUserService userService;
    final AdminCourseService courseService;
    final AdminTaskService taskService;
    final AdminHealthService healthService;
    final IclaProperties props;

    AdminTestSupport() {
        dataSource = new JdbcDataSource();
        dataSource.setURL("jdbc:h2:mem:admin_" + UUID.randomUUID().toString().replace("-", "")
                + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;CASE_INSENSITIVE_IDENTIFIERS=TRUE;DB_CLOSE_DELAY=-1");
        dataSource.setUser("sa");
        dataSource.setPassword("");
        jdbc = new JdbcTemplate(dataSource);
        db = new Db(jdbc);
        migrate();
        passwords = new PasswordService();
        audit = new AuditService(db);
        auditQuery = new AuditQueryService(db);
        access = new AccessService(db);
        DataSourceTransactionManager txManager = new DataSourceTransactionManager(dataSource);
        userService = new AdminUserService(db, passwords, audit, access, txManager);
        courseService = new AdminCourseService(db, audit, access, txManager);
        taskService = new AdminTaskService(db, access);
        props = new IclaProperties();
        healthService = new AdminHealthService(db, props, access);
    }

    /** Fresh schema per test (Flyway V1 + V2), no seed rows beyond the reference embedding space. */
    void reset() {
        jdbc.execute("DROP ALL OBJECTS");
        migrate();
    }

    private void migrate() {
        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").load().migrate();
    }

    static void adminLogin() {
        adminLogin(ADMIN_ID, "admin", "平台管理员");
    }

    static void adminLogin(String adminId, String username, String displayName) {
        AuthContext.set(new AuthContext.AuthUser(adminId, username, displayName, "ADMIN",
                "sid-" + adminId, 1, false));
        RequestContext.set(new RequestContext.Data("req-admin-test-1", "PATCH", "/api/v1/admin/test",
                "127.0.0.1", null));
    }

    static void loginAs(String userId, String username, String role) {
        AuthContext.set(new AuthContext.AuthUser(userId, username, username, role, "sid-" + userId, 1, false));
    }

    static void clearContext() {
        AuthContext.clear();
        RequestContext.clear();
    }

    // ------------------------------------------------------------------ seeding helpers

    void seedUser(String id, String username, String displayName, String role, String status,
                  int authVersion, boolean mustChangePassword, String createdAt, String disabledAt,
                  String disabledBy) {
        seedUser(id, username, displayName, role, status, authVersion, mustChangePassword, createdAt,
                disabledAt, disabledBy, "$argon2id$seed-placeholder");
    }

    void seedUser(String id, String username, String displayName, String role, String status,
                  int authVersion, boolean mustChangePassword, String createdAt, String disabledAt,
                  String disabledBy, String passwordHash) {
        jdbc.update("INSERT INTO app_user (id,username,username_normalized,display_name,password_hash,"
                        + "platform_role,status,auth_version,must_change_password,created_by,disabled_at,"
                        + "disabled_by,disabled_reason,created_at,updated_at) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
                id, username, username.toLowerCase(java.util.Locale.ROOT), displayName, passwordHash,
                role, status, authVersion, mustChangePassword ? 1 : 0, null, disabledAt, disabledBy, null,
                createdAt, createdAt);
    }

    void seedCourse(String id, String name, String teacherId, String status, String createdAt) {
        seedCourse(id, name, "课程说明", teacherId, status, null, null, null, createdAt, createdAt);
    }

    void seedCourse(String id, String name, String description, String teacherId, String status,
                    String disabledAt, String disabledBy, String disabledReason, String createdAt,
                    String updatedAt) {
        jdbc.update("INSERT INTO course (id,name,description,teacher_id,status,disabled_at,disabled_by,"
                        + "disabled_reason,row_version,created_at,updated_at) VALUES (?,?,?,?,?,?,?,?,?,?,?)",
                id, name, description, teacherId, status, disabledAt, disabledBy, disabledReason, 1,
                createdAt, updatedAt);
    }

    void seedMember(String id, String courseId, String userId, String role, String status,
                    String joinedAt, String removedAt) {
        jdbc.update("INSERT INTO course_member (id,course_id,user_id,member_role,status,joined_at,"
                        + "removed_at,removed_by,created_at,updated_at) VALUES (?,?,?,?,?,?,?,?,?,?)",
                id, courseId, userId, role, status, joinedAt, removedAt, null, joinedAt,
                removedAt == null ? joinedAt : removedAt);
    }

    void seedKb(String id, String courseId, String name, String deletedAt, String createdAt) {
        jdbc.update("INSERT INTO knowledge_base (id,course_id,name,description,created_by,deleted_at,"
                        + "created_at,updated_at) VALUES (?,?,?,?,?,?,?,?)",
                id, courseId, name, "知识库说明", "seed-teacher", deletedAt, createdAt, createdAt);
    }

    void seedMaterial(String id, String courseId, String kbId, String title, String status,
                      String deletedAt, String createdAt) {
        jdbc.update("INSERT INTO material (id,course_id,kb_id,title,status,effective_version_id,row_version,"
                        + "deleted_at,deleted_by,withdrawn_at,withdrawn_by,restored_at,created_at,updated_at) "
                        + "VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
                id, courseId, kbId, title, status, null, 1, deletedAt, null, null, null, null,
                createdAt, createdAt);
    }

    void seedVersion(String id, String materialId, int versionNo, String status, String createdAt) {
        jdbc.update("INSERT INTO material_version (id,material_id,version_no,original_filename,file_type,"
                        + "mime_type,size_bytes,sha256,extracted_char_count,status,index_build_id,"
                        + "embedding_space_id,chunk_count,warning_count,warnings_json,warning_digest,"
                        + "preview_revision,failure_code,failure_stage,retryable,retry_count,storage_key,"
                        + "created_by,processing_started_at,processed_at,published_by,published_at,"
                        + "superseded_at,cancelled_at,deleted_at,row_version,created_at,updated_at) "
                        + "VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
                id, materialId, versionNo, "seed.pdf", "PDF", "application/pdf", 1024L, "0".repeat(64),
                100, status, null, null, 10, 0, null, "0".repeat(64), 1, null, null, 0, 0, null,
                "seed-teacher", null, null, null, null, null, null, null, 1, createdAt, createdAt);
    }

    void seedTask(String id, String versionId, int attemptNo, String status, String stage, int progress,
                  String errorCode, String errorDetail, boolean retryable, String requestId,
                  String createdAt, String startedAt, String finishedAt) {
        jdbc.update("INSERT INTO ingest_task (id,version_id,attempt_no,build_id,status,stage,progress,"
                        + "error_code,error_detail,retryable,request_id,lease_owner,lease_token,"
                        + "lease_expires_at,heartbeat_at,run_epoch,queued_at,started_at,finished_at,"
                        + "created_by,created_at,updated_at) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
                id, versionId, attemptNo, UUID.randomUUID().toString(), status, stage, progress,
                errorCode, errorDetail, retryable ? 1 : 0, requestId, null, null, null, null, 1,
                createdAt, startedAt, finishedAt, "seed-teacher", createdAt,
                finishedAt != null ? finishedAt : (startedAt != null ? startedAt : createdAt));
    }

    void seedSession(String id, String userId, String status, String createdAt, String revokedAt,
                     String revokeReason) {
        jdbc.update("INSERT INTO auth_session (id,user_id,family_id,status,refresh_expires_at,"
                        + "last_refreshed_at,revoked_at,revoke_reason,created_at,updated_at) "
                        + "VALUES (?,?,?,?,?,?,?,?,?,?)",
                id, userId, id, status, "2099-01-01T00:00:00.000Z", null, revokedAt, revokeReason,
                createdAt, revokedAt == null ? createdAt : revokedAt);
    }

    void seedRefreshToken(String id, String sessionId, String createdAt, String revokedAt) {
        String hash = id.replace("-", "") + "0".repeat(32);
        jdbc.update("INSERT INTO auth_refresh_token (id,session_id,token_hash,expires_at,used_at,"
                        + "replaced_by_id,revoked_at,created_at) VALUES (?,?,?,?,?,?,?,?)",
                id, sessionId, hash, "2099-01-01T00:00:00.000Z", null, null, revokedAt, createdAt);
    }

    void seedQaAttempt(String id, String status, String stage, String createdAt) {
        jdbc.update("INSERT INTO qa_attempt (id,turn_id,attempt_no,snapshot_id,request_id,retry_of_attempt_id,"
                        + "status,stage,accepted_at,updated_at,run_epoch,row_version,created_at) "
                        + "VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?)",
                id, UUID.randomUUID().toString(), 1, UUID.randomUUID().toString(), "req-" + id, null,
                status, stage, createdAt, createdAt, 1, 1, createdAt);
    }

    void seedPurgeJob(String id, String targetType, String state, String createdAt) {
        jdbc.update("INSERT INTO purge_job (id,target_type,target_id,state,attempt_count,created_at) "
                        + "VALUES (?,?,?,?,?,?)",
                id, targetType, UUID.randomUUID().toString(), state, 0, createdAt);
    }

    void seedInvite(String id, String courseId, String createdAt) {
        String hash = id.replace("-", "") + "1".repeat(32);
        jdbc.update("INSERT INTO course_invite (id,course_id,code_hash,code_hint,status,created_by,created_at) "
                        + "VALUES (?,?,?,?,?,?,?)",
                id, courseId, hash, "ABCD", "ACTIVE", "seed-teacher", createdAt);
    }

    // ------------------------------------------------------------------ assertion helpers

    List<Map<String, Object>> auditRows(String action) {
        return db.list("SELECT * FROM audit_event WHERE action = ? ORDER BY occurred_at, id", action);
    }

    long auditCount(String action) {
        return db.count("SELECT COUNT(*) FROM audit_event WHERE action = ?", action);
    }

    Map<String, Object> metadata(Map<String, Object> auditRow) {
        String json = Db.str(auditRow, "metadata_json");
        if (json == null || json.isBlank()) return new LinkedHashMap<>();
        return cn.icla.common.Json.readMap(json);
    }

    Map<String, Object> userRow(String userId) {
        return db.one("SELECT * FROM app_user WHERE id = ?", userId);
    }

    List<Map<String, Object>> sessions(String userId) {
        return new ArrayList<>(db.list("SELECT * FROM auth_session WHERE user_id = ? ORDER BY id", userId));
    }

    List<Map<String, Object>> tokens(String userId) {
        return new ArrayList<>(db.list(
                "SELECT t.* FROM auth_refresh_token t JOIN auth_session s ON s.id = t.session_id "
                        + "WHERE s.user_id = ? ORDER BY t.id", userId));
    }
}
