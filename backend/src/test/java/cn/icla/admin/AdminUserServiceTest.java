package cn.icla.admin;

import cn.icla.admin.AdminDtos.AdminUserDetail;
import cn.icla.admin.AdminDtos.AdminUserSummary;
import cn.icla.admin.AdminDtos.CourseRelation;
import cn.icla.admin.AdminDtos.TemporaryPasswordResult;
import cn.icla.common.ApiException;
import cn.icla.common.Db;
import cn.icla.common.Json;
import cn.icla.common.PageResult;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * H2-backed service tests for B1-B5 (accounts). No seed data or other team modules are used:
 * the schema is migrated with Flyway into a private in-memory database per test.
 */
class AdminUserServiceTest {
    private static final String T = "2026-01-01T00:00:00.000Z";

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

    private void seedDefaultAdmin() {
        h.seedUser(AdminTestSupport.ADMIN_ID, "admin", "平台管理员", "ADMIN", "ACTIVE", 1, false, T, null, null);
    }

    private void seedAdmin2() {
        h.seedUser(AdminTestSupport.ADMIN2_ID, "admin_two", "第二管理员", "ADMIN", "ACTIVE", 1, false, T, null, null);
    }

    private static List<String> ids(List<AdminUserSummary> items) {
        List<String> out = new ArrayList<>();
        for (AdminUserSummary s : items) out.add(s.id());
        return out;
    }

    private static ApiException apiError(int status, String code, Executable call) {
        ApiException ex = assertThrows(ApiException.class, call);
        assertEquals(status, ex.status().value(), "HTTP status for " + code);
        assertEquals(code, ex.code());
        return ex;
    }

    // ================================================================== B1

    @Test
    void b1_listFiltersByRoleStatusKeywordWithStableOrderAndContractCourseCounts() {
        seedDefaultAdmin();
        h.seedUser(AdminTestSupport.TEACHER_ID, "teacher_li", "李老师", "TEACHER", "ACTIVE", 1, false,
                "2026-01-03T00:00:00.000Z", null, null);
        h.seedUser(AdminTestSupport.TEACHER2_ID, "teacher_wang", "王老师", "TEACHER", "ACTIVE", 1, false,
                "2026-01-02T00:00:00.000Z", null, null);
        h.seedUser(AdminTestSupport.STUDENT_ID, "student_zhang", "张同学", "STUDENT", "ACTIVE", 1, false,
                "2026-01-04T00:00:00.000Z", null, null);
        h.seedUser(AdminTestSupport.STUDENT2_ID, "student_chen", "陈同学", "STUDENT", "DISABLED", 2, false,
                "2026-01-05T00:00:00.000Z", "2026-01-06T00:00:00.000Z", AdminTestSupport.ADMIN_ID);

        h.seedCourse(AdminTestSupport.COURSE_ID, "数据库", AdminTestSupport.TEACHER_ID, "ACTIVE",
                "2026-01-01T00:00:00.000Z");
        h.seedCourse(AdminTestSupport.COURSE2_ID, "操作系统", AdminTestSupport.TEACHER_ID, "DISABLED",
                "2026-01-02T00:00:00.000Z");
        h.seedCourse(AdminTestSupport.COURSE3_ID, "算法", AdminTestSupport.TEACHER2_ID, "ACTIVE",
                "2026-01-03T00:00:00.000Z");

        // student_zhang: ACTIVE in c1 & c3, REMOVED in c2 -> courseCount 2.
        h.seedMember("m-1", AdminTestSupport.COURSE_ID, AdminTestSupport.STUDENT_ID, "STUDENT", "ACTIVE",
                "2026-01-07T00:00:00.000Z", null);
        h.seedMember("m-2", AdminTestSupport.COURSE2_ID, AdminTestSupport.STUDENT_ID, "STUDENT", "REMOVED",
                "2026-01-08T00:00:00.000Z", "2026-01-09T00:00:00.000Z");
        h.seedMember("m-3", AdminTestSupport.COURSE3_ID, AdminTestSupport.STUDENT_ID, "STUDENT", "ACTIVE",
                "2026-01-10T00:00:00.000Z", null);
        // student_chen: one ACTIVE membership.
        h.seedMember("m-4", AdminTestSupport.COURSE_ID, AdminTestSupport.STUDENT2_ID, "STUDENT", "ACTIVE",
                "2026-01-11T00:00:00.000Z", null);

        PageResult<AdminUserSummary> all = h.userService.list(Map.of());
        assertEquals(5, all.total());
        assertEquals(1, all.page());
        assertEquals(20, all.pageSize());
        assertEquals(1, all.totalPages());
        assertEquals(List.of(AdminTestSupport.STUDENT2_ID, AdminTestSupport.STUDENT_ID,
                        AdminTestSupport.TEACHER_ID, AdminTestSupport.TEACHER2_ID, AdminTestSupport.ADMIN_ID),
                ids(all.items()), "createdAt DESC, id DESC");

        Map<String, AdminUserSummary> byId = new LinkedHashMap<>();
        for (AdminUserSummary s : all.items()) byId.put(s.id(), s);

        AdminUserSummary student = byId.get(AdminTestSupport.STUDENT_ID);
        assertEquals("student_zhang", student.username());
        assertEquals("张同学", student.displayName());
        assertEquals("STUDENT", student.platformRole());
        assertEquals("ACTIVE", student.status());
        assertFalse(student.mustChangePassword());
        assertNull(student.disabledAt());
        assertNull(student.disabledBy());
        assertEquals(2L, student.courseCount(), "STUDENT = ACTIVE memberships only");
        assertEquals("2026-01-04T00:00:00.000Z", student.createdAt());

        AdminUserSummary disabledStudent = byId.get(AdminTestSupport.STUDENT2_ID);
        assertEquals("DISABLED", disabledStudent.status());
        assertEquals("2026-01-06T00:00:00.000Z", disabledStudent.disabledAt());
        assertEquals(AdminTestSupport.ADMIN_ID, disabledStudent.disabledBy());
        assertEquals(1L, disabledStudent.courseCount());

        assertEquals(2L, byId.get(AdminTestSupport.TEACHER_ID).courseCount(), "TEACHER = created courses");
        assertEquals(1L, byId.get(AdminTestSupport.TEACHER2_ID).courseCount());
        assertEquals(0L, byId.get(AdminTestSupport.ADMIN_ID).courseCount(), "ADMIN = 0");

        // role / status filters
        assertEquals(List.of(AdminTestSupport.TEACHER_ID, AdminTestSupport.TEACHER2_ID),
                ids(h.userService.list(Map.of("role", "TEACHER")).items()));
        assertEquals(List.of(AdminTestSupport.STUDENT2_ID, AdminTestSupport.STUDENT_ID),
                ids(h.userService.list(Map.of("role", "STUDENT")).items()));
        assertEquals(List.of(AdminTestSupport.ADMIN_ID), ids(h.userService.list(Map.of("role", "ADMIN")).items()));
        assertEquals(List.of(AdminTestSupport.STUDENT2_ID),
                ids(h.userService.list(Map.of("status", "DISABLED")).items()));
        assertEquals(4, h.userService.list(Map.of("status", "ACTIVE")).total());
        assertEquals(List.of(AdminTestSupport.STUDENT2_ID),
                ids(h.userService.list(Map.of("role", "STUDENT", "status", "DISABLED")).items()));

        // keyword matches username (case-insensitive) or displayName, never SQL wildcards
        assertEquals(List.of(AdminTestSupport.TEACHER_ID), ids(h.userService.list(Map.of("keyword", "李")).items()));
        assertEquals(List.of(AdminTestSupport.STUDENT2_ID, AdminTestSupport.STUDENT_ID),
                ids(h.userService.list(Map.of("keyword", "同学")).items()));
        assertEquals(List.of(AdminTestSupport.TEACHER_ID, AdminTestSupport.TEACHER2_ID),
                ids(h.userService.list(Map.of("keyword", "teacher")).items()));
        assertEquals(List.of(AdminTestSupport.TEACHER_ID),
                ids(h.userService.list(Map.of("keyword", "  TEACHER_LI  ")).items()));
        PageResult<AdminUserSummary> none = h.userService.list(Map.of("keyword", "不存在的人"));
        assertEquals(0, none.total());
        assertEquals(0, none.totalPages());
        assertTrue(none.items().isEmpty());

        // paging: page beyond the last page returns an empty slice with true total/totalPages
        PageResult<AdminUserSummary> p2 = h.userService.list(Map.of("page", "2", "pageSize", "2"));
        assertEquals(List.of(AdminTestSupport.TEACHER_ID, AdminTestSupport.TEACHER2_ID), ids(p2.items()));
        assertEquals(5, p2.total());
        assertEquals(3, p2.totalPages());
        assertEquals(2, p2.page());
        assertEquals(2, p2.pageSize());
        assertEquals(List.of(AdminTestSupport.ADMIN_ID),
                ids(h.userService.list(Map.of("page", "3", "pageSize", "2")).items()));
        PageResult<AdminUserSummary> beyond = h.userService.list(Map.of("page", "4", "pageSize", "2"));
        assertTrue(beyond.items().isEmpty());
        assertEquals(5, beyond.total());
        assertEquals(3, beyond.totalPages());

        // invalid filters / paging -> 422 VALIDATION_FAILED
        apiError(422, "VALIDATION_FAILED", () -> h.userService.list(Map.of("role", "OWNER")));
        apiError(422, "VALIDATION_FAILED", () -> h.userService.list(Map.of("status", "disabled")));
        apiError(422, "VALIDATION_FAILED", () -> h.userService.list(Map.of("pageSize", "101")));
        apiError(422, "VALIDATION_FAILED", () -> h.userService.list(Map.of("pageSize", "0")));
        apiError(422, "VALIDATION_FAILED", () -> h.userService.list(Map.of("page", "0")));
        apiError(422, "VALIDATION_FAILED", () -> h.userService.list(Map.of("page", "abc")));
        apiError(422, "VALIDATION_FAILED", () -> h.userService.list(Map.of("keyword", "a".repeat(101))));

        // non-admin is rejected by the service too (second line of defence beside AuthFilter)
        AdminTestSupport.loginAs(AdminTestSupport.STUDENT_ID, "student_zhang", "STUDENT");
        apiError(403, "FORBIDDEN", () -> h.userService.list(Map.of()));
    }

    @Test
    void b1_keywordWildcardsAreMatchedLiterally() {
        seedDefaultAdmin();
        // Usernames deliberately contain neither % nor _ so the keyword can only hit display names.
        h.seedUser(AdminTestSupport.STUDENT_ID, "percentuser", "100%通过指南", "STUDENT", "ACTIVE", 1, false,
                "2026-01-04T00:00:00.000Z", null, null);
        h.seedUser(AdminTestSupport.STUDENT2_ID, "underscoreuser", "100_通过指南", "STUDENT", "ACTIVE", 1, false,
                "2026-01-05T00:00:00.000Z", null, null);

        assertEquals(List.of(AdminTestSupport.STUDENT_ID),
                ids(h.userService.list(Map.of("keyword", "%")).items()), "% must not act as a wildcard");
        assertEquals(List.of(AdminTestSupport.STUDENT2_ID),
                ids(h.userService.list(Map.of("keyword", "_")).items()), "_ must not act as a wildcard");
        assertEquals(List.of(AdminTestSupport.STUDENT2_ID, AdminTestSupport.STUDENT_ID),
                ids(h.userService.list(Map.of("keyword", "100")).items()));
        assertEquals(List.of(AdminTestSupport.STUDENT_ID),
                ids(h.userService.list(Map.of("keyword", "100%")).items()));
    }

    // ================================================================== B2

    @Test
    void b2_createsTeacherWithArgon2idOneTimePasswordAndCleanAudit() {
        seedDefaultAdmin();
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("username", "  New_Teacher  ");
        body.put("displayName", "  新老师  ");
        body.put("role", "TEACHER");
        // Unknown/forbidden fields are ignored; they must not affect the created account.
        body.put("status", "DISABLED");
        body.put("mustChangePassword", false);
        body.put("authVersion", 99);

        TemporaryPasswordResult result = h.userService.createUser(body);
        AdminUserSummary user = result.user();
        String temp = result.temporaryPassword();

        assertNotNull(user.id());
        assertEquals("New_Teacher", user.username(), "trimmed original spelling is kept for display");
        assertEquals("新老师", user.displayName());
        assertEquals("TEACHER", user.platformRole());
        assertEquals("ACTIVE", user.status());
        assertTrue(user.mustChangePassword());
        assertEquals(0L, user.courseCount());
        assertNull(user.disabledAt());
        assertNull(user.disabledBy());
        assertEquals(16, temp.length());
        assertEquals(16, temp.codePointCount(0, temp.length()));
        assertTrue(temp.chars().anyMatch(Character::isLetter));
        assertTrue(temp.chars().anyMatch(c -> c >= '0' && c <= '9'));

        Map<String, Object> row = h.userRow(user.id());
        assertEquals("New_Teacher", Db.str(row, "username"));
        assertEquals("new_teacher", Db.str(row, "username_normalized"));
        assertEquals("新老师", Db.str(row, "display_name"));
        assertEquals("TEACHER", Db.str(row, "platform_role"));
        assertEquals("ACTIVE", Db.str(row, "status"));
        assertEquals(1, Db.integer(row, "auth_version", 0));
        assertEquals(1, Db.integer(row, "must_change_password", 0));
        assertEquals(AdminTestSupport.ADMIN_ID, Db.str(row, "created_by"));
        assertNull(Db.str(row, "disabled_at"));
        assertNull(Db.str(row, "disabled_reason"));
        String hash = Db.str(row, "password_hash");
        assertTrue(hash.startsWith("$argon2id$"), "must store an Argon2id digest");
        assertNotEquals(temp, hash);
        assertTrue(h.passwords.matches(temp, hash));
        assertFalse(h.passwords.matches(temp + "x", hash));

        List<Map<String, Object>> audits = h.auditRows("USER_CREATED");
        assertEquals(1, audits.size());
        Map<String, Object> audit = audits.get(0);
        assertEquals("PLATFORM", Db.str(audit, "audience"));
        assertEquals("SUCCESS", Db.str(audit, "result"));
        assertEquals("USER", Db.str(audit, "object_type"));
        assertEquals(user.id(), Db.str(audit, "object_id"));
        assertEquals(AdminTestSupport.ADMIN_ID, Db.str(audit, "actor_user_id"));
        assertEquals("ADMIN", Db.str(audit, "actor_role"));
        assertEquals("req-admin-test-1", Db.str(audit, "request_id"));
        assertNull(Db.str(audit, "course_id"));
        Map<String, Object> meta = h.metadata(audit);
        assertEquals("TEACHER", meta.get("platformRole"));
        assertEquals("New_Teacher", meta.get("username"));
        assertEquals(Boolean.TRUE, meta.get("mustChangePassword"));
        String metaJson = Db.str(audit, "metadata_json");
        assertFalse(metaJson.contains(temp), "temporary password must never enter audit metadata");
        assertFalse(metaJson.contains("argon2"));
        assertFalse(metaJson.contains("password_hash"));

        // The response body contains the secret once; the stored user object has no hash field.
        String responseJson = Json.write(result);
        assertTrue(responseJson.contains("\"temporaryPassword\":\"" + temp + "\""));
        assertTrue(responseJson.contains("\"user\":"));
        assertFalse(responseJson.contains("passwordHash"));
        assertFalse(responseJson.contains("password_hash"));
        assertFalse(responseJson.contains("argon2"));

        // Username uniqueness is case-insensitive; the conflict is 409 USERNAME_UNAVAILABLE.
        Map<String, Object> duplicate = new LinkedHashMap<>();
        duplicate.put("username", "NEW_TEACHER");
        duplicate.put("displayName", "另一个老师");
        duplicate.put("role", "ADMIN");
        apiError(409, "USERNAME_UNAVAILABLE", () -> h.userService.createUser(duplicate));
        assertEquals(1, h.db.count("SELECT COUNT(*) FROM app_user WHERE username_normalized = 'new_teacher'"));
        assertEquals(1, h.auditCount("USER_CREATED"), "failed creation must not write USER_CREATED");
    }

    @Test
    void b2_roleAndFieldValidationAndAdminCreation() {
        seedDefaultAdmin();
        Map<String, Object> studentRole = new LinkedHashMap<>();
        studentRole.put("username", "new_student");
        studentRole.put("displayName", "新学生");
        studentRole.put("role", "STUDENT");
        apiError(422, "ROLE_NOT_ALLOWED", () -> h.userService.createUser(studentRole));

        for (String badRole : List.of("teacher", "Root", " SUPERADMIN ")) {
            Map<String, Object> m = new LinkedHashMap<>(studentRole);
            m.put("role", badRole);
            apiError(422, "ROLE_NOT_ALLOWED", () -> h.userService.createUser(m));
        }
        // Role is validated before the other fields: a forbidden role alone still yields ROLE_NOT_ALLOWED.
        apiError(422, "ROLE_NOT_ALLOWED", () -> h.userService.createUser(Map.of("role", "STUDENT")));
        assertEquals(0, h.db.count("SELECT COUNT(*) FROM app_user WHERE username_normalized = 'new_student'"));

        Map<String, Object> noRole = new LinkedHashMap<>(studentRole);
        noRole.remove("role");
        ApiException missing = apiError(422, "VALIDATION_FAILED", () -> h.userService.createUser(noRole));
        assertTrue(missing.details().toString().contains("role"));

        Map<String, Object> badUsername = new LinkedHashMap<>(studentRole);
        badUsername.put("role", "TEACHER");
        badUsername.put("username", "ab");
        apiError(422, "VALIDATION_FAILED", () -> h.userService.createUser(badUsername));

        Map<String, Object> badDisplay = new LinkedHashMap<>(studentRole);
        badDisplay.put("role", "ADMIN");
        badDisplay.put("username", "valid_admin");
        badDisplay.put("displayName", "名".repeat(31));
        apiError(422, "VALIDATION_FAILED", () -> h.userService.createUser(badDisplay));

        // An ADMIN account can be created; it starts with no course relations/count.
        Map<String, Object> adminBody = new LinkedHashMap<>();
        adminBody.put("username", "admin_new");
        adminBody.put("displayName", "新管理员");
        adminBody.put("role", "ADMIN");
        TemporaryPasswordResult created = h.userService.createUser(adminBody);
        assertEquals("ADMIN", created.user().platformRole());
        assertEquals(0L, created.user().courseCount());
        assertEquals(1, Db.integer(h.userRow(created.user().id()), "auth_version", 0));
        assertEquals(1, Db.integer(h.userRow(created.user().id()), "must_change_password", 0));
        assertEquals(1, h.auditCount("USER_CREATED"), "only the successful creation is audited");

        AdminTestSupport.loginAs(AdminTestSupport.TEACHER_ID, "teacher_li", "TEACHER");
        apiError(403, "FORBIDDEN", () -> h.userService.createUser(adminBody));
    }

    // ================================================================== B3

    @Test
    void b3_detailReturnsRoleSpecificCourseRelationsAndNoSensitiveFields() {
        seedDefaultAdmin();
        h.seedUser(AdminTestSupport.TEACHER_ID, "teacher_li", "李老师", "TEACHER", "ACTIVE", 1, false,
                "2026-01-02T00:00:00.000Z", null, null);
        h.seedUser(AdminTestSupport.TEACHER2_ID, "teacher_wang", "王老师", "TEACHER", "ACTIVE", 1, false,
                "2026-01-02T00:00:00.000Z", null, null);
        h.seedUser(AdminTestSupport.STUDENT_ID, "student_zhang", "张同学", "STUDENT", "ACTIVE", 1, false,
                "2026-01-02T00:00:00.000Z", null, null);

        h.seedCourse(AdminTestSupport.COURSE_ID, "数据库系统原理", AdminTestSupport.TEACHER_ID, "ACTIVE",
                "2026-01-01T00:00:00.000Z");
        h.seedCourse(AdminTestSupport.COURSE2_ID, "操作系统", AdminTestSupport.TEACHER_ID, "DISABLED",
                "2026-01-02T00:00:00.000Z");
        h.seedCourse(AdminTestSupport.COURSE3_ID, "算法设计", AdminTestSupport.TEACHER2_ID, "ACTIVE",
                "2026-01-03T00:00:00.000Z");
        h.seedMember("tm-1", AdminTestSupport.COURSE_ID, AdminTestSupport.TEACHER_ID, "TEACHER", "ACTIVE",
                "2026-01-01T00:00:00.000Z", null);
        h.seedMember("tm-2", AdminTestSupport.COURSE2_ID, AdminTestSupport.TEACHER_ID, "TEACHER", "ACTIVE",
                "2026-01-02T00:00:00.000Z", null);
        h.seedMember("tm-3", AdminTestSupport.COURSE3_ID, AdminTestSupport.TEACHER2_ID, "TEACHER", "ACTIVE",
                "2026-01-03T00:00:00.000Z", null);
        h.seedMember("sm-1", AdminTestSupport.COURSE_ID, AdminTestSupport.STUDENT_ID, "STUDENT", "ACTIVE",
                "2026-01-05T00:00:00.000Z", null);
        h.seedMember("sm-2", AdminTestSupport.COURSE2_ID, AdminTestSupport.STUDENT_ID, "STUDENT", "REMOVED",
                "2026-01-04T00:00:00.000Z", "2026-01-08T00:00:00.000Z");

        // Teacher: the courses they created, memberRole TEACHER, membership is ACTIVE even when the
        // course itself is DISABLED (relation status is the member-relation state, not course state).
        AdminUserDetail teacher = h.userService.getUser(AdminTestSupport.TEACHER_ID);
        assertEquals("TEACHER", teacher.platformRole());
        assertEquals(2L, teacher.courseCount());
        assertEquals(2, teacher.courseRelations().size());
        CourseRelation first = teacher.courseRelations().get(0);
        assertEquals(AdminTestSupport.COURSE2_ID, first.courseId());
        assertEquals("操作系统", first.courseName());
        assertEquals("TEACHER", first.memberRole());
        assertEquals("ACTIVE", first.status());
        assertEquals("2026-01-02T00:00:00.000Z", first.joinedAt());
        assertNull(first.removedAt());
        assertEquals("数据库系统原理", teacher.courseRelations().get(1).courseName());

        // Student: all membership records including REMOVED; courseCount counts ACTIVE only.
        AdminUserDetail student = h.userService.getUser(AdminTestSupport.STUDENT_ID);
        assertEquals(1L, student.courseCount());
        assertEquals(2, student.courseRelations().size());
        CourseRelation active = student.courseRelations().get(0);
        assertEquals(AdminTestSupport.COURSE_ID, active.courseId());
        assertEquals("数据库系统原理", active.courseName());
        assertEquals("STUDENT", active.memberRole());
        assertEquals("ACTIVE", active.status());
        assertEquals("2026-01-05T00:00:00.000Z", active.joinedAt());
        assertNull(active.removedAt());
        CourseRelation removed = student.courseRelations().get(1);
        assertEquals(AdminTestSupport.COURSE2_ID, removed.courseId());
        assertEquals("REMOVED", removed.status());
        assertEquals("2026-01-04T00:00:00.000Z", removed.joinedAt());
        assertEquals("2026-01-08T00:00:00.000Z", removed.removedAt());

        // Admin: empty relations and zero count.
        AdminUserDetail admin = h.userService.getUser(AdminTestSupport.ADMIN_ID);
        assertEquals(0L, admin.courseCount());
        assertTrue(admin.courseRelations().isEmpty());

        // Metadata-only response: no credential/session/content fields leak.
        String json = Json.write(student);
        assertFalse(json.contains("password"));
        assertFalse(json.contains("token"));
        assertFalse(json.contains("session"));
        assertFalse(json.contains("password_hash"));
        assertFalse(json.contains("auth_version"));
        assertFalse(json.contains("course_member_id"));

        apiError(404, "USER_NOT_FOUND", () -> h.userService.getUser("00000000-0000-7000-8000-0000000009ff"));
        apiError(404, "USER_NOT_FOUND", () -> h.userService.getUser("not-a-uuid"));

        AdminTestSupport.loginAs(AdminTestSupport.TEACHER_ID, "teacher_li", "TEACHER");
        apiError(403, "FORBIDDEN", () -> h.userService.getUser(AdminTestSupport.STUDENT_ID));
    }

    // ================================================================== B4

    @Test
    void b4_disableRevokesSessionsBumpsAuthVersionAndAuditsReasonOnlyInMetadata() {
        seedDefaultAdmin();
        seedAdmin2();
        h.seedUser(AdminTestSupport.TEACHER_ID, "teacher_li", "李老师", "TEACHER", "ACTIVE", 3, false,
                "2026-01-02T00:00:00.000Z", null, null);
        h.seedCourse(AdminTestSupport.COURSE_ID, "数据库", AdminTestSupport.TEACHER_ID, "ACTIVE",
                "2026-01-03T00:00:00.000Z");

        String sessActive = "00000000-0000-7000-8000-000000001001";
        String sessOld = "00000000-0000-7000-8000-000000001002";
        String tokActive = "00000000-0000-7000-8000-000000001011";
        String tokUsed = "00000000-0000-7000-8000-000000001012";
        String tokOld = "00000000-0000-7000-8000-000000001013";
        h.seedSession(sessActive, AdminTestSupport.TEACHER_ID, "ACTIVE", "2026-01-10T00:00:00.000Z", null, null);
        h.seedSession(sessOld, AdminTestSupport.TEACHER_ID, "REVOKED", "2026-01-05T00:00:00.000Z",
                "2026-01-06T00:00:00.000Z", "LOGOUT");
        h.seedRefreshToken(tokActive, sessActive, "2026-01-10T00:00:00.000Z", null);
        h.seedRefreshToken(tokUsed, sessActive, "2026-01-10T00:00:00.000Z", null);
        h.seedRefreshToken(tokOld, sessOld, "2026-01-05T00:00:00.000Z", "2026-01-06T00:00:00.000Z");

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("status", "DISABLED");
        body.put("reason", "  违规行为  ");
        AdminUserSummary summary = h.userService.setStatus(AdminTestSupport.TEACHER_ID, body);

        assertEquals("DISABLED", summary.status());
        assertEquals(1L, summary.courseCount());
        assertNotNull(summary.disabledAt());
        assertEquals(AdminTestSupport.ADMIN_ID, summary.disabledBy());
        assertFalse(summary.mustChangePassword());

        Map<String, Object> row = h.userRow(AdminTestSupport.TEACHER_ID);
        assertEquals("DISABLED", Db.str(row, "status"));
        assertEquals(4, Db.integer(row, "auth_version", 0), "auth_version must be incremented");
        assertEquals(summary.disabledAt(), Db.str(row, "disabled_at"));
        assertEquals(AdminTestSupport.ADMIN_ID, Db.str(row, "disabled_by"));
        assertNull(Db.str(row, "disabled_reason"), "B4 reason is audit-metadata only");
        assertEquals(0, Db.integer(row, "must_change_password", 0));

        List<Map<String, Object>> sessions = h.sessions(AdminTestSupport.TEACHER_ID);
        Map<String, Object> activeSession = sessions.stream()
                .filter(s -> sessActive.equals(s.get("id"))).findFirst().orElseThrow();
        assertEquals("REVOKED", Db.str(activeSession, "status"));
        assertNotNull(Db.str(activeSession, "revoked_at"));
        assertEquals("USER_DISABLED", Db.str(activeSession, "revoke_reason"));
        Map<String, Object> oldSession = sessions.stream()
                .filter(s -> sessOld.equals(s.get("id"))).findFirst().orElseThrow();
        assertEquals("2026-01-06T00:00:00.000Z", Db.str(oldSession, "revoked_at"));
        assertEquals("LOGOUT", Db.str(oldSession, "revoke_reason"));

        List<Map<String, Object>> tokens = h.tokens(AdminTestSupport.TEACHER_ID);
        for (String id : List.of(tokActive, tokUsed)) {
            Map<String, Object> t = tokens.stream().filter(x -> id.equals(x.get("id"))).findFirst().orElseThrow();
            assertNotNull(Db.str(t, "revoked_at"), "every not-yet-revoked refresh token must be revoked");
        }
        Map<String, Object> oldToken = tokens.stream().filter(x -> tokOld.equals(x.get("id"))).findFirst().orElseThrow();
        assertEquals("2026-01-06T00:00:00.000Z", Db.str(oldToken, "revoked_at"));
        assertNull(Db.str(oldToken, "used_at"));

        List<Map<String, Object>> audits = h.auditRows("USER_DISABLED");
        assertEquals(1, audits.size());
        Map<String, Object> audit = audits.get(0);
        assertEquals("PLATFORM", Db.str(audit, "audience"));
        assertEquals("USER", Db.str(audit, "object_type"));
        assertEquals(AdminTestSupport.TEACHER_ID, Db.str(audit, "object_id"));
        assertEquals(AdminTestSupport.ADMIN_ID, Db.str(audit, "actor_user_id"));
        assertEquals("SUCCESS", Db.str(audit, "result"));
        Map<String, Object> meta = h.metadata(audit);
        assertEquals("违规行为", meta.get("reason"));
        assertEquals("ACTIVE", meta.get("fromStatus"));
        assertEquals("DISABLED", meta.get("toStatus"));
        assertEquals(1L, ((Number) meta.get("sessionsRevoked")).longValue());
        assertEquals(2L, ((Number) meta.get("tokensRevoked")).longValue(), "tokActive + tokUsed were not yet revoked");
        String metaJson = Db.str(audit, "metadata_json");
        assertFalse(metaJson.contains("password"));
        assertFalse(metaJson.contains("argon2"));

        // Repeat the same state: 200 current summary, no second audit, no auth_version bump.
        AdminUserSummary repeat = h.userService.setStatus(AdminTestSupport.TEACHER_ID,
                Map.of("status", "DISABLED", "reason", "重复请求"));
        assertEquals("DISABLED", repeat.status());
        assertEquals(summary.disabledAt(), repeat.disabledAt());
        assertEquals(1, h.auditCount("USER_DISABLED"));
        assertEquals(4, Db.integer(h.userRow(AdminTestSupport.TEACHER_ID), "auth_version", 0));
        assertEquals(summary.disabledAt(), Db.str(h.userRow(AdminTestSupport.TEACHER_ID), "disabled_at"));

        // Restore: only ACTIVE (disabled markers cleared); auth_version stays, sessions stay REVOKED.
        AdminUserSummary enabled = h.userService.setStatus(AdminTestSupport.TEACHER_ID,
                Map.of("status", "ACTIVE", "reason", "整改完成"));
        assertEquals("ACTIVE", enabled.status());
        assertNull(enabled.disabledAt());
        assertNull(enabled.disabledBy());
        Map<String, Object> restored = h.userRow(AdminTestSupport.TEACHER_ID);
        assertEquals("ACTIVE", Db.str(restored, "status"));
        assertNull(Db.str(restored, "disabled_at"));
        assertNull(Db.str(restored, "disabled_by"));
        assertNull(Db.str(restored, "disabled_reason"));
        assertEquals(4, Db.integer(restored, "auth_version", 0), "restore must not bump auth_version");
        for (Map<String, Object> s : h.sessions(AdminTestSupport.TEACHER_ID)) {
            assertEquals("REVOKED", Db.str(s, "status"), "old sessions must not be resurrected");
        }
        for (Map<String, Object> t : h.tokens(AdminTestSupport.TEACHER_ID)) {
            assertNotNull(Db.str(t, "revoked_at"));
        }
        List<Map<String, Object>> enabledAudits = h.auditRows("USER_ENABLED");
        assertEquals(1, enabledAudits.size());
        assertEquals("PLATFORM", Db.str(enabledAudits.get(0), "audience"));
        assertEquals("整改完成", h.metadata(enabledAudits.get(0)).get("reason"));
        assertEquals("DISABLED", h.metadata(enabledAudits.get(0)).get("fromStatus"));
        assertEquals("ACTIVE", h.metadata(enabledAudits.get(0)).get("toStatus"));

        // Repeat restore: no extra audit.
        h.userService.setStatus(AdminTestSupport.TEACHER_ID, Map.of("status", "ACTIVE"));
        assertEquals(1, h.auditCount("USER_ENABLED"));
        assertEquals(4, Db.integer(h.userRow(AdminTestSupport.TEACHER_ID), "auth_version", 0));
    }

    @Test
    void b4_selfDisableIsForbiddenAndLastActiveAdminIsProtectedInRaceWindow() {
        seedDefaultAdmin();
        h.seedUser(AdminTestSupport.TEACHER_ID, "teacher_li", "李老师", "TEACHER", "ACTIVE", 1, false, T, null, null);

        // Self-disable is forbidden even when it is the last ACTIVE admin (self check comes first).
        apiError(409, "SELF_DISABLE_FORBIDDEN",
                () -> h.userService.setStatus(AdminTestSupport.ADMIN_ID, Map.of("status", "DISABLED")));
        assertEquals("ACTIVE", Db.str(h.userRow(AdminTestSupport.ADMIN_ID), "status"));
        assertEquals(1, Db.integer(h.userRow(AdminTestSupport.ADMIN_ID), "auth_version", 0));
        assertEquals(0, h.auditCount("USER_DISABLED"));

        // A non-admin target may still be disabled when only one admin (the actor) is active.
        AdminUserSummary teacherDisabled = h.userService.setStatus(AdminTestSupport.TEACHER_ID,
                Map.of("status", "DISABLED"));
        assertEquals("DISABLED", teacherDisabled.status());
        assertEquals(1, h.auditCount("USER_DISABLED"));

        // Disabling another admin is allowed while >= 2 admins are ACTIVE.
        seedAdmin2();
        AdminUserSummary admin2Disabled = h.userService.setStatus(AdminTestSupport.ADMIN2_ID,
                Map.of("status", "DISABLED"));
        assertEquals("DISABLED", admin2Disabled.status());
        assertEquals(2, h.auditCount("USER_DISABLED"));

        // Race window: actor's session was authenticated just before a concurrent request disabled
        // the actor's own admin row, while ADMIN2 is the last ACTIVE admin. The governance lock
        // re-check must reject disabling the last ACTIVE admin with LAST_ADMIN_REQUIRED.
        h.jdbc.update("UPDATE app_user SET status = 'DISABLED' WHERE id = ?", AdminTestSupport.ADMIN_ID);
        h.jdbc.update("UPDATE app_user SET status = 'ACTIVE', disabled_at = NULL, disabled_by = NULL, "
                + "disabled_reason = NULL WHERE id = ?", AdminTestSupport.ADMIN2_ID);
        ApiException last = apiError(409, "LAST_ADMIN_REQUIRED",
                () -> h.userService.setStatus(AdminTestSupport.ADMIN2_ID, Map.of("status", "DISABLED")));
        assertTrue(last.getMessage().contains("管理员"));
        assertEquals("ACTIVE", Db.str(h.userRow(AdminTestSupport.ADMIN2_ID), "status"));
        assertEquals(2, h.auditCount("USER_DISABLED"), "rejected transition must not write an audit");
        // ADMIN2 was disabled once earlier (auth_version 1 -> 2) and is now ACTIVE again; the
        // rejected LAST_ADMIN transition must not bump it again.
        assertEquals(2, Db.integer(h.userRow(AdminTestSupport.ADMIN2_ID), "auth_version", 0));
        assertNull(Db.str(h.userRow(AdminTestSupport.ADMIN2_ID), "disabled_at"));
    }

    @Test
    void b4_invalidStatusReasonBodyAndUnknownUsers() {
        seedDefaultAdmin();
        apiError(422, "VALIDATION_FAILED", () -> h.userService.setStatus(AdminTestSupport.ADMIN_ID, null));
        apiError(422, "VALIDATION_FAILED",
                () -> h.userService.setStatus(AdminTestSupport.ADMIN_ID, Map.of("status", "REMOVED")));
        apiError(422, "VALIDATION_FAILED",
                () -> h.userService.setStatus(AdminTestSupport.ADMIN_ID, Map.of("status", "disabled")));
        apiError(422, "VALIDATION_FAILED", () -> h.userService.setStatus(AdminTestSupport.ADMIN_ID,
                Map.of("status", "DISABLED", "reason", "a".repeat(201))));
        apiError(422, "VALIDATION_FAILED", () -> h.userService.setStatus(AdminTestSupport.ADMIN_ID,
                Map.of("status", "DISABLED", "reason", 12)));
        apiError(404, "USER_NOT_FOUND",
                () -> h.userService.setStatus("00000000-0000-7000-8000-0000000009ff", Map.of("status", "DISABLED")));
        apiError(404, "USER_NOT_FOUND",
                () -> h.userService.setStatus("not-a-uuid", Map.of("status", "DISABLED")));
        assertEquals(0, h.auditCount("USER_DISABLED"));

        AdminTestSupport.loginAs(AdminTestSupport.TEACHER_ID, "teacher_li", "TEACHER");
        apiError(403, "FORBIDDEN",
                () -> h.userService.setStatus(AdminTestSupport.ADMIN_ID, Map.of("status", "DISABLED")));
    }

    // ================================================================== B5

    @Test
    void b5_resetPasswordRotatesCredentialRevokesAllSessionsAndWorksForAnyAccount() {
        seedDefaultAdmin();
        String oldHash = h.passwords.hash("OldPass123");
        h.seedUser(AdminTestSupport.STUDENT_ID, "student_zhang", "张同学", "STUDENT", "ACTIVE", 2, false,
                "2026-01-04T00:00:00.000Z", null, null, oldHash);
        h.seedUser(AdminTestSupport.STUDENT2_ID, "student_chen", "陈同学", "STUDENT", "DISABLED", 5, false,
                "2026-01-05T00:00:00.000Z", "2026-01-06T00:00:00.000Z", AdminTestSupport.ADMIN_ID);

        String sessActive = "00000000-0000-7000-8000-000000002001";
        String sessOld = "00000000-0000-7000-8000-000000002002";
        String sockAdmin = "00000000-0000-7000-8000-000000002099";
        h.seedSession(sessActive, AdminTestSupport.STUDENT_ID, "ACTIVE", "2026-01-10T00:00:00.000Z", null, null);
        h.seedSession(sessOld, AdminTestSupport.STUDENT_ID, "REVOKED", "2026-01-05T00:00:00.000Z",
                "2026-01-06T00:00:00.000Z", "LOGOUT");
        h.seedSession(sockAdmin, AdminTestSupport.ADMIN_ID, "ACTIVE", "2026-01-10T00:00:00.000Z", null, null);
        h.seedRefreshToken("00000000-0000-7000-8000-000000002011", sessActive, "2026-01-10T00:00:00.000Z", null);
        h.seedRefreshToken("00000000-0000-7000-8000-000000002012", sessOld, "2026-01-05T00:00:00.000Z",
                "2026-01-06T00:00:00.000Z");

        TemporaryPasswordResult result = h.userService.resetPassword(AdminTestSupport.STUDENT_ID);
        String temp = result.temporaryPassword();
        assertEquals(16, temp.length());
        assertTrue(temp.chars().anyMatch(Character::isLetter));
        assertTrue(temp.chars().anyMatch(c -> c >= '0' && c <= '9'));
        assertEquals(AdminTestSupport.STUDENT_ID, result.user().id());
        assertEquals("ACTIVE", result.user().status(), "reset must not change account status");
        assertTrue(result.user().mustChangePassword());
        assertNull(result.user().disabledAt());

        Map<String, Object> row = h.userRow(AdminTestSupport.STUDENT_ID);
        assertEquals(1, Db.integer(row, "must_change_password", 0));
        assertEquals(3, Db.integer(row, "auth_version", 0), "auth_version must be incremented");
        assertEquals("ACTIVE", Db.str(row, "status"));
        String newHash = Db.str(row, "password_hash");
        assertNotEquals(oldHash, newHash);
        assertTrue(newHash.startsWith("$argon2id$"));
        assertTrue(h.passwords.matches(temp, newHash));
        assertFalse(h.passwords.matches("OldPass123", newHash), "old password must stop working");
        assertFalse(h.passwords.matches("wrong", newHash));

        for (Map<String, Object> s : h.sessions(AdminTestSupport.STUDENT_ID)) {
            assertEquals("REVOKED", Db.str(s, "status"));
        }
        Map<String, Object> activeSession = h.sessions(AdminTestSupport.STUDENT_ID).stream()
                .filter(s -> sessActive.equals(s.get("id"))).findFirst().orElseThrow();
        assertEquals("ADMIN_PASSWORD_RESET", Db.str(activeSession, "revoke_reason"));
        assertNotNull(Db.str(activeSession, "revoked_at"));
        Map<String, Object> oldSession = h.sessions(AdminTestSupport.STUDENT_ID).stream()
                .filter(s -> sessOld.equals(s.get("id"))).findFirst().orElseThrow();
        assertEquals("2026-01-06T00:00:00.000Z", Db.str(oldSession, "revoked_at"), "old revocation kept");
        for (Map<String, Object> t : h.tokens(AdminTestSupport.STUDENT_ID)) {
            assertNotNull(Db.str(t, "revoked_at"));
        }

        List<Map<String, Object>> audits = h.auditRows("AUTH_PASSWORD_RESET");
        assertEquals(1, audits.size());
        Map<String, Object> audit = audits.get(0);
        assertEquals("PLATFORM", Db.str(audit, "audience"));
        assertEquals("USER", Db.str(audit, "object_type"));
        assertEquals(AdminTestSupport.STUDENT_ID, Db.str(audit, "object_id"));
        assertEquals(AdminTestSupport.ADMIN_ID, Db.str(audit, "actor_user_id"));
        assertEquals("SUCCESS", Db.str(audit, "result"));
        Map<String, Object> meta = h.metadata(audit);
        assertEquals(Boolean.TRUE, meta.get("mustChangePassword"));
        assertEquals(1L, ((Number) meta.get("sessionsRevoked")).longValue());
        assertEquals(1L, ((Number) meta.get("tokensRevoked")).longValue());
        String metaJson = Db.str(audit, "metadata_json");
        assertFalse(metaJson.contains(temp));
        assertFalse(metaJson.contains("argon2"));
        assertFalse(metaJson.contains("OldPass123"));
        String responseJson = Json.write(result);
        assertTrue(responseJson.contains("\"temporaryPassword\":\"" + temp + "\""));
        assertFalse(responseJson.contains("passwordHash"));

        // A DISABLED account may be reset but stays DISABLED with its disabled metadata intact.
        TemporaryPasswordResult disabled = h.userService.resetPassword(AdminTestSupport.STUDENT2_ID);
        Map<String, Object> disabledRow = h.userRow(AdminTestSupport.STUDENT2_ID);
        assertEquals("DISABLED", Db.str(disabledRow, "status"));
        assertEquals("2026-01-06T00:00:00.000Z", Db.str(disabledRow, "disabled_at"));
        assertEquals(6, Db.integer(disabledRow, "auth_version", 0));
        assertEquals(1, Db.integer(disabledRow, "must_change_password", 0));
        assertTrue(h.passwords.matches(disabled.temporaryPassword(), Db.str(disabledRow, "password_hash")));
        assertEquals("DISABLED", disabled.user().status());

        // An admin may reset themselves, including when they are the last ACTIVE admin
        // (ADMIN_ID is the only admin seeded in this test).
        TemporaryPasswordResult self = h.userService.resetPassword(AdminTestSupport.ADMIN_ID);
        Map<String, Object> adminRow = h.userRow(AdminTestSupport.ADMIN_ID);
        assertEquals(2, Db.integer(adminRow, "auth_version", 0));
        assertEquals(1, Db.integer(adminRow, "must_change_password", 0));
        assertTrue(h.passwords.matches(self.temporaryPassword(), Db.str(adminRow, "password_hash")));
        Map<String, Object> adminSession = h.sessions(AdminTestSupport.ADMIN_ID).get(0);
        assertEquals("REVOKED", Db.str(adminSession, "status"));
        assertEquals("ADMIN_PASSWORD_RESET", Db.str(adminSession, "revoke_reason"));
        assertEquals(3, h.auditCount("AUTH_PASSWORD_RESET"));

        apiError(404, "USER_NOT_FOUND",
                () -> h.userService.resetPassword("00000000-0000-7000-8000-0000000009ff"));
        apiError(404, "USER_NOT_FOUND", () -> h.userService.resetPassword("not-a-uuid"));
        AdminTestSupport.loginAs(AdminTestSupport.STUDENT_ID, "student_zhang", "STUDENT");
        apiError(403, "FORBIDDEN", () -> h.userService.resetPassword(AdminTestSupport.ADMIN_ID));
    }
}
