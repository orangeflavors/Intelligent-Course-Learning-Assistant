package cn.icla.admin;

import cn.icla.common.Db;
import cn.icla.common.Json;
import cn.icla.idempotency.IdempotencyInterceptor;
import cn.icla.idempotency.ReplayAccessGuard;
import cn.icla.security.RateLimiter;
import cn.icla.web.CachedBodyFilter;
import cn.icla.web.GlobalExceptionHandler;
import cn.icla.web.ResponseCaptureFilter;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * HTTP-layer tests for the admin write pipeline without booting the full application context:
 * a standalone MockMvc with the real controller, real services/H2 database, the real
 * GlobalExceptionHandler, the real cached-body/response-capture filters and the real
 * IdempotencyInterceptor. This proves 201 -> 200 replay, one-time-secret sanitisation,
 * no duplicate business/audit effects on replay, and that failed attempts release the key.
 *
 * <p>AuthFilter (JWT/admin boundary) is the Lead's shared component and is covered by the
 * end-to-end suite; here the admin identity is established directly in AuthContext.</p>
 */
class AdminIdempotencyHttpTest {
    private static final String T = "2026-01-01T00:00:00.000Z";

    private AdminTestSupport h;
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        h = new AdminTestSupport();
        AdminTestSupport.adminLogin();
        IdempotencyInterceptor interceptor = new IdempotencyInterceptor(h.db, new ReplayAccessGuard(h.db));
        AdminController controller = new AdminController(h.userService, h.courseService, h.taskService,
                h.healthService, h.auditQuery, h.access, new RateLimiter());
        mvc = MockMvcBuilders.standaloneSetup(controller)
                .setControllerAdvice(new GlobalExceptionHandler())
                .addFilters(new ResponseCaptureFilter(), new CachedBodyFilter())
                .addInterceptors(interceptor)
                .build();
        h.seedUser(AdminTestSupport.ADMIN_ID, "admin", "平台管理员", "ADMIN", "ACTIVE", 1, false, T, null, null);
    }

    @AfterEach
    void tearDown() {
        AdminTestSupport.clearContext();
    }

    private static JsonNode json(MvcResult result) throws Exception {
        return Json.mapper().readTree(result.getResponse().getContentAsString(StandardCharsets.UTF_8));
    }

    private static String body(Object... kv) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i + 1 < kv.length; i += 2) m.put(String.valueOf(kv[i]), kv[i + 1]);
        return Json.write(m);
    }

    private Map<String, Object> idemRow(String key) {
        return h.db.one("SELECT * FROM idempotency_record WHERE idempotency_key = ?", key);
    }

    // ------------------------------------------------------------------ B2

    @Test
    void b2_firstResponseReturnsSecretThenReplayIsSanitisedToUserOnly() throws Exception {
        String payload = body("username", "idem_teacher", "displayName", "幂等老师", "role", "TEACHER");

        MvcResult first = mvc.perform(post("/api/v1/admin/users")
                        .header("Idempotency-Key", "key-b2-0001")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andExpect(status().isCreated())
                .andReturn();
        JsonNode firstJson = json(first);
        String temp = firstJson.get("temporaryPassword").asText();
        String userId = firstJson.get("user").get("id").asText();
        assertEquals(16, temp.length());
        assertEquals("TEACHER", firstJson.get("user").get("platformRole").asText());
        assertTrue(firstJson.get("user").get("mustChangePassword").asBoolean());
        assertEquals(0, firstJson.get("user").get("courseCount").asInt());
        assertEquals("/api/v1/admin/users/" + userId, first.getResponse().getHeader("Location"));
        assertTrue(first.getResponse().getContentType().startsWith("application/json"));
        assertTrue(h.passwords.matches(temp, Db.str(h.userRow(userId), "password_hash")),
                "first response secret must be the real Argon2id credential");
        assertEquals(1, h.auditCount("USER_CREATED"));

        // Stored snapshot is already sanitised: no plaintext, no temporaryPassword field.
        Map<String, Object> record = idemRow("key-b2-0001");
        assertEquals("COMPLETED", Db.str(record, "state"));
        assertEquals(201, Db.integer(record, "response_status", 0));
        String snapshot = Db.str(record, "response_body_json");
        assertNotNull(snapshot);
        assertFalse(snapshot.contains(temp), "temporary password must not be stored in the idempotency record");
        assertFalse(snapshot.contains("temporaryPassword"));
        assertTrue(snapshot.contains(userId));

        // Same key + same payload: 200, same user, no temporaryPassword, no second execution/audit.
        MvcResult replay = mvc.perform(post("/api/v1/admin/users")
                        .header("Idempotency-Key", "key-b2-0001")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andExpect(status().isOk())
                .andReturn();
        assertEquals("true", replay.getResponse().getHeader("Idempotency-Replayed"));
        assertEquals("no-store", replay.getResponse().getHeader("Cache-Control"));
        JsonNode replayJson = json(replay);
        assertEquals(userId, replayJson.get("user").get("id").asText());
        assertEquals("idem_teacher", replayJson.get("user").get("username").asText());
        assertFalse(replayJson.has("temporaryPassword"), "replay must be {user} only");
        assertFalse(replay.getResponse().getContentAsString().contains(temp));
        assertEquals(1, h.auditCount("USER_CREATED"));
        assertEquals(1, h.db.count("SELECT COUNT(*) FROM app_user WHERE username_normalized = 'idem_teacher'"));

        // Same key + different payload: 409 IDEMPOTENCY_KEY_REUSED, still no second execution.
        MvcResult reused = mvc.perform(post("/api/v1/admin/users")
                        .header("Idempotency-Key", "key-b2-0001")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body("username", "other_teacher", "displayName", "另一位", "role", "TEACHER")))
                .andExpect(status().isConflict())
                .andReturn();
        assertEquals("IDEMPOTENCY_KEY_REUSED", json(reused).get("code").asText());
        assertEquals(1, h.auditCount("USER_CREATED"));
        assertEquals(0, h.db.count("SELECT COUNT(*) FROM app_user WHERE username_normalized = 'other_teacher'"));

        // Missing / malformed Idempotency-Key: 400 and no business side effect.
        MvcResult missing = mvc.perform(post("/api/v1/admin/users")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body("username", "no_key_teacher", "displayName", "无键", "role", "TEACHER")))
                .andExpect(status().isBadRequest())
                .andReturn();
        assertEquals("IDEMPOTENCY_KEY_REQUIRED", json(missing).get("code").asText());
        MvcResult invalid = mvc.perform(post("/api/v1/admin/users")
                        .header("Idempotency-Key", "short")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body("username", "bad_key_teacher", "displayName", "坏键", "role", "TEACHER")))
                .andExpect(status().isBadRequest())
                .andReturn();
        assertEquals("IDEMPOTENCY_KEY_INVALID", json(invalid).get("code").asText());
        assertEquals(0, h.db.count("SELECT COUNT(*) FROM app_user WHERE username_normalized IN ('no_key_teacher','bad_key_teacher')"));

        // A failed request releases its key: the same key may be reused for a corrected payload.
        MvcResult failed = mvc.perform(post("/api/v1/admin/users")
                        .header("Idempotency-Key", "key-b2-retry")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body("username", "dup_teacher", "displayName", "重复", "role", "STUDENT")))
                .andExpect(status().isUnprocessableEntity())
                .andReturn();
        assertEquals("ROLE_NOT_ALLOWED", json(failed).get("code").asText());
        assertEquals(null, idemRow("key-b2-retry"), "failed request must release the idempotency key");
        MvcResult corrected = mvc.perform(post("/api/v1/admin/users")
                        .header("Idempotency-Key", "key-b2-retry")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body("username", "dup_teacher", "displayName", "重复", "role", "TEACHER")))
                .andExpect(status().isCreated())
                .andReturn();
        assertEquals(16, json(corrected).get("temporaryPassword").asText().length());
        assertEquals(2, h.auditCount("USER_CREATED"));
    }

    // ------------------------------------------------------------------ B4

    @Test
    void b4_replayDoesNotRepeatDisableAuditAndFailuresReleaseTheKey() throws Exception {
        h.seedUser(AdminTestSupport.TEACHER_ID, "teacher_li", "李老师", "TEACHER", "ACTIVE", 1, false,
                "2026-01-02T00:00:00.000Z", null, null);
        h.seedSession("00000000-0000-7000-8000-000000003001", AdminTestSupport.TEACHER_ID, "ACTIVE",
                "2026-01-03T00:00:00.000Z", null, null);
        String payload = body("status", "DISABLED", "reason", "违规");

        MvcResult first = mvc.perform(patch("/api/v1/admin/users/" + AdminTestSupport.TEACHER_ID + "/status")
                        .header("Idempotency-Key", "key-b4-0001")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode firstJson = json(first);
        assertEquals("DISABLED", firstJson.get("status").asText());
        String disabledAt = firstJson.get("disabledAt").asText();
        assertEquals(AdminTestSupport.ADMIN_ID, firstJson.get("disabledBy").asText());
        assertFalse(firstJson.has("passwordHash"));
        assertEquals(1, h.auditCount("USER_DISABLED"));
        assertEquals(2, Db.integer(h.userRow(AdminTestSupport.TEACHER_ID), "auth_version", 0));
        assertEquals("REVOKED", Db.str(h.sessions(AdminTestSupport.TEACHER_ID).get(0), "status"));

        MvcResult replay = mvc.perform(patch("/api/v1/admin/users/" + AdminTestSupport.TEACHER_ID + "/status")
                        .header("Idempotency-Key", "key-b4-0001")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andExpect(status().isOk())
                .andReturn();
        assertEquals("true", replay.getResponse().getHeader("Idempotency-Replayed"));
        assertEquals(disabledAt, json(replay).get("disabledAt").asText());
        assertEquals(1, h.auditCount("USER_DISABLED"), "replay must not write a second audit");
        assertEquals(2, Db.integer(h.userRow(AdminTestSupport.TEACHER_ID), "auth_version", 0),
                "replay must not bump auth_version again");

        // A new key for the same already-DISABLED state is a natural no-op: 200, no audit.
        MvcResult noop = mvc.perform(patch("/api/v1/admin/users/" + AdminTestSupport.TEACHER_ID + "/status")
                        .header("Idempotency-Key", "key-b4-noop")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andExpect(status().isOk())
                .andReturn();
        assertEquals("DISABLED", json(noop).get("status").asText());
        assertEquals(1, h.auditCount("USER_DISABLED"));

        // 409 SELF_DISABLE_FORBIDDEN: error body comes from the shared handler, key is released.
        MvcResult self = mvc.perform(patch("/api/v1/admin/users/" + AdminTestSupport.ADMIN_ID + "/status")
                        .header("Idempotency-Key", "key-b4-self")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body("status", "DISABLED")))
                .andExpect(status().isConflict())
                .andReturn();
        JsonNode err = json(self);
        assertEquals("SELF_DISABLE_FORBIDDEN", err.get("code").asText());
        assertEquals("req-admin-test-1", err.get("requestId").asText());
        assertEquals(null, idemRow("key-b4-self"), "4xx must release the key");
        assertEquals(1, h.auditCount("USER_DISABLED"), "the rejected self-disable must not add an audit");
        assertEquals("ACTIVE", Db.str(h.userRow(AdminTestSupport.ADMIN_ID), "status"));

        // Missing Idempotency-Key on PATCH: 400.
        MvcResult noKey = mvc.perform(patch("/api/v1/admin/users/" + AdminTestSupport.TEACHER_ID + "/status")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body("status", "ACTIVE")))
                .andExpect(status().isBadRequest())
                .andReturn();
        assertEquals("IDEMPOTENCY_KEY_REQUIRED", json(noKey).get("code").asText());
        assertEquals("DISABLED", Db.str(h.userRow(AdminTestSupport.TEACHER_ID), "status"));
    }

    // ------------------------------------------------------------------ B5

    @Test
    void b5_replayIsSanitisedAndANewKeyRotatesTheTemporaryPasswordAgain() throws Exception {
        h.seedUser(AdminTestSupport.STUDENT_ID, "student_zhang", "张同学", "STUDENT", "ACTIVE", 1, false,
                "2026-01-02T00:00:00.000Z", null, null);
        h.seedSession("00000000-0000-7000-8000-000000003101", AdminTestSupport.STUDENT_ID, "ACTIVE",
                "2026-01-03T00:00:00.000Z", null, null);

        String path = "/api/v1/admin/users/" + AdminTestSupport.STUDENT_ID + "/password-reset";
        MvcResult first = mvc.perform(post(path).header("Idempotency-Key", "key-b5-0001"))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode firstJson = json(first);
        String temp1 = firstJson.get("temporaryPassword").asText();
        assertEquals(16, temp1.length());
        assertEquals(AdminTestSupport.STUDENT_ID, firstJson.get("user").get("id").asText());
        assertTrue(firstJson.get("user").get("mustChangePassword").asBoolean());
        assertEquals(1, h.auditCount("AUTH_PASSWORD_RESET"));
        assertEquals(2, Db.integer(h.userRow(AdminTestSupport.STUDENT_ID), "auth_version", 0));
        assertTrue(h.passwords.matches(temp1, Db.str(h.userRow(AdminTestSupport.STUDENT_ID), "password_hash")));
        assertEquals("REVOKED", Db.str(h.sessions(AdminTestSupport.STUDENT_ID).get(0), "status"));

        // Replay: 200, user only, no secret; hash/auth_version/audit unchanged.
        String hashAfterFirst = Db.str(h.userRow(AdminTestSupport.STUDENT_ID), "password_hash");
        MvcResult replay = mvc.perform(post(path).header("Idempotency-Key", "key-b5-0001"))
                .andExpect(status().isOk())
                .andReturn();
        assertEquals("true", replay.getResponse().getHeader("Idempotency-Replayed"));
        JsonNode replayJson = json(replay);
        assertFalse(replayJson.has("temporaryPassword"));
        assertTrue(replayJson.get("user").get("mustChangePassword").asBoolean());
        assertEquals(hashAfterFirst, Db.str(h.userRow(AdminTestSupport.STUDENT_ID), "password_hash"));
        assertEquals(2, Db.integer(h.userRow(AdminTestSupport.STUDENT_ID), "auth_version", 0));
        assertEquals(1, h.auditCount("AUTH_PASSWORD_RESET"));
        assertFalse(Db.str(idemRow("key-b5-0001"), "response_body_json").contains(temp1));

        // A NEW key is a new reset: new temporary password, old one becomes invalid.
        MvcResult second = mvc.perform(post(path).header("Idempotency-Key", "key-b5-0002"))
                .andExpect(status().isOk())
                .andReturn();
        String temp2 = json(second).get("temporaryPassword").asText();
        assertNotEquals(temp1, temp2);
        assertEquals(16, temp2.length());
        String hashAfterSecond = Db.str(h.userRow(AdminTestSupport.STUDENT_ID), "password_hash");
        assertTrue(h.passwords.matches(temp2, hashAfterSecond));
        assertFalse(h.passwords.matches(temp1, hashAfterSecond), "the previous temporary password must stop working");
        assertEquals(3, Db.integer(h.userRow(AdminTestSupport.STUDENT_ID), "auth_version", 0));
        assertEquals(2, h.auditCount("AUTH_PASSWORD_RESET"));

        // No Idempotency-Key -> 400, no reset.
        MvcResult noKey = mvc.perform(post(path)).andExpect(status().isBadRequest()).andReturn();
        assertEquals("IDEMPOTENCY_KEY_REQUIRED", json(noKey).get("code").asText());
        assertEquals(3, Db.integer(h.userRow(AdminTestSupport.STUDENT_ID), "auth_version", 0));
        assertEquals(2, h.auditCount("AUTH_PASSWORD_RESET"));

        // Unknown user with a valid key -> 404 USER_NOT_FOUND, key released.
        String unknown = "/api/v1/admin/users/00000000-0000-7000-8000-0000000009ff/password-reset";
        MvcResult notFound = mvc.perform(post(unknown).header("Idempotency-Key", "key-b5-404"))
                .andExpect(status().isNotFound())
                .andReturn();
        assertEquals("USER_NOT_FOUND", json(notFound).get("code").asText());
        assertEquals(null, idemRow("key-b5-404"));
    }

    // ------------------------------------------------------------------ B8

    @Test
    void b8_replayAndNaturalNoopDoNotDuplicateAuditAndFailedKeyCanBeCorrected() throws Exception {
        h.seedUser(AdminTestSupport.TEACHER_ID, "teacher_li", "李老师", "TEACHER", "ACTIVE", 1, false, T, null, null);
        h.seedCourse(AdminTestSupport.COURSE_ID, "数据库系统原理", AdminTestSupport.TEACHER_ID, "ACTIVE", T);
        String path = "/api/v1/admin/courses/" + AdminTestSupport.COURSE_ID + "/status";
        String payload = body("status", "DISABLED", "reason", "违规内容");

        // A failing attempt releases the key, so a corrected payload can reuse it.
        MvcResult bad = mvc.perform(patch(path)
                        .header("Idempotency-Key", "key-b8-0001")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body("status", "BOGUS")))
                .andExpect(status().isUnprocessableEntity())
                .andReturn();
        assertEquals("VALIDATION_FAILED", json(bad).get("code").asText());
        assertEquals(null, idemRow("key-b8-0001"));
        assertEquals("ACTIVE", Db.str(h.db.one("SELECT * FROM course WHERE id = ?", AdminTestSupport.COURSE_ID), "status"));
        assertEquals(0, h.auditCount("COURSE_DISABLED"));

        MvcResult first = mvc.perform(patch(path)
                        .header("Idempotency-Key", "key-b8-0001")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode firstJson = json(first);
        assertEquals("DISABLED", firstJson.get("status").asText());
        assertEquals("违规内容", firstJson.get("disabledReason").asText());
        assertEquals("李老师", firstJson.get("teacher").get("displayName").asText());
        assertEquals(1, h.auditCount("COURSE_DISABLED"));
        Map<String, Object> courseAfterFirst = h.db.one("SELECT * FROM course WHERE id = ?", AdminTestSupport.COURSE_ID);
        assertEquals(2, Db.integer(courseAfterFirst, "row_version", 0));

        MvcResult replay = mvc.perform(patch(path)
                        .header("Idempotency-Key", "key-b8-0001")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andExpect(status().isOk())
                .andReturn();
        assertEquals("true", replay.getResponse().getHeader("Idempotency-Replayed"));
        assertEquals(firstJson.get("disabledAt").asText(), json(replay).get("disabledAt").asText());
        assertEquals(1, h.auditCount("COURSE_DISABLED"));
        assertEquals(2, Db.integer(h.db.one("SELECT * FROM course WHERE id = ?", AdminTestSupport.COURSE_ID),
                "row_version", 0), "replay must not bump row_version again");

        // New key + same state -> natural 200 no-op, no audit/row_version churn.
        MvcResult noop = mvc.perform(patch(path)
                        .header("Idempotency-Key", "key-b8-noop")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andExpect(status().isOk())
                .andReturn();
        assertEquals("DISABLED", json(noop).get("status").asText());
        assertEquals(1, h.auditCount("COURSE_DISABLED"));
        assertEquals(2, Db.integer(h.db.one("SELECT * FROM course WHERE id = ?", AdminTestSupport.COURSE_ID),
                "row_version", 0));

        // Missing key -> 400.
        MvcResult noKey = mvc.perform(patch(path)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body("status", "ACTIVE")))
                .andExpect(status().isBadRequest())
                .andReturn();
        assertEquals("IDEMPOTENCY_KEY_REQUIRED", json(noKey).get("code").asText());
        assertEquals("DISABLED", Db.str(h.db.one("SELECT * FROM course WHERE id = ?", AdminTestSupport.COURSE_ID),
                "status"));
    }

    // ------------------------------------------------------------------ reads / errors at HTTP layer

    @Test
    void readsSerializeCamelCaseJsonAndNonAdminIsRejectedBeforeAnyServiceCall() throws Exception {
        h.seedUser(AdminTestSupport.TEACHER_ID, "teacher_li", "李老师", "TEACHER", "ACTIVE", 1, false, T, null, null);
        h.seedUser(AdminTestSupport.STUDENT_ID, "student_zhang", "张同学", "STUDENT", "ACTIVE", 1, false, T, null, null);

        MvcResult users = mvc.perform(get("/api/v1/admin/users"))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode page = json(users);
        assertEquals(1, page.get("page").asInt());
        assertEquals(20, page.get("pageSize").asInt());
        assertEquals(3, page.get("total").asInt());
        assertEquals(1, page.get("totalPages").asInt());
        JsonNode adminItem = null;
        for (JsonNode item : page.get("items")) {
            if ("admin".equals(item.get("username").asText())) adminItem = item;
        }
        assertNotNull(adminItem, "admin item must be present");
        assertTrue(adminItem.has("disabledAt"));
        assertTrue(adminItem.has("disabledBy"));
        assertEquals(0, adminItem.get("courseCount").asInt());
        assertTrue(adminItem.get("mustChangePassword").isBoolean());
        assertFalse(page.toString().contains("password_hash"));
        assertFalse(page.toString().contains("$argon2id$"));

        JsonNode health = json(mvc.perform(get("/api/v1/admin/system/health"))
                .andExpect(status().isOk()).andReturn());
        assertEquals("UP", health.get("status").asText());
        assertEquals(8, health.get("components").size());
        assertTrue(health.get("queue").has("ingestQueued"));
        assertTrue(health.get("limits").isObject());

        // Malformed path UUID is the resource-domain 404, not 422.
        MvcResult badId = mvc.perform(get("/api/v1/admin/users/not-a-uuid"))
                .andExpect(status().isNotFound()).andReturn();
        assertEquals("USER_NOT_FOUND", json(badId).get("code").asText());

        // Unknown query enum -> 422 VALIDATION_FAILED from the shared handler.
        MvcResult badEnum = mvc.perform(get("/api/v1/admin/users").param("role", "OWNER"))
                .andExpect(status().isUnprocessableEntity()).andReturn();
        assertEquals("VALIDATION_FAILED", json(badEnum).get("code").asText());
        assertTrue(json(badEnum).get("details").get("fields").get(0).get("field").asText().equals("role"));

        // Non-admin is rejected by the controller's AccessService guard (second line of defence).
        AdminTestSupport.loginAs(AdminTestSupport.TEACHER_ID, "teacher_li", "TEACHER");
        MvcResult forbidden = mvc.perform(get("/api/v1/admin/users"))
                .andExpect(status().isForbidden()).andReturn();
        assertEquals("FORBIDDEN", json(forbidden).get("code").asText());
        // A non-admin write never reaches the service or writes an audit event.
        MvcResult forbiddenWrite = mvc.perform(patch("/api/v1/admin/users/" + AdminTestSupport.STUDENT_ID + "/status")
                        .header("Idempotency-Key", "key-nonadmin-01")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body("status", "DISABLED")))
                .andExpect(status().isForbidden()).andReturn();
        assertEquals("FORBIDDEN", json(forbiddenWrite).get("code").asText());
        assertEquals(0, h.auditCount("USER_DISABLED"));
        assertEquals("ACTIVE", Db.str(h.userRow(AdminTestSupport.STUDENT_ID), "status"));
    }
}
