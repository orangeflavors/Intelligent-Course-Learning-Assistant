package cn.icla.admin;

import cn.icla.common.ApiException;
import cn.icla.common.PageArgs;
import cn.icla.common.Validate;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Pure unit tests for request validation shared by B1-B10 (422 VALIDATION_FAILED, field codes). */
class AdminValidationTest {
    private static ApiException failure(Executable call) {
        return assertThrows(ApiException.class, call);
    }

    @SuppressWarnings("unchecked")
    private static void assertFieldError(String field, String fieldCode, Executable call) {
        ApiException ex = failure(call);
        assertEquals(422, ex.status().value());
        assertEquals("VALIDATION_FAILED", ex.code());
        Map<String, Object> details = (Map<String, Object>) ex.details();
        List<Map<String, Object>> fields = (List<Map<String, Object>>) details.get("fields");
        assertEquals(1, fields.size());
        assertEquals(field, fields.get(0).get("field"));
        assertEquals(fieldCode, fields.get(0).get("code"));
    }

    private static Map<String, Object> body(Object... kv) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i + 1 < kv.length; i += 2) m.put(String.valueOf(kv[i]), kv[i + 1]);
        return m;
    }

    // ------------------------------------------------------------------ username / displayName

    @Test
    void usernameFollowsA1Rules() {
        assertEquals("Teacher_01", AdminValidation.username(body("username", "  Teacher_01  ")));
        assertEquals("a.b-c_d", AdminValidation.username(body("username", "a.b-c_d")));
        assertEquals("abcd", AdminValidation.username(body("username", "abcd")));
        assertEquals("a".repeat(32), AdminValidation.username(body("username", "a".repeat(32))));

        assertFieldError("username", "REQUIRED", () -> AdminValidation.username(body()));
        assertFieldError("username", "REQUIRED", () -> AdminValidation.username(body("username", "   ")));
        assertFieldError("username", "INVALID", () -> AdminValidation.username(body("username", 123456)));
        assertFieldError("username", "TOO_SHORT", () -> AdminValidation.username(body("username", "abc")));
        assertFieldError("username", "TOO_LONG", () -> AdminValidation.username(body("username", "a".repeat(33))));
        assertFieldError("username", "INVALID", () -> AdminValidation.username(body("username", "bad name")));
        assertFieldError("username", "INVALID", () -> AdminValidation.username(body("username", "名字abc")));
        assertFieldError("username", "INVALID", () -> AdminValidation.username(body("username", "abc@def")));
        assertFieldError("username", "NOT_ALLOWED", () -> AdminValidation.username(body("username", "abc\ndef")));
        assertFieldError("username", "NOT_ALLOWED", () -> AdminValidation.username(body("username", "abc\tdef")));
    }

    @Test
    void displayNameFollowsA1Rules() {
        assertEquals("王老师", AdminValidation.displayName(body("displayName", "  王老师  ")));
        assertEquals("a".repeat(30), AdminValidation.displayName(body("displayName", "a".repeat(30))));

        assertFieldError("displayName", "REQUIRED", () -> AdminValidation.displayName(body()));
        assertFieldError("displayName", "REQUIRED", () -> AdminValidation.displayName(body("displayName", "  ")));
        assertFieldError("displayName", "INVALID", () -> AdminValidation.displayName(body("displayName", 9)));
        assertFieldError("displayName", "TOO_LONG", () -> AdminValidation.displayName(body("displayName", "名".repeat(31))));
        assertFieldError("displayName", "NOT_ALLOWED", () -> AdminValidation.displayName(body("displayName", "王\n老师")));
        assertFieldError("displayName", "NOT_ALLOWED", () -> AdminValidation.displayName(body("displayName", "王\t老师")));
        assertFieldError("displayName", "NOT_ALLOWED", () -> AdminValidation.displayName(body("displayName", "王\u0007老师")));
    }

    // ------------------------------------------------------------------ role / status / reason

    @Test
    void createRoleOnlyAcceptsTeacherOrAdmin() {
        assertEquals("TEACHER", AdminValidation.createRole(body("role", "TEACHER")));
        assertEquals("ADMIN", AdminValidation.createRole(body("role", "ADMIN")));

        assertFieldError("role", "REQUIRED", () -> AdminValidation.createRole(body()));
        assertFieldError("role", "INVALID", () -> AdminValidation.createRole(body("role", 1)));

        for (String bad : List.of("STUDENT", "teacher", "Owner", "", " ADMIN ")) {
            ApiException ex = failure(() -> AdminValidation.createRole(body("role", bad)));
            assertEquals(422, ex.status().value());
            assertEquals("ROLE_NOT_ALLOWED", ex.code());
        }
    }

    @Test
    void statusMustBeExactlyActiveOrDisabled() {
        assertEquals("ACTIVE", AdminValidation.requiredStatus(body("status", "ACTIVE"), "status",
                AdminValidation.ACCOUNT_STATUSES));
        assertEquals("DISABLED", AdminValidation.requiredStatus(body("status", "DISABLED"), "status",
                AdminValidation.COURSE_STATUSES));

        assertFieldError("status", "REQUIRED", () -> AdminValidation.requiredStatus(body(), "status",
                AdminValidation.ACCOUNT_STATUSES));
        assertFieldError("status", "INVALID", () -> AdminValidation.requiredStatus(body("status", 1), "status",
                AdminValidation.ACCOUNT_STATUSES));
        assertFieldError("status", "INVALID", () -> AdminValidation.requiredStatus(body("status", "disabled"),
                "status", AdminValidation.ACCOUNT_STATUSES));
        assertFieldError("status", "INVALID", () -> AdminValidation.requiredStatus(body("status", "REMOVED"),
                "status", AdminValidation.ACCOUNT_STATUSES));
        assertFieldError("status", "INVALID", () -> AdminValidation.requiredStatus(body("status", "TEACHER"),
                "status", AdminValidation.COURSE_STATUSES));
    }

    @Test
    void reasonIsOptionalTrimmedZeroToTwoHundredCodePointsWithoutControlChars() {
        assertNull(AdminValidation.optionalReason(null));
        assertNull(AdminValidation.optionalReason(body()));
        assertNull(AdminValidation.optionalReason(body("reason", null)));
        assertNull(AdminValidation.optionalReason(body("reason", "   ")));
        assertEquals("违规内容", AdminValidation.optionalReason(body("reason", "  违规内容  ")));
        assertEquals("a".repeat(200), AdminValidation.optionalReason(body("reason", "a".repeat(200))));
        assertEquals("理".repeat(200), AdminValidation.optionalReason(body("reason", "理".repeat(200))));

        assertFieldError("reason", "INVALID", () -> AdminValidation.optionalReason(body("reason", 5)));
        assertFieldError("reason", "TOO_LONG", () -> AdminValidation.optionalReason(body("reason", "a".repeat(201))));
        assertFieldError("reason", "TOO_LONG", () -> AdminValidation.optionalReason(body("reason", "理".repeat(201))));
        assertFieldError("reason", "NOT_ALLOWED", () -> AdminValidation.optionalReason(body("reason", "违规\n备注")));
        assertFieldError("reason", "NOT_ALLOWED", () -> AdminValidation.optionalReason(body("reason", "违规\t备注")));
    }

    // ------------------------------------------------------------------ query parsing

    @Test
    void keywordLikePatternEscapesWildcardsAndEscapeCharacterLiterally() {
        assertEquals("%100!%!_done!!%", AdminValidation.likePattern("100%_done!"));
        assertEquals("%abc%", AdminValidation.likePattern("AbC"));
        assertEquals("%%", AdminValidation.likePattern(""));
        assertEquals("%!%%", AdminValidation.likePattern("%"));
    }

    @Test
    void queryUuidValidatesAndCanonicalises() {
        assertNull(AdminValidation.queryUuid(Map.of(), "courseId"));
        assertNull(AdminValidation.queryUuid(Map.of("courseId", "   "), "courseId"));
        assertEquals("00000000-0000-7000-8000-000000000301",
                AdminValidation.queryUuid(Map.of("courseId", " 00000000-0000-7000-8000-000000000301 "), "courseId"));
        assertEquals("abcdef00-0000-7000-8000-0000000003ab",
                AdminValidation.queryUuid(Map.of("courseId", "ABCDEF00-0000-7000-8000-0000000003AB"),
                        "courseId"));
        assertFieldError("courseId", "INVALID", () -> AdminValidation.queryUuid(Map.of("courseId", "not-a-uuid"), "courseId"));
        assertFieldError("courseId", "INVALID", () -> AdminValidation.queryUuid(Map.of("courseId", "123"), "courseId"));
    }

    @Test
    void queryInstantRequiresTimezoneAndNormalisesToUtcMillis() {
        assertNull(AdminValidation.queryInstant(Map.of(), "createdFrom"));
        assertNull(AdminValidation.queryInstant(Map.of("createdFrom", "  "), "createdFrom"));
        assertEquals(Instant.parse("2026-01-01T19:04:05Z"),
                AdminValidation.queryInstant(Map.of("createdFrom", "2026-01-02T03:04:05+08:00"), "createdFrom"));
        assertEquals(Instant.parse("2026-01-02T03:04:05Z"),
                AdminValidation.queryInstant(Map.of("createdTo", "2026-01-02T03:04:05Z"), "createdTo"));
        assertEquals(Instant.parse("2026-01-01T19:04:05.123Z"),
                AdminValidation.queryInstant(Map.of("createdFrom", "2026-01-02T03:04:05.123+08:00"), "createdFrom"));

        for (String bad : List.of("2026-01-02", "2026-01-02 03:04:05", "not-a-time", "2026-13-01T00:00:00Z")) {
            assertFieldError("createdFrom", "INVALID",
                    () -> AdminValidation.queryInstant(Map.of("createdFrom", bad), "createdFrom"));
        }
    }

    @Test
    void paginationDefaultsToTwentyAndCapsAtOneHundred() {
        PageArgs defaults = Validate.page(Map.of(), 20, 100);
        assertEquals(1, defaults.page());
        assertEquals(20, defaults.pageSize());
        assertEquals(0, defaults.offset());

        PageArgs explicit = Validate.page(Map.of("page", "3", "pageSize", "100"), 20, 100);
        assertEquals(3, explicit.page());
        assertEquals(100, explicit.pageSize());
        assertEquals(200, explicit.offset());

        assertFieldError("pageSize", "INVALID", () -> Validate.page(Map.of("pageSize", "101"), 20, 100));
        assertFieldError("pageSize", "INVALID", () -> Validate.page(Map.of("pageSize", "0"), 20, 100));
        assertFieldError("pageSize", "INVALID", () -> Validate.page(Map.of("pageSize", "-1"), 20, 100));
        assertFieldError("pageSize", "INVALID", () -> Validate.page(Map.of("pageSize", "abc"), 20, 100));
        assertFieldError("pageSize", "INVALID", () -> Validate.page(Map.of("pageSize", "1.5"), 20, 100));
        assertFieldError("page", "INVALID", () -> Validate.page(Map.of("page", "0"), 20, 100));
        assertFieldError("page", "INVALID", () -> Validate.page(Map.of("page", "abc"), 20, 100));
        // Blank values fall back to defaults, matching Validate.queryInt and the contract's "=" forms.
        PageArgs blank = Validate.page(Map.of("page", "", "pageSize", " "), 20, 100);
        assertEquals(1, blank.page());
        assertEquals(20, blank.pageSize());
    }

    @Test
    void keywordTrimsAndRejectsOverOneHundredCodePoints() {
        assertNull(Validate.keyword(Map.of()));
        assertNull(Validate.keyword(Map.of("keyword", "   ")));
        assertEquals("数据库", Validate.keyword(Map.of("keyword", " 数据库 ")));
        assertEquals("a".repeat(100), Validate.keyword(Map.of("keyword", "a".repeat(100))));
        assertFieldError("keyword", "TOO_LONG", () -> Validate.keyword(Map.of("keyword", "a".repeat(101))));
        ApiException cjk = failure(() -> Validate.keyword(Map.of("keyword", "库".repeat(101))));
        assertEquals("VALIDATION_FAILED", cjk.code());
        @SuppressWarnings("unchecked")
        Map<String, Object> cjkDetails = (Map<String, Object>) cjk.details();
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> cjkFields = (List<Map<String, Object>>) cjkDetails.get("fields");
        assertEquals("keyword", cjkFields.get(0).get("field"));
        assertEquals("TOO_LONG", cjkFields.get(0).get("code"));
        assertTrue(String.valueOf(cjkFields.get(0).get("message")).contains("100"),
                "field message should explain the 100-code-point limit: " + cjkFields.get(0).get("message"));
    }
}
