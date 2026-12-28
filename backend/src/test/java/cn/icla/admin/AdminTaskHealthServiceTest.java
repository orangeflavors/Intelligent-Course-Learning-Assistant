package cn.icla.admin;

import cn.icla.admin.AdminDtos.AdminIngestTask;
import cn.icla.admin.AdminDtos.ComponentHealth;
import cn.icla.admin.AdminDtos.HealthResponse;
import cn.icla.admin.AdminDtos.QueueSummary;
import cn.icla.common.ApiException;
import cn.icla.common.Db;
import cn.icla.common.Json;
import cn.icla.common.PageResult;
import cn.icla.common.Times;
import cn.icla.config.IclaProperties;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** H2-backed service tests for B10 (platform task metadata) and B11 (health summary). */
class AdminTaskHealthServiceTest {
    private static final List<String> COMPONENT_NAMES = List.of(
            "database", "redis", "vectorIndex", "embedding", "chat", "verifier", "parser", "taskWorker");

    private AdminTestSupport h;

    @BeforeEach
    void setUp() {
        h = new AdminTestSupport();
        AdminTestSupport.adminLogin();
    }

    @AfterEach
    void tearDown() {
        AdminTestSupport.clearContext();
    }

    private void seedAdmin() {
        h.seedUser(AdminTestSupport.ADMIN_ID, "admin", "平台管理员", "ADMIN", "ACTIVE", 1, false,
                "2026-01-01T00:00:00.000Z", null, null);
    }

    private static List<String> ids(List<AdminIngestTask> items) {
        List<String> out = new ArrayList<>();
        for (AdminIngestTask t : items) out.add(t.id());
        return out;
    }

    private static ApiException apiError(int status, String code, Executable call) {
        ApiException ex = assertThrows(ApiException.class, call);
        assertEquals(status, ex.status().value(), "HTTP status for " + code);
        assertEquals(code, ex.code());
        return ex;
    }

    private static ComponentHealth component(HealthResponse health, String name) {
        return health.components().stream().filter(c -> name.equals(c.name())).findFirst().orElseThrow();
    }

    // ================================================================== B10

    private void seedTaskFixture() {
        seedAdmin();
        h.seedCourse(AdminTestSupport.COURSE_ID, "数据库系统原理", AdminTestSupport.TEACHER_ID, "ACTIVE",
                "2026-01-01T00:00:00.000Z");
        h.seedCourse(AdminTestSupport.COURSE2_ID, "操作系统", AdminTestSupport.TEACHER_ID, "ACTIVE",
                "2026-01-01T00:00:00.000Z");
        h.seedKb(AdminTestSupport.KB_ID, AdminTestSupport.COURSE_ID, "考核资料", null, "2026-01-01T00:00:00.000Z");
        h.seedKb(AdminTestSupport.KB2_ID, AdminTestSupport.COURSE2_ID, "操作系统资料", null, "2026-01-01T00:00:00.000Z");
        h.seedMaterial(AdminTestSupport.MATERIAL_ID, AdminTestSupport.COURSE_ID, AdminTestSupport.KB_ID,
                "机密内部资料标题", "PUBLISHED", null, "2026-01-01T00:00:00.000Z");
        h.seedMaterial(AdminTestSupport.MATERIAL2_ID, AdminTestSupport.COURSE2_ID, AdminTestSupport.KB2_ID,
                "另一门课的资料标题", "PUBLISHED", null, "2026-01-01T00:00:00.000Z");
        h.seedVersion(AdminTestSupport.VERSION_ID, AdminTestSupport.MATERIAL_ID, 1, "PUBLISHED",
                "2026-01-01T00:00:00.000Z");
        h.seedVersion(AdminTestSupport.VERSION2_ID, AdminTestSupport.MATERIAL2_ID, 1, "PUBLISHED",
                "2026-01-01T00:00:00.000Z");
    }

    @Test
    void b10_listsTaskMetadataWithoutMaterialFieldsWithFiltersSortAndPaging() {
        seedTaskFixture();

        // t1: queued, never started. t2: running. t3: failed with duration 1500 ms.
        h.seedTask(AdminTestSupport.TASK_ID, AdminTestSupport.VERSION_ID, 1, "QUEUED", "QUEUED", 0,
                null, null, false, "req-1", "2026-01-01T00:00:00.000Z", null, null);
        h.seedTask(AdminTestSupport.TASK2_ID, AdminTestSupport.VERSION_ID, 2, "RUNNING", "EMBEDDING", 40,
                null, null, true, "req-2", "2026-01-03T00:00:00.000Z", "2026-01-03T00:00:01.000Z", null);
        h.seedTask(AdminTestSupport.TASK3_ID, AdminTestSupport.VERSION_ID, 3, "FAILED", "PARSING", 100,
                "NO_EXTRACTABLE_TEXT", "未提取到可解析文本", false, "req-3", "2026-01-02T00:00:00.000Z",
                "2026-01-02T00:00:01.000Z", "2026-01-02T00:00:02.500Z");
        // t4 belongs to course 2 (derived through ingest_task -> material_version -> material).
        h.seedTask(AdminTestSupport.TASK4_ID, AdminTestSupport.VERSION2_ID, 1, "SUCCEEDED", "DONE", 100,
                null, null, false, "req-4", "2026-02-01T00:00:00.000Z", "2026-02-01T00:00:01.000Z",
                "2026-02-01T00:00:03.000Z");

        PageResult<AdminIngestTask> all = h.taskService.list(Map.of());
        assertEquals(4, all.total());
        assertEquals(1, all.page());
        assertEquals(20, all.pageSize());
        assertEquals(1, all.totalPages());
        assertEquals(List.of(AdminTestSupport.TASK4_ID, AdminTestSupport.TASK2_ID,
                AdminTestSupport.TASK3_ID, AdminTestSupport.TASK_ID), ids(all.items()), "createdAt DESC, id DESC");

        AdminIngestTask t4 = all.items().get(0);
        assertEquals(AdminTestSupport.COURSE2_ID, t4.courseId());
        assertEquals(AdminTestSupport.VERSION2_ID, t4.versionId());
        assertEquals(1, t4.attemptNo());
        assertEquals("SUCCEEDED", t4.status());
        assertEquals("DONE", t4.stage());
        assertEquals(100, t4.progress());
        assertNull(t4.errorCode());
        assertNull(t4.errorMessage());
        assertFalse(t4.retryable());
        assertEquals("req-4", t4.requestId());
        assertEquals("2026-02-01T00:00:00.000Z", t4.createdAt());
        assertEquals("2026-02-01T00:00:01.000Z", t4.startedAt());
        assertEquals("2026-02-01T00:00:03.000Z", t4.finishedAt());
        assertEquals(2000L, t4.durationMs().longValue());

        AdminIngestTask t2 = all.items().get(1);
        assertEquals(AdminTestSupport.COURSE_ID, t2.courseId());
        assertEquals(2, t2.attemptNo());
        assertEquals("RUNNING", t2.status());
        assertEquals("EMBEDDING", t2.stage());
        assertEquals(40, t2.progress());
        assertTrue(t2.retryable());
        assertEquals("2026-01-03T00:00:01.000Z", t2.startedAt());
        assertNull(t2.finishedAt());
        assertNull(t2.durationMs());

        AdminIngestTask t3 = all.items().get(2);
        assertEquals("FAILED", t3.status());
        assertEquals("PARSING", t3.stage());
        assertEquals("NO_EXTRACTABLE_TEXT", t3.errorCode());
        assertEquals("未提取到可解析文本", t3.errorMessage());
        assertFalse(t3.retryable());
        assertEquals(1500L, t3.durationMs().longValue());

        AdminIngestTask t1 = all.items().get(3);
        assertEquals("QUEUED", t1.status());
        assertEquals("QUEUED", t1.stage());
        assertEquals(0, t1.progress());
        assertNull(t1.startedAt());
        assertNull(t1.finishedAt());
        assertNull(t1.durationMs());
        assertEquals("req-1", t1.requestId());

        // Filters
        assertEquals(List.of(AdminTestSupport.TASK3_ID),
                ids(h.taskService.list(Map.of("status", "FAILED")).items()));
        assertEquals(List.of(AdminTestSupport.TASK2_ID),
                ids(h.taskService.list(Map.of("stage", "EMBEDDING")).items()));
        assertEquals(List.of(AdminTestSupport.TASK4_ID),
                ids(h.taskService.list(Map.of("courseId", AdminTestSupport.COURSE2_ID)).items()));
        assertEquals(List.of(AdminTestSupport.TASK2_ID, AdminTestSupport.TASK3_ID, AdminTestSupport.TASK_ID),
                ids(h.taskService.list(Map.of("courseId", AdminTestSupport.COURSE_ID)).items()));
        assertEquals(List.of(AdminTestSupport.TASK_ID),
                ids(h.taskService.list(Map.of("courseId", AdminTestSupport.COURSE_ID, "status", "QUEUED")).items()));
        assertEquals(0, h.taskService.list(Map.of("courseId", "00000000-0000-7000-8000-000000000999")).total());
        // An unknown but valid UUID filter is an empty result, not 404.
        assertEquals(0, h.taskService.list(Map.of("courseId", "00000000-0000-7000-8000-0000000009ff")).total());

        // createdFrom / createdTo: ISO with offset, normalised to UTC, inclusive bounds.
        assertEquals(List.of(AdminTestSupport.TASK4_ID, AdminTestSupport.TASK2_ID, AdminTestSupport.TASK3_ID),
                ids(h.taskService.list(Map.of("createdFrom", "2026-01-02T08:00:00+08:00")).items()));
        assertEquals(List.of(AdminTestSupport.TASK3_ID, AdminTestSupport.TASK_ID),
                ids(h.taskService.list(Map.of("createdTo", "2026-01-02T08:00:00+08:00")).items()));
        assertEquals(List.of(AdminTestSupport.TASK2_ID, AdminTestSupport.TASK3_ID),
                ids(h.taskService.list(Map.of("createdFrom", "2026-01-02T00:00:00Z",
                        "createdTo", "2026-01-03T00:00:00Z")).items()));
        assertEquals(0, h.taskService.list(Map.of("createdFrom", "2027-01-01T00:00:00Z")).total());

        // Paging
        PageResult<AdminIngestTask> p1 = h.taskService.list(Map.of("pageSize", "2"));
        assertEquals(List.of(AdminTestSupport.TASK4_ID, AdminTestSupport.TASK2_ID), ids(p1.items()));
        assertEquals(4, p1.total());
        assertEquals(2, p1.totalPages());
        PageResult<AdminIngestTask> p2 = h.taskService.list(Map.of("page", "2", "pageSize", "2"));
        assertEquals(List.of(AdminTestSupport.TASK3_ID, AdminTestSupport.TASK_ID), ids(p2.items()));
        PageResult<AdminIngestTask> beyond = h.taskService.list(Map.of("page", "3", "pageSize", "2"));
        assertTrue(beyond.items().isEmpty());
        assertEquals(4, beyond.total());
        assertEquals(2, beyond.totalPages());

        // Metadata-only: no material id/title/versionNo (or content), and no worker internals.
        String json = Json.write(all);
        assertFalse(json.contains("机密内部资料标题"));
        assertFalse(json.contains("另一门课的资料标题"));
        assertFalse(json.contains("materialId"));
        assertFalse(json.contains("materialTitle"));
        assertFalse(json.contains("versionNo"));
        assertFalse(json.contains("originalFilename"));
        assertFalse(json.contains("buildId"));
        assertFalse(json.contains("leaseOwner"));
        assertFalse(json.contains("leaseToken"));
        assertFalse(json.contains("error_detail"));
        assertFalse(json.contains("chunk"));
        assertFalse(json.contains("password"));
        assertFalse(json.contains("token"));
        assertTrue(json.contains("\"courseId\""));
        assertTrue(json.contains("\"versionId\""));
        assertTrue(json.contains("\"attemptNo\""));

        // Invalid filters / paging -> 422 VALIDATION_FAILED
        apiError(422, "VALIDATION_FAILED", () -> h.taskService.list(Map.of("status", "PENDING")));
        apiError(422, "VALIDATION_FAILED", () -> h.taskService.list(Map.of("stage", "VERIFYING")));
        apiError(422, "VALIDATION_FAILED", () -> h.taskService.list(Map.of("courseId", "not-a-uuid")));
        apiError(422, "VALIDATION_FAILED", () -> h.taskService.list(Map.of("createdFrom", "2026-01-01")));
        apiError(422, "VALIDATION_FAILED", () -> h.taskService.list(Map.of("createdTo", "not-a-time")));
        apiError(422, "VALIDATION_FAILED", () -> h.taskService.list(Map.of("createdFrom", "2026-01-03T00:00:00Z",
                "createdTo", "2026-01-01T00:00:00Z")));
        apiError(422, "VALIDATION_FAILED", () -> h.taskService.list(Map.of("pageSize", "101")));
        apiError(422, "VALIDATION_FAILED", () -> h.taskService.list(Map.of("page", "0")));
        apiError(422, "VALIDATION_FAILED", () -> h.taskService.list(Map.of("pageSize", "abc")));

        AdminTestSupport.loginAs(AdminTestSupport.TEACHER_ID, "teacher_li", "TEACHER");
        apiError(403, "FORBIDDEN", () -> h.taskService.list(Map.of()));
    }

    // ================================================================== B11

    private void seedQueueFixture() {
        seedAdmin();
        // 5 task rows: QUEUED x2, RUNNING x1, SUCCEEDED x1, FAILED x1.
        String versionId = AdminTestSupport.VERSION_ID; // no FK from ingest_task in this schema
        h.seedTask(AdminTestSupport.TASK_ID, versionId, 1, "QUEUED", "QUEUED", 0, null, null, false,
                "req-q1", "2026-01-01T00:00:00.000Z", null, null);
        h.seedTask(AdminTestSupport.TASK2_ID, versionId, 2, "QUEUED", "QUEUED", 0, null, null, false,
                "req-q2", "2026-01-01T00:01:00.000Z", null, null);
        h.seedTask(AdminTestSupport.TASK3_ID, versionId, 3, "RUNNING", "EMBEDDING", 30, null, null, true,
                "req-q3", "2026-01-01T00:02:00.000Z", "2026-01-01T00:02:01.000Z", null);
        h.seedTask(AdminTestSupport.TASK4_ID, versionId, 4, "SUCCEEDED", "DONE", 100, null, null, false,
                "req-q4", "2026-01-01T00:03:00.000Z", "2026-01-01T00:03:01.000Z", "2026-01-01T00:03:02.000Z");
        h.seedTask("00000000-0000-7000-8000-000000000705", versionId, 5, "FAILED", "PARSING", 100,
                "NO_EXTRACTABLE_TEXT", "未提取到可解析文本", false, "req-q5", "2026-01-01T00:04:00.000Z",
                "2026-01-01T00:04:01.000Z", "2026-01-01T00:04:02.000Z");
        h.jdbc.update("UPDATE ingest_task SET lease_expires_at = ? WHERE id = ?",
                "2099-01-01T00:00:00.000Z", AdminTestSupport.TASK3_ID);

        // qa_attempt: 3 active (ACCEPTED/RETRIEVING/GENERATING) + 3 terminal.
        h.seedQaAttempt("00000000-0000-7000-8000-000000000901", "ACCEPTED", "QUEUED",
                "2026-01-01T00:00:00.000Z");
        h.seedQaAttempt("00000000-0000-7000-8000-000000000902", "RETRIEVING", "RETRIEVING",
                "2026-01-01T00:00:00.000Z");
        h.seedQaAttempt("00000000-0000-7000-8000-000000000903", "GENERATING", "GENERATING",
                "2026-01-01T00:00:00.000Z");
        h.seedQaAttempt("00000000-0000-7000-8000-000000000904", "COMPLETED", "DONE",
                "2026-01-01T00:00:00.000Z");
        h.seedQaAttempt("00000000-0000-7000-8000-000000000905", "STOPPED", "GENERATING",
                "2026-01-01T00:00:00.000Z");
        h.seedQaAttempt("00000000-0000-7000-8000-000000000906", "FAILED", "GENERATING",
                "2026-01-01T00:00:00.000Z");

        // purge_job: PENDING, RUNNING, SUCCEEDED, FAILED -> cleanupPending = 3 (not yet SUCCEEDED).
        h.seedPurgeJob("00000000-0000-7000-8000-000000000a01", "MATERIAL", "PENDING",
                "2026-01-01T00:00:00.000Z");
        h.seedPurgeJob("00000000-0000-7000-8000-000000000a02", "SESSION", "RUNNING",
                "2026-01-01T00:00:00.000Z");
        h.seedPurgeJob("00000000-0000-7000-8000-000000000a03", "MATERIAL", "SUCCEEDED",
                "2026-01-01T00:00:00.000Z");
        h.seedPurgeJob("00000000-0000-7000-8000-000000000a04", "SESSION", "FAILED",
                "2026-01-01T00:00:00.000Z");
    }

    @Test
    void b11_healthReportsAllComponentsQueueCountsAndSafeLimits() {
        seedQueueFixture();
        HealthResponse health = h.healthService.health();

        assertEquals("UP", health.status());
        assertNotNull(Times.parse(health.checkedAt()), "checkedAt must be UTC ISO");

        assertEquals(COMPONENT_NAMES.size(), health.components().size());
        List<String> names = new ArrayList<>();
        for (ComponentHealth c : health.components()) names.add(c.name());
        assertEquals(COMPONENT_NAMES, names, "exactly the eight documented component names, in order");
        for (ComponentHealth c : health.components()) {
            assertEquals("UP", c.status(), "all built-in/local components start UP: " + c.name());
        }
        ComponentHealth database = component(health, "database");
        assertNotNull(database.latencyMs(), "database latency must be measured");
        assertTrue(database.latencyMs() >= 0L);
        assertNull(database.message());
        assertTrue(component(health, "redis").message().contains("进程内回退"));
        assertNotNull(component(health, "embedding").message());
        assertTrue(component(health, "embedding").message().contains("内置"));
        assertNotNull(component(health, "chat").message());
        assertTrue(component(health, "verifier").message().contains("内置"));
        assertTrue(component(health, "parser").message().contains("内置"));
        assertNotNull(component(health, "vectorIndex").message());

        QueueSummary queue = health.queue();
        assertEquals(2L, queue.ingestQueued());
        assertEquals(1L, queue.ingestRunning());
        assertEquals(3L, queue.qaActive());
        assertEquals(3L, queue.cleanupPending());

        Map<String, Object> limits = health.limits();
        assertFalse(limits.isEmpty());
        assertEquals(100, ((Number) limits.get("pageMaxSize")).intValue());
        // Keys consumed by the admin system page's threshold labels (2.9 values).
        assertEquals(120, ((Number) limits.get("writePerMinute")).intValue());
        assertEquals(60, ((Number) limits.get("searchPerMinute")).intValue());
        assertEquals(10, ((Number) limits.get("qaPerMinute")).intValue());
        assertEquals(20, ((Number) limits.get("uploadPerHour")).intValue());
        assertEquals(10, ((Number) limits.get("inviteGeneratePerHour")).intValue());
        assertEquals(10, ((Number) limits.get("inviteRedeemPerHour")).intValue());
        assertEquals(h.props.security.loginAccountLimit, ((Number) limits.get("loginFailuresPer15Minutes")).intValue());
        assertEquals(h.props.security.loginIpLimit, ((Number) limits.get("loginFailuresPerIpPer15Minutes")).intValue());
        assertEquals(h.props.security.registerLimitPerHour, ((Number) limits.get("registerPerHour")).intValue());
        assertEquals(180, ((Number) limits.get("auditMaxRangeDays")).intValue());
        assertEquals(7, ((Number) limits.get("auditDefaultRangeDays")).intValue());
        assertEquals(24, ((Number) limits.get("idempotencyRetentionHours")).intValue());
        assertEquals(h.props.upload.maxBytes, ((Number) limits.get("uploadMaxBytes")).longValue());
        assertEquals(h.props.jwt.accessTtlSeconds, ((Number) limits.get("accessTokenTtlSeconds")).longValue());
        for (Object v : limits.values()) {
            assertTrue(v instanceof Number, "limits values are safe numeric thresholds only");
        }

        // No internal address, credential, model endpoint or exception text in the payload.
        String json = Json.write(health);
        for (String forbidden : List.of("jdbc:", "h2:", "http://", "https://", "apiKey", "secret",
                "password", "stack", "Exception", "SELECT", "example.invalid")) {
            assertFalse(json.toLowerCase().contains(forbidden.toLowerCase()), "must not leak " + forbidden);
        }
    }

    @Test
    void b11_staleLeaseDegradesTaskWorkerButStillReturns200Summary() {
        seedQueueFixture();
        assertEquals("UP", h.healthService.health().status());

        h.jdbc.update("UPDATE ingest_task SET lease_expires_at = ? WHERE id = ?",
                "2000-01-01T00:00:00.000Z", AdminTestSupport.TASK3_ID);
        HealthResponse degraded = h.healthService.health();
        assertEquals("DEGRADED", degraded.status());
        assertEquals("UP", component(degraded, "database").status());
        ComponentHealth worker = component(degraded, "taskWorker");
        assertEquals("DEGRADED", worker.status());
        assertTrue(worker.message().contains("租约过期"));
        assertEquals(1L, degraded.queue().ingestRunning(), "queue counts remain available");

        h.jdbc.update("UPDATE ingest_task SET lease_expires_at = ? WHERE id = ?",
                "2099-01-01T00:00:00.000Z", AdminTestSupport.TASK3_ID);
        assertEquals("UP", h.healthService.health().status());
    }

    @Test
    void b11_configurationDrivenComponentsDegradeGracefullyWithoutEndpointsLeaking() {
        seedAdmin();

        IclaProperties noVector = new IclaProperties();
        noVector.retrieval.vectorEnabled = false;
        noVector.retrieval.keywordEnabled = true;
        HealthResponse keywordOnly = new AdminHealthService(h.db, noVector, h.access).health();
        assertEquals("DEGRADED", keywordOnly.status());
        assertEquals("DEGRADED", component(keywordOnly, "vectorIndex").status());
        assertTrue(component(keywordOnly, "vectorIndex").message().contains("关键词"));

        IclaProperties noRetrieval = new IclaProperties();
        noRetrieval.retrieval.vectorEnabled = false;
        noRetrieval.retrieval.keywordEnabled = false;
        HealthResponse disabledRetrieval = new AdminHealthService(h.db, noRetrieval, h.access).health();
        assertEquals("DEGRADED", disabledRetrieval.status(), "non-database DOWN is a degraded summary, not a 500");
        assertEquals("DOWN", component(disabledRetrieval, "vectorIndex").status());
        assertEquals("UP", component(disabledRetrieval, "database").status());

        IclaProperties badChat = new IclaProperties();
        badChat.ai.mode = "openai";
        badChat.ai.chatEnabled = true;
        badChat.ai.chatBaseUrl = "";
        HealthResponse chatMissing = new AdminHealthService(h.db, badChat, h.access).health();
        assertEquals("DEGRADED", chatMissing.status());
        assertEquals("DEGRADED", component(chatMissing, "chat").status());

        IclaProperties externalChat = new IclaProperties();
        externalChat.ai.mode = "openai";
        externalChat.ai.chatEnabled = true;
        externalChat.ai.chatBaseUrl = "https://example.invalid/v1";
        externalChat.ai.chatApiKey = "sk-should-never-leak";
        HealthResponse chatConfigured = new AdminHealthService(h.db, externalChat, h.access).health();
        assertEquals("UP", chatConfigured.status());
        assertEquals("UP", component(chatConfigured, "chat").status());
        String json = Json.write(chatConfigured);
        assertFalse(json.contains("example.invalid"), "endpoints must not leak");
        assertFalse(json.contains("sk-should-never-leak"), "keys must not leak");
        assertFalse(json.toLowerCase().contains("apikey"));
    }

    @Test
    void b11_databaseFailureReturnsDownSummaryInsteadOfThrowing500() {
        seedAdmin();
        JdbcDataSource missing = new JdbcDataSource();
        missing.setURL("jdbc:h2:mem:missing_" + UUID.randomUUID().toString().replace("-", "") + ";IFEXISTS=TRUE");
        missing.setUser("sa");
        missing.setPassword("");
        Db badDb = new Db(new JdbcTemplate(missing));
        AdminHealthService badHealth = new AdminHealthService(badDb, new IclaProperties(), h.access);

        HealthResponse health = badHealth.health(); // must not throw
        assertEquals("DOWN", health.status());
        assertEquals(COMPONENT_NAMES.size(), health.components().size());
        assertEquals(COMPONENT_NAMES, health.components().stream().map(ComponentHealth::name).toList());
        ComponentHealth database = component(health, "database");
        assertEquals("DOWN", database.status());
        assertNotNull(database.latencyMs());
        assertNotNull(database.message());
        assertEquals("DEGRADED", component(health, "taskWorker").status());
        assertEquals(0L, health.queue().ingestQueued());
        assertEquals(0L, health.queue().ingestRunning());
        assertEquals(0L, health.queue().qaActive());
        assertEquals(0L, health.queue().cleanupPending());
        assertFalse(health.limits().isEmpty(), "safe local limits remain available without the DB");

        String json = Json.write(health);
        assertFalse(json.toLowerCase().contains("jdbc:"));
        assertFalse(json.toLowerCase().contains("missing_"));
        assertFalse(json.contains("Exception"));
        assertFalse(json.contains("SELECT"));

        // Also verify the DB is really unreachable (the probe failure is genuine, not a mock).
        assertThrows(RuntimeException.class, () -> badDb.scalar("SELECT 1", Integer.class));
    }
}
