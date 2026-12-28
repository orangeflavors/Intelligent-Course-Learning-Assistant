package cn.icla.course;

import cn.icla.common.Crypto;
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
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.Import;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * End-to-end tests for C1-C9 and D1-D4 against a private in-memory H2 database.
 *
 * Only the shared infrastructure and the cn.icla.course module are scanned, so this test is
 * independent of other feature modules that are developed in parallel.
 */
class CourseApiIntegrationTest {
    private static final String HMAC_SECRET = "course-integration-hmac-secret";
    private static final String AUTH = "Authorization";
    private static final String IK = "Idempotency-Key";
    private static final String CONFIRM = "X-Confirm-Resource";
    private static final MediaType JSON = MediaType.APPLICATION_JSON;

    @Configuration
    @EnableAutoConfiguration
    @EnableConfigurationProperties(IclaProperties.class)
    @ComponentScan(basePackages = {
            "cn.icla.common", "cn.icla.config", "cn.icla.idempotency",
            "cn.icla.security", "cn.icla.audit", "cn.icla.web"
    })
    @Import({AccessService.class, CourseService.class, InviteService.class, MemberService.class,
            KnowledgeBaseService.class, CourseController.class, CourseInvitationController.class,
            KnowledgeBaseController.class})
    static class TestApp {}

    private static ConfigurableApplicationContext context;
    private static MockMvc mvc;
    private static JdbcTemplate jdbc;
    private static JwtService jwt;

    private record User(String id, String username, String displayName, String role, String token) {}

    @BeforeAll
    static void bootContext() {
        // Start a real (random-port) Spring Boot application context instead of Spring's
        // TestContext: the Boot test jar registers Mockito listeners that cannot self-attach on
        // the JDK used here, and these tests need no mocking at all. Command-line arguments
        // override application.yml so the test gets its own in-memory database and HMAC secret.
        ConfigurableApplicationContext ctx = new SpringApplicationBuilder(TestApp.class)
                .web(WebApplicationType.SERVLET)
                .run(
                        "--server.port=0",
                        "--spring.datasource.url="
                                + "jdbc:h2:mem:icla_course_it;MODE=MySQL;DATABASE_TO_LOWER=TRUE;"
                                + "CASE_INSENSITIVE_IDENTIFIERS=TRUE;DB_CLOSE_DELAY=-1;DB_CLOSE_ON_EXIT=FALSE",
                        "--spring.datasource.driver-class-name=org.h2.Driver",
                        "--spring.datasource.username=sa",
                        "--spring.datasource.password=",
                        "--spring.flyway.enabled=true",
                        "--icla.data-dir=target/course-test-data",
                        "--icla.security.hmac-secret=" + HMAC_SECRET,
                        "--spring.main.banner-mode=off",
                        "--logging.level.root=WARN",
                        "--logging.level.cn.icla=WARN");
        context = ctx;
        jdbc = ctx.getBean(JdbcTemplate.class);
        jwt = ctx.getBean(JwtService.class);
        mvc = MockMvcBuilders.webAppContextSetup((WebApplicationContext) ctx)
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
    void setUp() {
        jdbc.update("DELETE FROM audit_event");
        jdbc.update("DELETE FROM idempotency_record");
        jdbc.update("DELETE FROM course_invite");
        jdbc.update("DELETE FROM course_member");
        jdbc.update("DELETE FROM knowledge_base");
        jdbc.update("DELETE FROM material");
        jdbc.update("DELETE FROM material_version");
        jdbc.update("DELETE FROM qa_session");
        jdbc.update("DELETE FROM course");
        jdbc.update("DELETE FROM auth_session");
        jdbc.update("DELETE FROM app_user");
    }

    // ------------------------------------------------------------------ C1-C4

    @Test
    void courseCrudRoleViewsAndIdempotency() throws Exception {
        User teacher = seedUser("teacher_alpha", "张老师", "TEACHER");
        User otherTeacher = seedUser("teacher_beta", "李老师", "TEACHER");
        User student = seedUser("student_alpha", "王同学", "STUDENT");
        User admin = seedUser("admin_alpha", "平台管理员", "ADMIN");

        // C1 empty page
        mvc.perform(get("/api/v1/courses").header(AUTH, bearer(teacher)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items").isEmpty())
                .andExpect(jsonPath("$.page").value(1))
                .andExpect(jsonPath("$.pageSize").value(20))
                .andExpect(jsonPath("$.total").value(0))
                .andExpect(jsonPath("$.totalPages").value(0));

        // C2 platform role gate / IK requirement / field validation
        mvc.perform(post("/api/v1/courses").header(AUTH, bearer(student)).header(IK, key())
                        .contentType(JSON).content("{\"name\":\"bad\"}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));
        mvc.perform(post("/api/v1/courses").header(AUTH, bearer(admin)).header(IK, key())
                        .contentType(JSON).content("{\"name\":\"bad\"}"))
                .andExpect(status().isForbidden());
        mvc.perform(post("/api/v1/courses").header(AUTH, bearer(teacher))
                        .contentType(JSON).content("{\"name\":\"x\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("IDEMPOTENCY_KEY_REQUIRED"));
        mvc.perform(post("/api/v1/courses").header(AUTH, bearer(teacher)).header(IK, key())
                        .contentType(JSON).content("{\"name\":\"   \"}"))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.details.fields[0].field").value("name"));
        mvc.perform(post("/api/v1/courses").header(AUTH, bearer(teacher)).header(IK, key())
                        .contentType(JSON).content("{\"name\":\"" + "x".repeat(101) + "\"}"))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.details.fields[0].code").value("TOO_LONG"));

        // C2 create: trim + multiline description + teacher view counters
        String createKey = key();
        String createBody = "{\"name\":\"  Java 入门  \",\"description\":\"第一行\\n第二行\"}";
        MvcResult created = mvc.perform(post("/api/v1/courses").header(AUTH, bearer(teacher))
                        .header(IK, createKey).contentType(JSON).content(createBody))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.name").value("Java 入门"))
                .andExpect(jsonPath("$.description").value("第一行\n第二行"))
                .andExpect(jsonPath("$.status").value("ACTIVE"))
                .andExpect(jsonPath("$.memberRole").value("TEACHER"))
                .andExpect(jsonPath("$.teacher.id").value(teacher.id()))
                .andExpect(jsonPath("$.teacher.displayName").value("张老师"))
                .andExpect(jsonPath("$.memberCount").value(0))
                .andExpect(jsonPath("$.knowledgeBaseCount").value(0))
                .andExpect(jsonPath("$.materialCount").value(0))
                .andExpect(jsonPath("$.publishedMaterialCount").value(0))
                .andExpect(jsonPath("$.joinedAt").isNotEmpty())
                .andReturn();
        String courseId = json(created).get("id").asText();
        assertEquals(1, count("SELECT COUNT(*) FROM course_member WHERE course_id=? AND user_id=? "
                + "AND member_role='TEACHER' AND status='ACTIVE'", courseId, teacher.id()));
        assertEquals("ACTIVE", jdbc.queryForObject("SELECT status FROM course WHERE id=?", String.class, courseId));
        assertEquals(1, count("SELECT COUNT(*) FROM audit_event WHERE action='COURSE_CREATED' AND course_id=? "
                + "AND audience='COURSE' AND result='SUCCESS' AND object_type='COURSE'", courseId));

        // C2 same key replay -> 200 with the same body; different body -> 409 IDEMPOTENCY_KEY_REUSED
        mvc.perform(post("/api/v1/courses").header(AUTH, bearer(teacher)).header(IK, createKey)
                        .contentType(JSON).content(createBody))
                .andExpect(status().isOk())
                .andExpect(header().string("Idempotency-Replayed", "true"))
                .andExpect(jsonPath("$.id").value(courseId))
                .andExpect(jsonPath("$.memberRole").value("TEACHER"));
        mvc.perform(post("/api/v1/courses").header(AUTH, bearer(teacher)).header(IK, createKey)
                        .contentType(JSON).content("{\"name\":\"另一个课程\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("IDEMPOTENCY_KEY_REUSED"));
        assertEquals(1, count("SELECT COUNT(*) FROM course WHERE teacher_id=?", teacher.id()));

        // C1 teacher view has counters; C1 student (not a member) is empty
        mvc.perform(get("/api/v1/courses").header(AUTH, bearer(teacher)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.items[0].id").value(courseId))
                .andExpect(jsonPath("$.items[0].memberCount").value(0))
                .andExpect(jsonPath("$.items[0].knowledgeBaseCount").value(0))
                .andExpect(jsonPath("$.items[0].materialCount").value(0))
                .andExpect(jsonPath("$.items[0].publishedMaterialCount").value(0));
        mvc.perform(get("/api/v1/courses").header(AUTH, bearer(student)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(0));
        mvc.perform(get("/api/v1/courses").header(AUTH, bearer(admin)))
                .andExpect(status().isForbidden());

        // C3 permission matrix
        mvc.perform(get("/api/v1/courses/" + courseId).header(AUTH, bearer(teacher)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(courseId))
                .andExpect(jsonPath("$.memberRole").value("TEACHER"))
                .andExpect(jsonPath("$.memberCount").value(0));
        mvc.perform(get("/api/v1/courses/" + courseId).header(AUTH, bearer(student)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("RESOURCE_NOT_FOUND"));
        mvc.perform(get("/api/v1/courses/" + courseId).header(AUTH, bearer(otherTeacher)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("RESOURCE_NOT_FOUND"));
        mvc.perform(get("/api/v1/courses/" + courseId).header(AUTH, bearer(admin)))
                .andExpect(status().isForbidden());

        // Student members are forbidden from teacher-only writes (non-members would be 404).
        seedMember(courseId, student.id(), "STUDENT", "ACTIVE", Times.now());

        // C4 permission matrix + validation + ignored privilege fields
        mvc.perform(patch("/api/v1/courses/" + courseId).header(AUTH, bearer(student)).header(IK, key())
                        .contentType(JSON).content("{\"name\":\"hack\"}"))
                .andExpect(status().isForbidden());
        mvc.perform(patch("/api/v1/courses/" + courseId).header(AUTH, bearer(otherTeacher)).header(IK, key())
                        .contentType(JSON).content("{\"name\":\"hack\"}"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("RESOURCE_NOT_FOUND"));
        mvc.perform(patch("/api/v1/courses/" + courseId).header(AUTH, bearer(teacher)).header(IK, key())
                        .contentType(JSON).content("{}"))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
        mvc.perform(patch("/api/v1/courses/" + courseId).header(AUTH, bearer(teacher)).header(IK, key())
                        .contentType(JSON).content("{\"name\":null}"))
                .andExpect(status().isUnprocessableEntity());
        mvc.perform(patch("/api/v1/courses/" + courseId).header(AUTH, bearer(teacher)).header(IK, key())
                        .contentType(JSON).content("{\"name\":\"   \"}"))
                .andExpect(status().isUnprocessableEntity());

        String courseUpdateKey = key();
        String courseUpdateBody = "{\"name\":\" Java 进阶 \",\"description\":\"\",\"status\":\"DISABLED\","
                + "\"teacherId\":\"" + student.id() + "\"}";
        mvc.perform(patch("/api/v1/courses/" + courseId).header(AUTH, bearer(teacher)).header(IK, courseUpdateKey)
                        .contentType(JSON).content(courseUpdateBody))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.name").value("Java 进阶"))
                .andExpect(jsonPath("$.description").value(""))
                .andExpect(jsonPath("$.status").value("ACTIVE"))
                .andExpect(jsonPath("$.teacher.id").value(teacher.id()))
                .andExpect(jsonPath("$.memberRole").value("TEACHER"));
        assertEquals("ACTIVE", jdbc.queryForObject("SELECT status FROM course WHERE id=?", String.class, courseId));
        assertEquals(teacher.id(), jdbc.queryForObject("SELECT teacher_id FROM course WHERE id=?", String.class, courseId));
        assertEquals(1, count("SELECT COUNT(*) FROM audit_event WHERE action='COURSE_UPDATED' AND course_id=? "
                + "AND audience='COURSE' AND result='SUCCESS' AND metadata_json LIKE '%changedFields%'", courseId));
        // C4 same-key replay returns 200 with the original body and does not write a second audit.
        mvc.perform(patch("/api/v1/courses/" + courseId).header(AUTH, bearer(teacher)).header(IK, courseUpdateKey)
                        .contentType(JSON).content(courseUpdateBody))
                .andExpect(status().isOk())
                .andExpect(header().string("Idempotency-Replayed", "true"))
                .andExpect(jsonPath("$.name").value("Java 进阶"))
                .andExpect(jsonPath("$.status").value("ACTIVE"));
        assertEquals(1, count("SELECT COUNT(*) FROM audit_event WHERE action='COURSE_UPDATED' AND course_id=? "
                + "AND audience='COURSE' AND result='SUCCESS'", courseId));

        // Same teacher may reuse a course name (no uniqueness requirement).
        String course2 = createCourse(teacher, "Java 进阶");
        assertNotEquals(courseId, course2);
        assertEquals(2, count("SELECT COUNT(*) FROM course WHERE teacher_id=?", teacher.id()));

        // C1 ordering: updatedAt DESC, id DESC; paging; page size validation.
        Thread.sleep(8);
        mvc.perform(patch("/api/v1/courses/" + course2).header(AUTH, bearer(teacher)).header(IK, key())
                        .contentType(JSON).content("{\"description\":\"second\"}"))
                .andExpect(status().isOk());
        Thread.sleep(8);
        mvc.perform(patch("/api/v1/courses/" + courseId).header(AUTH, bearer(teacher)).header(IK, key())
                        .contentType(JSON).content("{\"description\":\"first updated\"}"))
                .andExpect(status().isOk());
        mvc.perform(get("/api/v1/courses").header(AUTH, bearer(teacher))
                        .param("page", "1").param("pageSize", "1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(2))
                .andExpect(jsonPath("$.totalPages").value(2))
                .andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.items[0].id").value(courseId));
        mvc.perform(get("/api/v1/courses").header(AUTH, bearer(teacher))
                        .param("page", "2").param("pageSize", "1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].id").value(course2));
        mvc.perform(get("/api/v1/courses").header(AUTH, bearer(teacher))
                        .param("page", "3").param("pageSize", "1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items").isEmpty())
                .andExpect(jsonPath("$.total").value(2));
        mvc.perform(get("/api/v1/courses").header(AUTH, bearer(teacher)).param("pageSize", "101"))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
        mvc.perform(get("/api/v1/courses").header(AUTH, bearer(teacher)).param("page", "0"))
                .andExpect(status().isUnprocessableEntity());
    }

    // ------------------------------------------------------------------ C5-C9

    @Test
    void inviteRedeemAndMemberLifecycle() throws Exception {
        User teacher = seedUser("teacher_inv", "陈老师", "TEACHER");
        User otherTeacher = seedUser("teacher_inv2", "刘老师", "TEACHER");
        User s1 = seedUser("stu_alpha", "学生甲", "STUDENT");
        User s2 = seedUser("stu_beta", "学生乙", "STUDENT");
        User admin = seedUser("admin_inv", "平台管理员", "ADMIN");
        String courseId = createCourse(teacher, "操作系统");

        // C5 before any invite: inactive metadata, never a plaintext code.
        mvc.perform(get(invitePath(courseId)).header(AUTH, bearer(teacher)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.active").value(false))
                .andExpect(jsonPath("$.maskedCode").doesNotExist());
        // A non-member student is indistinguishable from any other non-member at this point.
        mvc.perform(get(invitePath(courseId)).header(AUTH, bearer(s1)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("RESOURCE_NOT_FOUND"));
        mvc.perform(get(invitePath(courseId)).header(AUTH, bearer(otherTeacher)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("RESOURCE_NOT_FOUND"));
        mvc.perform(get(invitePath(courseId)).header(AUTH, bearer(admin)))
                .andExpect(status().isForbidden());

        // C6 permission gates
        mvc.perform(post(invitePath(courseId)).header(AUTH, bearer(s1)).header(IK, key()))
                .andExpect(status().isNotFound());
        mvc.perform(post(invitePath(courseId)).header(AUTH, bearer(otherTeacher)).header(IK, key()))
                .andExpect(status().isNotFound());
        mvc.perform(post(invitePath(courseId)).header(AUTH, bearer(teacher)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("IDEMPOTENCY_KEY_REQUIRED"));

        // C6 first generation
        String genKey1 = key();
        MvcResult gen1 = mvc.perform(post(invitePath(courseId)).header(AUTH, bearer(teacher)).header(IK, genKey1))
                .andExpect(status().isCreated())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.courseId").value(courseId))
                .andExpect(jsonPath("$.reset").value(false))
                .andExpect(jsonPath("$.code").isString())
                .andExpect(jsonPath("$.maskedCode").isString())
                .andExpect(jsonPath("$.last4").isString())
                .andExpect(jsonPath("$.createdAt").isString())
                .andReturn();
        JsonNode g1 = json(gen1);
        String code1 = g1.get("code").asText();
        String norm1 = code1.replace("-", "");
        assertTrue(InviteCodes.isValidNormalized(norm1), "generated code must be 12 Crockford chars");
        assertTrue(code1.matches("[0-9A-HJKMNP-TV-Z]{4}-[0-9A-HJKMNP-TV-Z]{4}-[0-9A-HJKMNP-TV-Z]{4}"));
        assertEquals(norm1.substring(8), g1.get("last4").asText());
        assertEquals(InviteCodes.maskedFromLast4(norm1.substring(8)), g1.get("maskedCode").asText());
        assertTrue(g1.get("maskedCode").asText().endsWith(g1.get("last4").asText()));

        String activeId1 = jdbc.queryForObject(
                "SELECT id FROM course_invite WHERE course_id=? AND status='ACTIVE'", String.class, courseId);
        assertEquals(Crypto.hmacSha256Hex(HMAC_SECRET, norm1), jdbc.queryForObject(
                "SELECT code_hash FROM course_invite WHERE id=?", String.class, activeId1));
        assertEquals(g1.get("last4").asText(), jdbc.queryForObject(
                "SELECT code_hint FROM course_invite WHERE id=?", String.class, activeId1));
        assertEquals(teacher.id(), jdbc.queryForObject(
                "SELECT created_by FROM course_invite WHERE id=?", String.class, activeId1));
        // No plaintext in the invite row, the audit event or the sanitized idempotency snapshot.
        Map<String, Object> inviteRow = jdbc.queryForMap("SELECT * FROM course_invite WHERE id=?", activeId1);
        for (Object v : inviteRow.values()) {
            if (v != null) assertFalse(String.valueOf(v).contains(norm1), "invite row must not contain plaintext");
        }
        String inviteAudit = jdbc.queryForObject(
                "SELECT metadata_json FROM audit_event WHERE action='INVITE_ROTATED' AND course_id=?", String.class, courseId);
        assertNotNull(inviteAudit);
        assertFalse(inviteAudit.contains(norm1));
        assertFalse(inviteAudit.contains(code1));
        String idemSnapshot = jdbc.queryForObject(
                "SELECT response_body_json FROM idempotency_record WHERE idempotency_key=?", String.class, genKey1);
        assertNotNull(idemSnapshot);
        assertFalse(idemSnapshot.contains(norm1));
        assertFalse(Json.mapper().readTree(idemSnapshot).has("code"));
        assertEquals(g1.get("maskedCode").asText(), Json.mapper().readTree(idemSnapshot).get("maskedCode").asText());

        // C5 after generation only returns the mask/last4 metadata.
        mvc.perform(get(invitePath(courseId)).header(AUTH, bearer(teacher)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.active").value(true))
                .andExpect(jsonPath("$.code").doesNotExist())
                .andExpect(jsonPath("$.maskedCode").value(g1.get("maskedCode").asText()))
                .andExpect(jsonPath("$.last4").value(g1.get("last4").asText()))
                .andExpect(jsonPath("$.createdAt").value(g1.get("createdAt").asText()))
                .andExpect(jsonPath("$.createdBy.id").value(teacher.id()))
                .andExpect(jsonPath("$.createdBy.displayName").value("陈老师"));

        // C6 same-key replay -> 200 and no plaintext; no new invite row.
        mvc.perform(post(invitePath(courseId)).header(AUTH, bearer(teacher)).header(IK, genKey1))
                .andExpect(status().isOk())
                .andExpect(header().string("Idempotency-Replayed", "true"))
                .andExpect(jsonPath("$.code").doesNotExist())
                .andExpect(jsonPath("$.maskedCode").value(g1.get("maskedCode").asText()))
                .andExpect(jsonPath("$.last4").value(g1.get("last4").asText()))
                .andExpect(jsonPath("$.reset").value(false))
                .andExpect(jsonPath("$.courseId").value(courseId));
        assertEquals(1, count("SELECT COUNT(*) FROM course_invite WHERE course_id=?", courseId));

        // C6 rotation: old invite is REVOKED and points at the new invite; new code takes over.
        MvcResult gen2 = mvc.perform(post(invitePath(courseId)).header(AUTH, bearer(teacher)).header(IK, key()))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.reset").value(true))
                .andReturn();
        JsonNode g2 = json(gen2);
        String code2 = g2.get("code").asText();
        String norm2 = code2.replace("-", "");
        assertNotEquals(code1, code2);
        assertTrue(InviteCodes.isValidNormalized(norm2));
        Map<String, Object> activeInvite = jdbc.queryForMap(
                "SELECT * FROM course_invite WHERE course_id=? AND status='ACTIVE'", courseId);
        Map<String, Object> revokedInvite = jdbc.queryForMap(
                "SELECT * FROM course_invite WHERE course_id=? AND status='REVOKED'", courseId);
        assertEquals(activeInvite.get("id"), revokedInvite.get("revoked_by_invite_id"));
        assertEquals(teacher.id(), revokedInvite.get("revoked_by"));
        assertNotNull(revokedInvite.get("revoked_at"));
        assertEquals(Crypto.hmacSha256Hex(HMAC_SECRET, norm2), activeInvite.get("code_hash"));
        assertEquals(1, count("SELECT COUNT(*) FROM course_invite WHERE course_id=? AND status='ACTIVE'", courseId));

        // C7 platform gate and invalid codes (old code, unknown code, missing field)
        String invalidBody = "{\"code\":\"" + code1 + "\"}";
        mvc.perform(post("/api/v1/course-invitations/redeem").header(AUTH, bearer(teacher))
                        .header(IK, key()).contentType(JSON).content("{\"code\":\"" + code2 + "\"}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));
        mvc.perform(post("/api/v1/course-invitations/redeem").header(AUTH, bearer(admin))
                        .header(IK, key()).contentType(JSON).content("{\"code\":\"" + code2 + "\"}"))
                .andExpect(status().isForbidden());
        mvc.perform(post("/api/v1/course-invitations/redeem").header(AUTH, bearer(s1))
                        .header(IK, key()).contentType(JSON).content(invalidBody))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("INVITE_CODE_INVALID"));
        mvc.perform(post("/api/v1/course-invitations/redeem").header(AUTH, bearer(s1))
                        .header(IK, key()).contentType(JSON).content("{\"code\":\"ABCD-EFGH-JK2M\"}"))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("INVITE_CODE_INVALID"));
        mvc.perform(post("/api/v1/course-invitations/redeem").header(AUTH, bearer(s1))
                        .header(IK, key()).contentType(JSON).content("{\"code\":\"short\"}"))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("INVITE_CODE_INVALID"));
        mvc.perform(post("/api/v1/course-invitations/redeem").header(AUTH, bearer(s1))
                        .header(IK, key()).contentType(JSON).content("{}"))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.details.fields[0].field").value("code"));
        assertEquals(0, count("SELECT COUNT(*) FROM course_member WHERE course_id=? AND user_id=?", courseId, s1.id()));

        // C7 onboarding with a normalized, human-friendly form of the current code:
        // lowercase, spaces + hyphens, Crockford I/L->1 and O->0 look-alikes.
        String friendly = norm2.toLowerCase(Locale.ROOT).replace('1', 'l').replace('0', 'o');
        String friendlyInput = " " + friendly.substring(0, 4) + "-" + friendly.substring(4, 8) + " " + friendly.substring(8) + " ";
        String redeemKey1 = key();
        String redeemBody1 = Json.write(Map.of("code", friendlyInput));
        MvcResult redeemed1 = mvc.perform(post("/api/v1/course-invitations/redeem").header(AUTH, bearer(s1))
                        .header(IK, redeemKey1).contentType(JSON).content(redeemBody1))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.alreadyMember").value(false))
                .andExpect(jsonPath("$.course.id").value(courseId))
                .andExpect(jsonPath("$.course.memberRole").value("STUDENT"))
                .andExpect(jsonPath("$.course.status").value("ACTIVE"))
                .andExpect(jsonPath("$.course.teacher.id").value(teacher.id()))
                .andExpect(jsonPath("$.course.memberCount").doesNotExist())
                .andExpect(jsonPath("$.course.knowledgeBaseCount").doesNotExist())
                .andExpect(jsonPath("$.course.materialCount").doesNotExist())
                .andExpect(jsonPath("$.course.publishedMaterialCount").doesNotExist())
                .andExpect(jsonPath("$.membership.memberRole").value("STUDENT"))
                .andExpect(jsonPath("$.membership.status").value("ACTIVE"))
                .andExpect(jsonPath("$.membership.joinedAt").isNotEmpty())
                .andReturn();
        String joined1 = json(redeemed1).get("membership").get("joinedAt").asText();
        Map<String, Object> member1 = jdbc.queryForMap(
                "SELECT * FROM course_member WHERE course_id=? AND user_id=?", courseId, s1.id());
        assertEquals("STUDENT", member1.get("member_role"));
        assertEquals("ACTIVE", member1.get("status"));
        assertEquals(joined1, member1.get("joined_at"));
        assertEquals(1, count("SELECT COUNT(*) FROM course_member WHERE course_id=? AND user_id=?", courseId, s1.id()));

        // C7 same-key replay of the 201 onboarding response -> 200 with the original body, no new
        // membership write, and no plaintext invite code in the idempotency snapshot.
        mvc.perform(post("/api/v1/course-invitations/redeem").header(AUTH, bearer(s1))
                        .header(IK, redeemKey1).contentType(JSON).content(redeemBody1))
                .andExpect(status().isOk())
                .andExpect(header().string("Idempotency-Replayed", "true"))
                .andExpect(jsonPath("$.alreadyMember").value(false))
                .andExpect(jsonPath("$.membership.joinedAt").value(joined1))
                .andExpect(jsonPath("$.course.id").value(courseId))
                .andExpect(jsonPath("$.course.materialCount").doesNotExist());
        String c7Snapshot = jdbc.queryForObject(
                "SELECT response_body_json FROM idempotency_record WHERE idempotency_key=?", String.class, redeemKey1);
        assertNotNull(c7Snapshot);
        assertFalse(c7Snapshot.contains(norm2));
        assertFalse(c7Snapshot.contains(friendlyInput));
        assertEquals(1, count("SELECT COUNT(*) FROM course_member WHERE course_id=? AND user_id=?", courseId, s1.id()));

        // Once a member, the same student is explicitly forbidden from teacher-only endpoints.
        mvc.perform(get(invitePath(courseId)).header(AUTH, bearer(s1)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));
        mvc.perform(post(invitePath(courseId)).header(AUTH, bearer(s1)).header(IK, key()))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));

        // Second redemption is naturally idempotent -> 200 alreadyMember=true, joinedAt unchanged.
        mvc.perform(post("/api/v1/course-invitations/redeem").header(AUTH, bearer(s1))
                        .header(IK, key()).contentType(JSON).content("{\"code\":\"" + code2 + "\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.alreadyMember").value(true))
                .andExpect(jsonPath("$.membership.joinedAt").value(joined1))
                .andExpect(jsonPath("$.course.id").value(courseId));
        assertEquals(1, count("SELECT COUNT(*) FROM course_member WHERE course_id=? AND user_id=?", courseId, s1.id()));

        // C1/C3 student views expose no unpublished statistics.
        mvc.perform(get("/api/v1/courses").header(AUTH, bearer(s1)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.items[0].id").value(courseId))
                .andExpect(jsonPath("$.items[0].memberRole").value("STUDENT"))
                .andExpect(jsonPath("$.items[0].memberCount").doesNotExist())
                .andExpect(jsonPath("$.items[0].materialCount").doesNotExist())
                .andExpect(jsonPath("$.items[0].publishedMaterialCount").doesNotExist())
                .andExpect(jsonPath("$.items[0].knowledgeBaseCount").doesNotExist());
        mvc.perform(get("/api/v1/courses/" + courseId).header(AUTH, bearer(s1)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.memberRole").value("STUDENT"))
                .andExpect(jsonPath("$.joinedAt").value(joined1))
                .andExpect(jsonPath("$.memberCount").doesNotExist())
                .andExpect(jsonPath("$.materialCount").doesNotExist())
                .andExpect(jsonPath("$.publishedMaterialCount").doesNotExist());
        mvc.perform(get("/api/v1/courses/" + courseId).header(AUTH, bearer(teacher)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.memberCount").value(1));

        // C8 access gates + paged, sorted roster and keyword filter.
        mvc.perform(get(membersPath(courseId)).header(AUTH, bearer(s1)))
                .andExpect(status().isForbidden());
        mvc.perform(get(membersPath(courseId)).header(AUTH, bearer(otherTeacher)))
                .andExpect(status().isNotFound());
        mvc.perform(get(membersPath(courseId)).header(AUTH, bearer(teacher)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.items[0].userId").value(s1.id()))
                .andExpect(jsonPath("$.items[0].username").value("stu_alpha"))
                .andExpect(jsonPath("$.items[0].displayName").value("学生甲"))
                .andExpect(jsonPath("$.items[0].status").value("ACTIVE"))
                .andExpect(jsonPath("$.items[0].joinedAt").value(joined1));

        Thread.sleep(8);
        mvc.perform(post("/api/v1/course-invitations/redeem").header(AUTH, bearer(s2))
                        .header(IK, key()).contentType(JSON).content("{\"code\":\"" + code2 + "\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.alreadyMember").value(false));
        Thread.sleep(8);
        String joined2 = jdbc.queryForObject(
                "SELECT joined_at FROM course_member WHERE course_id=? AND user_id=?", String.class, courseId, s2.id());
        mvc.perform(get(membersPath(courseId)).header(AUTH, bearer(teacher)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(2))
                .andExpect(jsonPath("$.items[0].userId").value(s1.id()))
                .andExpect(jsonPath("$.items[1].userId").value(s2.id()))
                .andExpect(jsonPath("$.items[1].joinedAt").value(joined2));
        mvc.perform(get(membersPath(courseId)).header(AUTH, bearer(teacher)).param("keyword", "ALPHA"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.items[0].userId").value(s1.id()));
        mvc.perform(get(membersPath(courseId)).header(AUTH, bearer(teacher)).param("keyword", "学生乙"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.items[0].userId").value(s2.id()));
        mvc.perform(get(membersPath(courseId)).header(AUTH, bearer(teacher)).param("keyword", "%"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(0));
        mvc.perform(get(membersPath(courseId)).header(AUTH, bearer(teacher))
                        .param("page", "2").param("pageSize", "1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(2))
                .andExpect(jsonPath("$.totalPages").value(2))
                .andExpect(jsonPath("$.items[0].userId").value(s2.id()));
        mvc.perform(get(membersPath(courseId)).header(AUTH, bearer(teacher))
                        .param("page", "3").param("pageSize", "1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items").isEmpty())
                .andExpect(jsonPath("$.total").value(2));
        mvc.perform(get(membersPath(courseId)).header(AUTH, bearer(teacher)).param("pageSize", "101"))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));

        // C9 confirmation header first, then resource/role/business checks.
        mvc.perform(delete(memberPath(courseId, s2.id())).header(AUTH, bearer(teacher)).header(IK, key()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("CONFIRMATION_REQUIRED"));
        mvc.perform(delete(memberPath(courseId, s2.id())).header(AUTH, bearer(teacher)).header(IK, key())
                        .header(CONFIRM, s1.id()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("CONFIRMATION_REQUIRED"));
        mvc.perform(delete(memberPath(courseId, teacher.id())).header(AUTH, bearer(s1)).header(IK, key())
                        .header(CONFIRM, teacher.id()))
                .andExpect(status().isForbidden());
        mvc.perform(delete(memberPath(courseId, teacher.id())).header(AUTH, bearer(teacher)).header(IK, key())
                        .header(CONFIRM, teacher.id()))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("CANNOT_REMOVE_COURSE_TEACHER"));
        String ghost = Ids.newId();
        mvc.perform(delete(memberPath(courseId, ghost)).header(AUTH, bearer(teacher)).header(IK, key())
                        .header(CONFIRM, ghost))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("COURSE_MEMBER_NOT_FOUND"));

        // A QA session of the removed student is deliberately left untouched (QA owns access checks).
        String qaSessionId = Ids.newId();
        String now = Times.now();
        jdbc.update("INSERT INTO qa_session (id,user_id,course_id,title,title_source,knowledge_base_ids,turn_count,"
                        + "status,row_version,created_at,updated_at) VALUES (?,?,?,?, 'AUTO','[]',0,'ACTIVE',0,?,?)",
                qaSessionId, s2.id(), courseId, "历史会话", now, now);

        String deleteKey = key();
        mvc.perform(delete(memberPath(courseId, s2.id())).header(AUTH, bearer(teacher)).header(IK, deleteKey)
                        .header(CONFIRM, s2.id()))
                .andExpect(status().isNoContent())
                .andExpect(header().doesNotExist("Content-Type"));
        Map<String, Object> removedRow = jdbc.queryForMap(
                "SELECT * FROM course_member WHERE course_id=? AND user_id=?", courseId, s2.id());
        assertEquals("REMOVED", removedRow.get("status"));
        assertEquals(teacher.id(), removedRow.get("removed_by"));
        assertNotNull(removedRow.get("removed_at"));
        assertEquals("ACTIVE", jdbc.queryForObject(
                "SELECT status FROM qa_session WHERE id=?", String.class, qaSessionId));
        assertEquals(1, count("SELECT COUNT(*) FROM audit_event WHERE action='MEMBER_REMOVED' AND course_id=? "
                + "AND audience='COURSE' AND result='SUCCESS'", courseId));

        // Same-key replay -> 204 even though the member is already gone; new key -> 404.
        mvc.perform(delete(memberPath(courseId, s2.id())).header(AUTH, bearer(teacher)).header(IK, deleteKey)
                        .header(CONFIRM, s2.id()))
                .andExpect(status().isNoContent())
                .andExpect(header().string("Idempotency-Replayed", "true"));
        mvc.perform(delete(memberPath(courseId, s2.id())).header(AUTH, bearer(teacher)).header(IK, key())
                        .header(CONFIRM, s2.id()))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("COURSE_MEMBER_NOT_FOUND"));

        // The removed student immediately loses access everywhere and disappears from C8.
        mvc.perform(get("/api/v1/courses/" + courseId).header(AUTH, bearer(s2)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("RESOURCE_NOT_FOUND"));
        mvc.perform(get("/api/v1/courses").header(AUTH, bearer(s2)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(0));
        mvc.perform(get(membersPath(courseId)).header(AUTH, bearer(teacher)))
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.items[0].userId").value(s1.id()));

        // C7 restores the SAME member row after removal: 200, alreadyMember=false, history preserved.
        MvcResult restored = mvc.perform(post("/api/v1/course-invitations/redeem").header(AUTH, bearer(s2))
                        .header(IK, key()).contentType(JSON).content("{\"code\":\"" + code2 + "\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.alreadyMember").value(false))
                .andExpect(jsonPath("$.course.id").value(courseId))
                .andExpect(jsonPath("$.course.memberRole").value("STUDENT"))
                .andReturn();
        String rejoinedAt = json(restored).get("membership").get("joinedAt").asText();
        Map<String, Object> restoredRow = jdbc.queryForMap(
                "SELECT * FROM course_member WHERE course_id=? AND user_id=?", courseId, s2.id());
        assertEquals(removedRow.get("id"), restoredRow.get("id"));
        assertEquals("ACTIVE", restoredRow.get("status"));
        assertEquals(rejoinedAt, restoredRow.get("joined_at"));
        assertTrue(restoredRow.get("removed_at") == null);
        assertTrue(restoredRow.get("removed_by") == null);
        assertEquals(1, count("SELECT COUNT(*) FROM course_member WHERE course_id=? AND user_id=?", courseId, s2.id()));
        mvc.perform(get("/api/v1/courses/" + courseId).header(AUTH, bearer(s2)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.memberRole").value("STUDENT"));
        mvc.perform(get("/api/v1/courses").header(AUTH, bearer(s2)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(1));
        mvc.perform(get(membersPath(courseId)).header(AUTH, bearer(teacher)))
                .andExpect(jsonPath("$.total").value(2))
                .andExpect(jsonPath("$.items[0].userId").value(s1.id()))
                .andExpect(jsonPath("$.items[1].userId").value(s2.id()));
        assertEquals("ACTIVE", jdbc.queryForObject(
                "SELECT status FROM qa_session WHERE id=?", String.class, qaSessionId));
        assertEquals(4, count("SELECT COUNT(*) FROM audit_event WHERE action='INVITE_REDEEMED' AND course_id=? "
                + "AND audience='COURSE' AND result='SUCCESS'", courseId));
    }

    // ------------------------------------------------------------------ disabled course

    @Test
    void disabledCourseRules() throws Exception {
        User teacher = seedUser("teacher_dis", "周老师", "TEACHER");
        User member = seedUser("stu_member", "成员学生", "STUDENT");
        User outsider = seedUser("stu_out", "旁听学生", "STUDENT");
        String courseId = createCourse(teacher, "编译原理");

        String activeCode = generateAndCaptureCode(teacher, courseId);

        mvc.perform(post("/api/v1/course-invitations/redeem").header(AUTH, bearer(member))
                        .header(IK, key()).contentType(JSON).content("{\"code\":\"" + activeCode + "\"}"))
                .andExpect(status().isCreated());
        String kbId = Ids.newId();
        String now = Times.now();
        jdbc.update("INSERT INTO knowledge_base (id,course_id,name,description,created_by,created_at,updated_at) "
                + "VALUES (?,?,?,?,?,?,?)", kbId, courseId, "旧知识库", "", teacher.id(), now, now);

        jdbc.update("UPDATE course SET status='DISABLED', disabled_at=? WHERE id=?", now, courseId);

        // C1 still lists the course with its DISABLED status (teacher counters kept, student view minimal).
        mvc.perform(get("/api/v1/courses").header(AUTH, bearer(teacher)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.items[0].status").value("DISABLED"))
                .andExpect(jsonPath("$.items[0].memberCount").value(1));
        mvc.perform(get("/api/v1/courses").header(AUTH, bearer(member)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.items[0].status").value("DISABLED"))
                .andExpect(jsonPath("$.items[0].memberRole").value("STUDENT"))
                .andExpect(jsonPath("$.items[0].memberCount").doesNotExist());

        // C3 still 200 for valid members; non-member remains 404.
        mvc.perform(get("/api/v1/courses/" + courseId).header(AUTH, bearer(teacher)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("DISABLED"))
                .andExpect(jsonPath("$.knowledgeBaseCount").value(1));
        mvc.perform(get("/api/v1/courses/" + courseId).header(AUTH, bearer(member)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("DISABLED"))
                .andExpect(jsonPath("$.memberCount").doesNotExist());
        mvc.perform(get("/api/v1/courses/" + courseId).header(AUTH, bearer(outsider)))
                .andExpect(status().isNotFound());

        // C4-C9 / D1-D4 are blocked with COURSE_DISABLED for valid members.
        mvc.perform(patch("/api/v1/courses/" + courseId).header(AUTH, bearer(teacher)).header(IK, key())
                        .contentType(JSON).content("{\"name\":\"nope\"}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("COURSE_DISABLED"));
        mvc.perform(get(invitePath(courseId)).header(AUTH, bearer(teacher)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("COURSE_DISABLED"));
        mvc.perform(post(invitePath(courseId)).header(AUTH, bearer(teacher)).header(IK, key()))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("COURSE_DISABLED"));
        mvc.perform(get(membersPath(courseId)).header(AUTH, bearer(teacher)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("COURSE_DISABLED"));
        mvc.perform(delete(memberPath(courseId, member.id())).header(AUTH, bearer(teacher)).header(IK, key())
                        .header(CONFIRM, member.id()))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("COURSE_DISABLED"));
        mvc.perform(get("/api/v1/courses/" + courseId + "/knowledge-bases").header(AUTH, bearer(member)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("COURSE_DISABLED"));
        mvc.perform(post("/api/v1/courses/" + courseId + "/knowledge-bases").header(AUTH, bearer(teacher))
                        .header(IK, key()).contentType(JSON).content("{\"name\":\"new\"}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("COURSE_DISABLED"));
        mvc.perform(patch("/api/v1/knowledge-bases/" + kbId).header(AUTH, bearer(teacher)).header(IK, key())
                        .contentType(JSON).content("{\"name\":\"renamed\"}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("COURSE_DISABLED"));
        mvc.perform(delete("/api/v1/knowledge-bases/" + kbId).header(AUTH, bearer(teacher)).header(IK, key())
                        .header(CONFIRM, kbId))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("COURSE_DISABLED"));

        // C7 keeps the anti-enumeration 422 INVITE_CODE_INVALID while the course is disabled.
        mvc.perform(post("/api/v1/course-invitations/redeem").header(AUTH, bearer(outsider))
                        .header(IK, key()).contentType(JSON).content("{\"code\":\"" + activeCode + "\"}"))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("INVITE_CODE_INVALID"));
        assertEquals(0, count("SELECT COUNT(*) FROM course_member WHERE course_id=? AND user_id=?",
                courseId, outsider.id()));

        // Re-enabling restores access and the invite code was never revoked by the disable.
        jdbc.update("UPDATE course SET status='ACTIVE', disabled_at=NULL WHERE id=?", courseId);
        mvc.perform(get("/api/v1/courses/" + courseId + "/knowledge-bases").header(AUTH, bearer(member)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].id").value(kbId));
        mvc.perform(post("/api/v1/course-invitations/redeem").header(AUTH, bearer(outsider))
                        .header(IK, key()).contentType(JSON).content("{\"code\":\"" + activeCode + "\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.alreadyMember").value(false));
        mvc.perform(get("/api/v1/courses").header(AUTH, bearer(outsider)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(1));
    }

    // ------------------------------------------------------------------ D1-D4

    @Test
    void knowledgeBaseLifecycleRoleCountsAndConfirmDelete() throws Exception {
        User teacher = seedUser("teacher_kb", "吴老师", "TEACHER");
        User otherTeacher = seedUser("teacher_kb2", "郑老师", "TEACHER");
        User student = seedUser("stu_kb", "知识库学生", "STUDENT");
        String courseId = createCourse(teacher, "数据结构");
        seedMember(courseId, student.id(), "STUDENT", "ACTIVE", Times.now());

        // D1 empty; access gates.
        mvc.perform(get(kbPath(courseId)).header(AUTH, bearer(student)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items").isEmpty());
        mvc.perform(get(kbPath(courseId)).header(AUTH, bearer(otherTeacher)))
                .andExpect(status().isNotFound());
        mvc.perform(get(kbPath(courseId)).header(AUTH, bearer(teacher)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items").isEmpty());

        // D2 permissions/validation.
        mvc.perform(post(kbPath(courseId)).header(AUTH, bearer(student)).header(IK, key())
                        .contentType(JSON).content("{\"name\":\"x\"}"))
                .andExpect(status().isForbidden());
        mvc.perform(post(kbPath(courseId)).header(AUTH, bearer(otherTeacher)).header(IK, key())
                        .contentType(JSON).content("{\"name\":\"x\"}"))
                .andExpect(status().isNotFound());
        mvc.perform(post(kbPath(courseId)).header(AUTH, bearer(teacher)).header(IK, key())
                        .contentType(JSON).content("{\"name\":\"   \"}"))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.details.fields[0].field").value("name"));
        mvc.perform(post(kbPath(courseId)).header(AUTH, bearer(teacher)).header(IK, key())
                        .contentType(JSON).content("{\"name\":\"" + "n".repeat(51) + "\"}"))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.details.fields[0].code").value("TOO_LONG"));

        String createKey1 = key();
        String createBody1 = "{\"name\":\" Data Structures \"}";
        MvcResult created1 = mvc.perform(post(kbPath(courseId)).header(AUTH, bearer(teacher))
                        .header(IK, createKey1).contentType(JSON).content(createBody1))
                .andExpect(status().isCreated())
                .andExpect(header().string("Location", "/api/v1/courses/" + courseId + "/knowledge-bases"))
                .andExpect(jsonPath("$.courseId").value(courseId))
                .andExpect(jsonPath("$.name").value("Data Structures"))
                .andExpect(jsonPath("$.description").value(""))
                .andExpect(jsonPath("$.materialCount").value(0))
                .andExpect(jsonPath("$.publishedMaterialCount").value(0))
                .andReturn();
        String kb1 = json(created1).get("id").asText();
        assertEquals(1, count("SELECT COUNT(*) FROM audit_event WHERE action='KB_CREATED' AND course_id=? "
                + "AND audience='COURSE' AND object_id=?", courseId, kb1));
        // replay returns the same KB with 200, Location retained, no duplicate row.
        mvc.perform(post(kbPath(courseId)).header(AUTH, bearer(teacher)).header(IK, createKey1)
                        .contentType(JSON).content(createBody1))
                .andExpect(status().isOk())
                .andExpect(header().string("Idempotency-Replayed", "true"))
                .andExpect(header().string("Location", "/api/v1/courses/" + courseId + "/knowledge-bases"))
                .andExpect(jsonPath("$.id").value(kb1));
        assertEquals(1, count("SELECT COUNT(*) FROM knowledge_base WHERE course_id=? AND deleted_at IS NULL", courseId));

        // Duplicate active name: trim + case-insensitive -> 409 KB_NAME_CONFLICT.
        mvc.perform(post(kbPath(courseId)).header(AUTH, bearer(teacher)).header(IK, key())
                        .contentType(JSON).content("{\"name\":\"  data structures \"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("KB_NAME_CONFLICT"));
        assertEquals(1, count("SELECT COUNT(*) FROM knowledge_base WHERE course_id=? AND deleted_at IS NULL", courseId));

        Thread.sleep(8);
        MvcResult created2 = mvc.perform(post(kbPath(courseId)).header(AUTH, bearer(teacher)).header(IK, key())
                        .contentType(JSON).content("{\"name\":\"Algorithms\",\"description\":\"算法与复杂度\\n第二行\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.name").value("Algorithms"))
                .andExpect(jsonPath("$.description").value("算法与复杂度\n第二行"))
                .andReturn();
        String kb2 = json(created2).get("id").asText();
        assertNotEquals(kb1, kb2);

        // Teacher D1: createdAt ASC, id ASC.
        mvc.perform(get(kbPath(courseId)).header(AUTH, bearer(teacher)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(2))
                .andExpect(jsonPath("$.items[0].id").value(kb1))
                .andExpect(jsonPath("$.items[1].id").value(kb2))
                .andExpect(jsonPath("$.items[0].materialCount").value(0))
                .andExpect(jsonPath("$.items[0].publishedMaterialCount").value(0));

        // Seed materials in kb1: UNPUBLISHED, PUBLISHED+effective, WITHDRAWN, DELETED tombstone,
        // and a PUBLISHED row without an effective version. Only the first three are "live";
        // only PUBLISHED+effective counts as published.
        String mUnpublished = seedMaterial(courseId, kb1, "UNPUBLISHED", null, null);
        String mPublished = seedMaterial(courseId, kb1, "PUBLISHED", Ids.newId(), null);
        String mWithdrawn = seedMaterial(courseId, kb1, "WITHDRAWN", Ids.newId(), null);
        String mDeleted = seedMaterial(courseId, kb1, "DELETED", Ids.newId(), Times.now());
        String mPublishedNoEffective = seedMaterial(courseId, kb1, "PUBLISHED", null, null);
        assertNotNull(mUnpublished);
        assertNotNull(mPublished);
        assertNotNull(mWithdrawn);
        assertNotNull(mDeleted);
        assertNotNull(mPublishedNoEffective);

        // Teacher sees 4 live materials and 1 published; student sees both counters as 1.
        mvc.perform(get(kbPath(courseId)).header(AUTH, bearer(teacher)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].id").value(kb1))
                .andExpect(jsonPath("$.items[0].materialCount").value(4))
                .andExpect(jsonPath("$.items[0].publishedMaterialCount").value(1))
                .andExpect(jsonPath("$.items[1].materialCount").value(0))
                .andExpect(jsonPath("$.items[1].publishedMaterialCount").value(0));
        mvc.perform(get(kbPath(courseId)).header(AUTH, bearer(student)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].id").value(kb1))
                .andExpect(jsonPath("$.items[0].materialCount").value(1))
                .andExpect(jsonPath("$.items[0].publishedMaterialCount").value(1))
                .andExpect(jsonPath("$.items[1].materialCount").value(0))
                .andExpect(jsonPath("$.items[1].publishedMaterialCount").value(0));

        // C3 teacher counts reflect the seeded materials/knowledge bases; student still gets none.
        mvc.perform(get("/api/v1/courses/" + courseId).header(AUTH, bearer(teacher)))
                .andExpect(jsonPath("$.knowledgeBaseCount").value(2))
                .andExpect(jsonPath("$.materialCount").value(4))
                .andExpect(jsonPath("$.publishedMaterialCount").value(1))
                .andExpect(jsonPath("$.memberCount").value(1));
        mvc.perform(get("/api/v1/courses/" + courseId).header(AUTH, bearer(student)))
                .andExpect(jsonPath("$.knowledgeBaseCount").doesNotExist())
                .andExpect(jsonPath("$.materialCount").doesNotExist());

        // D3 permissions: student 403, other teacher 404, unknown/malformed -> 404 KB_NOT_FOUND.
        mvc.perform(patch("/api/v1/knowledge-bases/" + kb2).header(AUTH, bearer(student)).header(IK, key())
                        .contentType(JSON).content("{\"name\":\"hack\"}"))
                .andExpect(status().isForbidden());
        mvc.perform(patch("/api/v1/knowledge-bases/" + kb2).header(AUTH, bearer(otherTeacher)).header(IK, key())
                        .contentType(JSON).content("{\"name\":\"hack\"}"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("RESOURCE_NOT_FOUND"));
        mvc.perform(patch("/api/v1/knowledge-bases/" + Ids.newId()).header(AUTH, bearer(teacher)).header(IK, key())
                        .contentType(JSON).content("{\"name\":\"x\"}"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("KB_NOT_FOUND"));
        mvc.perform(patch("/api/v1/knowledge-bases/not-a-uuid").header(AUTH, bearer(teacher)).header(IK, key())
                        .contentType(JSON).content("{\"name\":\"x\"}"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("KB_NOT_FOUND"));

        // D3 validation/conflict/update/replay.
        mvc.perform(patch("/api/v1/knowledge-bases/" + kb2).header(AUTH, bearer(teacher)).header(IK, key())
                        .contentType(JSON).content("{}"))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
        mvc.perform(patch("/api/v1/knowledge-bases/" + kb2).header(AUTH, bearer(teacher)).header(IK, key())
                        .contentType(JSON).content("{\"name\":null}"))
                .andExpect(status().isUnprocessableEntity());
        mvc.perform(patch("/api/v1/knowledge-bases/" + kb2).header(AUTH, bearer(teacher)).header(IK, key())
                        .contentType(JSON).content("{\"name\":\" data structures \"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("KB_NAME_CONFLICT"));
        String kbUpdateKey = key();
        mvc.perform(patch("/api/v1/knowledge-bases/" + kb2).header(AUTH, bearer(teacher)).header(IK, kbUpdateKey)
                        .contentType(JSON).content("{\"description\":\"更新说明\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(kb2))
                .andExpect(jsonPath("$.name").value("Algorithms"))
                .andExpect(jsonPath("$.description").value("更新说明"))
                .andExpect(jsonPath("$.materialCount").value(0))
                .andExpect(jsonPath("$.publishedMaterialCount").value(0));
        mvc.perform(patch("/api/v1/knowledge-bases/" + kb2).header(AUTH, bearer(teacher)).header(IK, kbUpdateKey)
                        .contentType(JSON).content("{\"description\":\"更新说明\"}"))
                .andExpect(status().isOk())
                .andExpect(header().string("Idempotency-Replayed", "true"))
                .andExpect(jsonPath("$.id").value(kb2));
        assertEquals(1, count("SELECT COUNT(*) FROM audit_event WHERE action='KB_UPDATED' AND course_id=? "
                + "AND audience='COURSE' AND object_id=?", courseId, kb2));
        mvc.perform(patch("/api/v1/knowledge-bases/" + kb2).header(AUTH, bearer(teacher)).header(IK, key())
                        .contentType(JSON).content("{\"name\":\"Algorithms II\",\"description\":\"desc\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.name").value("Algorithms II"))
                .andExpect(jsonPath("$.description").value("desc"));

        // D4 confirmation header is checked before resource/role/emptiness.
        mvc.perform(delete("/api/v1/knowledge-bases/" + kb1).header(AUTH, bearer(teacher)).header(IK, key()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("CONFIRMATION_REQUIRED"));
        mvc.perform(delete("/api/v1/knowledge-bases/" + kb1).header(AUTH, bearer(teacher)).header(IK, key())
                        .header(CONFIRM, kb2))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("CONFIRMATION_REQUIRED"));
        mvc.perform(delete("/api/v1/knowledge-bases/" + kb1).header(AUTH, bearer(student)).header(IK, key())
                        .header(CONFIRM, kb1))
                .andExpect(status().isForbidden());
        mvc.perform(delete("/api/v1/knowledge-bases/" + kb1).header(AUTH, bearer(otherTeacher)).header(IK, key())
                        .header(CONFIRM, kb1))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("RESOURCE_NOT_FOUND"));
        mvc.perform(delete("/api/v1/knowledge-bases/" + kb1).header(AUTH, bearer(teacher)).header(IK, key())
                        .header(CONFIRM, kb1))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("KB_NOT_EMPTY"));

        // Remove every material except the DELETED tombstone: then the KB is empty for D4.
        jdbc.update("DELETE FROM material WHERE kb_id=? AND id<>?", kb1, mDeleted);
        assertEquals(1, count("SELECT COUNT(*) FROM material WHERE kb_id=?", kb1));

        String kbDeleteKey = key();
        mvc.perform(delete("/api/v1/knowledge-bases/" + kb1).header(AUTH, bearer(teacher)).header(IK, kbDeleteKey)
                        .header(CONFIRM, kb1))
                .andExpect(status().isNoContent())
                .andExpect(header().doesNotExist("Content-Type"));
        assertNotNull(jdbc.queryForObject("SELECT deleted_at FROM knowledge_base WHERE id=?", String.class, kb1));
        assertEquals(1, count("SELECT COUNT(*) FROM material WHERE kb_id=? AND status='DELETED'", kb1));
        assertEquals(1, count("SELECT COUNT(*) FROM audit_event WHERE action='KB_DELETED' AND course_id=? "
                + "AND audience='COURSE' AND object_id=?", courseId, kb1));

        // Replay -> 204; new key -> 404 KB_NOT_FOUND; D1 no longer lists it; D3 cannot update it.
        mvc.perform(delete("/api/v1/knowledge-bases/" + kb1).header(AUTH, bearer(teacher)).header(IK, kbDeleteKey)
                        .header(CONFIRM, kb1))
                .andExpect(status().isNoContent())
                .andExpect(header().string("Idempotency-Replayed", "true"));
        mvc.perform(delete("/api/v1/knowledge-bases/" + kb1).header(AUTH, bearer(teacher)).header(IK, key())
                        .header(CONFIRM, kb1))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("KB_NOT_FOUND"));
        mvc.perform(patch("/api/v1/knowledge-bases/" + kb1).header(AUTH, bearer(teacher)).header(IK, key())
                        .contentType(JSON).content("{\"name\":\"ghost\"}"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("KB_NOT_FOUND"));
        mvc.perform(get(kbPath(courseId)).header(AUTH, bearer(teacher)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.items[0].id").value(kb2));
        // A deleted KB's name may be reused in the same course.
        mvc.perform(post(kbPath(courseId)).header(AUTH, bearer(teacher)).header(IK, key())
                        .contentType(JSON).content("{\"name\":\"data structures\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.name").value("data structures"));
        mvc.perform(get("/api/v1/courses/" + courseId).header(AUTH, bearer(teacher)))
                .andExpect(jsonPath("$.knowledgeBaseCount").value(2));
    }

    // ------------------------------------------------------------------ rate limits

    @Test
    void concurrentInviteRotationAndRedemptionAreSerialized() throws Exception {
        User teacher = seedUser("teacher_conc", "并发老师", "TEACHER");
        User student = seedUser("stu_conc", "并发学生", "STUDENT");
        String courseId = createCourse(teacher, "并发课程");
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            // Two concurrent rotations with different idempotency keys must serialize on the
            // course row: both succeed, exactly one leaves an ACTIVE invite, and the other one
            // is REVOKED and points at the winner.
            CountDownLatch rotateStart = new CountDownLatch(1);
            Callable<MvcResult> rotate = () -> {
                rotateStart.await();
                return mvc.perform(post(invitePath(courseId)).header(AUTH, bearer(teacher)).header(IK, key()))
                        .andReturn();
            };
            Future<MvcResult> r1f = pool.submit(rotate);
            Future<MvcResult> r2f = pool.submit(rotate);
            rotateStart.countDown();
            MvcResult r1 = r1f.get(30, TimeUnit.SECONDS);
            MvcResult r2 = r2f.get(30, TimeUnit.SECONDS);
            assertEquals(201, r1.getResponse().getStatus(), r1.getResponse().getContentAsString(StandardCharsets.UTF_8));
            assertEquals(201, r2.getResponse().getStatus(), r2.getResponse().getContentAsString(StandardCharsets.UTF_8));
            JsonNode j1 = json(r1);
            JsonNode j2 = json(r2);
            boolean reset1 = j1.get("reset").asBoolean();
            boolean reset2 = j2.get("reset").asBoolean();
            assertNotEquals(reset1, reset2, "exactly one of two serialized rotations replaced an old code");

            String norm1 = j1.get("code").asText().replace("-", "");
            String norm2 = j2.get("code").asText().replace("-", "");
            assertEquals(2, count("SELECT COUNT(*) FROM course_invite WHERE course_id=?", courseId));
            assertEquals(1, count("SELECT COUNT(*) FROM course_invite WHERE course_id=? AND status='ACTIVE'", courseId));
            Map<String, Object> active = jdbc.queryForMap(
                    "SELECT * FROM course_invite WHERE course_id=? AND status='ACTIVE'", courseId);
            Map<String, Object> revoked = jdbc.queryForMap(
                    "SELECT * FROM course_invite WHERE course_id=? AND status='REVOKED'", courseId);
            String activeHash = (String) active.get("code_hash");
            String winningNorm = activeHash.equals(Crypto.hmacSha256Hex(HMAC_SECRET, norm1)) ? norm1 : norm2;
            assertEquals(Crypto.hmacSha256Hex(HMAC_SECRET, winningNorm), activeHash,
                    "the ACTIVE row must correspond to one of the returned plaintext codes");
            assertEquals(active.get("id"), revoked.get("revoked_by_invite_id"));
            assertEquals(teacher.id(), revoked.get("revoked_by"));

            // Two concurrent redemptions of the winning code by the same student: one creates
            // the membership (201), the other observes it (200 alreadyMember=true), and only
            // one row exists.
            String activeCode = (winningNorm.equals(norm1) ? j1 : j2).get("code").asText();
            String redeemBody = Json.write(Map.of("code", activeCode));
            CountDownLatch redeemStart = new CountDownLatch(1);
            Callable<MvcResult> redeem = () -> {
                redeemStart.await();
                return mvc.perform(post("/api/v1/course-invitations/redeem").header(AUTH, bearer(student))
                                .header(IK, key()).contentType(JSON).content(redeemBody))
                        .andReturn();
            };
            Future<MvcResult> d1f = pool.submit(redeem);
            Future<MvcResult> d2f = pool.submit(redeem);
            redeemStart.countDown();
            MvcResult d1 = d1f.get(30, TimeUnit.SECONDS);
            MvcResult d2 = d2f.get(30, TimeUnit.SECONDS);
            int s1Status = d1.getResponse().getStatus();
            int s2Status = d2.getResponse().getStatus();
            assertTrue((s1Status == 201 && s2Status == 200) || (s1Status == 200 && s2Status == 201),
                    "concurrent redeem must produce one 201 and one 200, got " + s1Status + "/" + s2Status);
            JsonNode d1Body = json(d1);
            JsonNode d2Body = json(d2);
            assertEquals("201".equals(String.valueOf(s1Status)), !d1Body.get("alreadyMember").asBoolean());
            assertEquals("201".equals(String.valueOf(s2Status)), !d2Body.get("alreadyMember").asBoolean());
            assertEquals(1, count("SELECT COUNT(*) FROM course_member WHERE course_id=? AND user_id=?",
                    courseId, student.id()));
            // Both serialized successful redemptions are audited (one new member, one already-member).
            assertEquals(2, count("SELECT COUNT(*) FROM audit_event WHERE action='INVITE_REDEEMED' AND course_id=?",
                    courseId));
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void inviteRateLimits() throws Exception {
        // C7: 10 attempts/hour/user; the 11th is 429 with Retry-After.
        User teacher = seedUser("teacher_rl", "限流老师", "TEACHER");
        User student = seedUser("stu_rl", "限流学生", "STUDENT");
        String courseId = createCourse(teacher, "限流课程");
        for (int i = 0; i < 10; i++) {
            mvc.perform(post("/api/v1/course-invitations/redeem").header(AUTH, bearer(student))
                            .header(IK, key()).contentType(JSON).content("{\"code\":\"ABCD-EFGH-JK2M\"}"))
                    .andExpect(status().isUnprocessableEntity())
                    .andExpect(jsonPath("$.code").value("INVITE_CODE_INVALID"));
        }
        mvc.perform(post("/api/v1/course-invitations/redeem").header(AUTH, bearer(student))
                        .header(IK, key()).contentType(JSON).content("{\"code\":\"ABCD-EFGH-JK2M\"}"))
                .andExpect(status().isTooManyRequests())
                .andExpect(header().exists("Retry-After"))
                .andExpect(jsonPath("$.code").value("RATE_LIMITED"));

        // C6: 10 rotations/hour/course; the 11th is 429 and must not revoke the previous code.
        String lastCode = null;
        for (int i = 0; i < 10; i++) {
            MvcResult r = mvc.perform(post(invitePath(courseId)).header(AUTH, bearer(teacher)).header(IK, key()))
                    .andExpect(status().isCreated())
                    .andReturn();
            lastCode = json(r).get("code").asText();
        }
        mvc.perform(post(invitePath(courseId)).header(AUTH, bearer(teacher)).header(IK, key()))
                .andExpect(status().isTooManyRequests())
                .andExpect(header().exists("Retry-After"))
                .andExpect(jsonPath("$.code").value("RATE_LIMITED"));
        assertEquals(1, count("SELECT COUNT(*) FROM course_invite WHERE course_id=? AND status='ACTIVE'", courseId));
        String lastNorm = lastCode.replace("-", "");
        assertEquals(Crypto.hmacSha256Hex(HMAC_SECRET, lastNorm), jdbc.queryForObject(
                "SELECT code_hash FROM course_invite WHERE course_id=? AND status='ACTIVE'", String.class, courseId));
        mvc.perform(get(invitePath(courseId)).header(AUTH, bearer(teacher)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.last4").value(lastNorm.substring(8)));
    }

    // ------------------------------------------------------------------ helpers

    private static String key() {
        return Ids.newId();
    }

    private static String bearer(User user) {
        return "Bearer " + user.token();
    }

    private static String invitePath(String courseId) {
        return "/api/v1/courses/" + courseId + "/invite-code";
    }

    private static String membersPath(String courseId) {
        return "/api/v1/courses/" + courseId + "/members";
    }

    private static String memberPath(String courseId, String userId) {
        return "/api/v1/courses/" + courseId + "/members/" + userId;
    }

    private static String kbPath(String courseId) {
        return "/api/v1/courses/" + courseId + "/knowledge-bases";
    }

    private static JsonNode json(MvcResult result) throws Exception {
        return Json.mapper().readTree(result.getResponse().getContentAsString(StandardCharsets.UTF_8));
    }

    private User seedUser(String username, String displayName, String role) {
        String id = Ids.newId();
        String now = Times.now();
        jdbc.update("INSERT INTO app_user (id, username, username_normalized, display_name, password_hash, "
                        + "platform_role, status, auth_version, must_change_password, created_at, updated_at) "
                        + "VALUES (?, ?, ?, ?, 'not-a-real-hash', ?, 'ACTIVE', 0, 0, ?, ?)",
                id, username, username.toLowerCase(Locale.ROOT), displayName, role, now, now);
        String sessionId = Ids.newId();
        jdbc.update("INSERT INTO auth_session (id, user_id, family_id, status, refresh_expires_at, created_at, updated_at) "
                        + "VALUES (?, ?, ?, 'ACTIVE', ?, ?, ?)",
                sessionId, id, Ids.newId(), Times.format(Instant.now().plusSeconds(86_400)), now, now);
        String token = jwt.issueAccessToken(id, sessionId, 0, Instant.now());
        return new User(id, username, displayName, role, token);
    }

    private String createCourse(User teacher, String name) throws Exception {
        MvcResult result = mvc.perform(post("/api/v1/courses").header(AUTH, bearer(teacher)).header(IK, key())
                        .contentType(JSON).content(Json.write(Map.of("name", name))))
                .andExpect(status().isCreated())
                .andReturn();
        return json(result).get("id").asText();
    }

    private String generateAndCaptureCode(User teacher, String courseId) throws Exception {
        MvcResult result = mvc.perform(post(invitePath(courseId)).header(AUTH, bearer(teacher)).header(IK, key()))
                .andExpect(status().isCreated())
                .andReturn();
        return json(result).get("code").asText();
    }

    private void seedMember(String courseId, String userId, String role, String status, String joinedAt) {
        String now = Times.now();
        jdbc.update("INSERT INTO course_member (id, course_id, user_id, member_role, status, joined_at, created_at, updated_at) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
                Ids.newId(), courseId, userId, role, status, joinedAt, now, now);
    }

    private String seedMaterial(String courseId, String kbId, String status, String effectiveVersionId, String deletedAt) {
        String id = Ids.newId();
        String now = Times.now();
        jdbc.update("INSERT INTO material (id, course_id, kb_id, title, status, effective_version_id, row_version, "
                        + "deleted_at, created_at, updated_at) VALUES (?, ?, ?, ?, ?, ?, 0, ?, ?, ?)",
                id, courseId, kbId, "资料-" + id.substring(0, 8), status, effectiveVersionId, deletedAt, now, now);
        return id;
    }

    private int count(String sql, Object... args) {
        Integer n = jdbc.queryForObject(sql, Integer.class, args);
        return n == null ? 0 : n;
    }
}
