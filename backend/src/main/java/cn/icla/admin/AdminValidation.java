package cn.icla.admin;

import cn.icla.common.ApiException;
import cn.icla.common.Ids;
import cn.icla.common.Text;
import cn.icla.common.Times;
import cn.icla.common.Validate;

import java.time.Instant;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Request parsing and validation shared by the admin services. All failures are 422
 * VALIDATION_FAILED with {@code details.fields} (the only exception is ROLE_NOT_ALLOWED for B2,
 * which the contract prescribes as a dedicated 422 code).
 */
final class AdminValidation {
    static final Set<String> USER_ROLES = Set.of("STUDENT", "TEACHER", "ADMIN");
    static final Set<String> CREATE_ROLES = Set.of("TEACHER", "ADMIN");
    static final Set<String> ACCOUNT_STATUSES = Set.of("ACTIVE", "DISABLED");
    static final Set<String> COURSE_STATUSES = Set.of("ACTIVE", "DISABLED");
    static final Set<String> TASK_STATUSES = Set.of("QUEUED", "RUNNING", "SUCCEEDED", "FAILED", "CANCELLED");
    static final Set<String> TASK_STAGES = Set.of("QUEUED", "PARSING", "EMBEDDING", "INDEXING", "DONE");

    private static final Pattern USERNAME = Pattern.compile("[A-Za-z0-9_.-]{4,32}");

    private AdminValidation() {}

    /** A1 username rules: 4-32 chars [A-Za-z0-9_.-], trimmed for display, lower-cased for uniqueness. */
    static String username(Map<String, Object> body) {
        Object raw = body == null ? null : body.get("username");
        if (raw == null) throw Validate.fail("username", "REQUIRED", "用户名为必填项。");
        if (!(raw instanceof String s)) throw Validate.fail("username", "INVALID", "用户名必须为字符串。");
        String t = s.trim();
        if (t.isEmpty()) throw Validate.fail("username", "REQUIRED", "用户名为必填项。");
        if (Text.hasForbiddenControl(t, false) || hasIsoControl(t)) {
            throw Validate.fail("username", "NOT_ALLOWED", "用户名包含不允许的控制字符。");
        }
        int cp = Text.cpLength(t);
        if (cp < 4) throw Validate.fail("username", "TOO_SHORT", "用户名长度须为 4–32 个字符。");
        if (cp > 32) throw Validate.fail("username", "TOO_LONG", "用户名长度须为 4–32 个字符。");
        if (!USERNAME.matcher(t).matches()) {
            throw Validate.fail("username", "INVALID", "用户名仅可包含字母、数字、下划线、点和连字符。");
        }
        return t;
    }

    /** A1 display-name rules: 1-30 code points, trimmed, no control characters. */
    static String displayName(Map<String, Object> body) {
        Object raw = body == null ? null : body.get("displayName");
        if (raw == null) throw Validate.fail("displayName", "REQUIRED", "显示名为必填项。");
        if (!(raw instanceof String s)) throw Validate.fail("displayName", "INVALID", "显示名必须为字符串。");
        String t = s.trim();
        if (t.isEmpty()) throw Validate.fail("displayName", "REQUIRED", "显示名为必填项。");
        if (Text.hasForbiddenControl(t, false) || hasIsoControl(t)) {
            throw Validate.fail("displayName", "NOT_ALLOWED", "显示名包含不允许的控制字符。");
        }
        if (Text.cpLength(t) > 30) {
            throw Validate.fail("displayName", "TOO_LONG", "显示名不能超过 30 个字符。");
        }
        return t;
    }

    /** B2 only allows TEACHER/ADMIN; any other present role value is the dedicated ROLE_NOT_ALLOWED. */
    static String createRole(Map<String, Object> body) {
        Object raw = body == null ? null : body.get("role");
        if (raw == null) throw Validate.fail("role", "REQUIRED", "角色为必填项。");
        if (!(raw instanceof String s)) throw Validate.fail("role", "INVALID", "角色必须为字符串。");
        if (!CREATE_ROLES.contains(s)) {
            throw ApiException.unprocessable("ROLE_NOT_ALLOWED", "管理员只能创建教师或管理员账号。");
        }
        return s;
    }

    static String requiredStatus(Map<String, Object> body, String field, Set<String> allowed) {
        Object raw = body == null ? null : body.get(field);
        if (raw == null) throw Validate.fail(field, "REQUIRED", "状态为必填项。");
        if (!(raw instanceof String s)) throw Validate.fail(field, "INVALID", "状态必须为字符串。");
        if (!allowed.contains(s)) throw Validate.fail(field, "INVALID", "不支持的状态值。");
        return s;
    }

    /** B4/B8 optional reason: 0-200 code points, no control characters, never stored as content. */
    static String optionalReason(Map<String, Object> body) {
        if (body == null || !body.containsKey("reason") || body.get("reason") == null) return null;
        Object raw = body.get("reason");
        if (!(raw instanceof String s)) throw Validate.fail("reason", "INVALID", "原因必须为字符串。");
        String t = s.trim();
        if (Text.hasForbiddenControl(t, false) || hasIsoControl(t)) {
            throw Validate.fail("reason", "NOT_ALLOWED", "原因包含不允许的控制字符。");
        }
        if (Text.cpLength(t) > 200) {
            throw Validate.fail("reason", "TOO_LONG", "原因不能超过 200 个字符。");
        }
        return t.isEmpty() ? null : t;
    }

    /** Trimmed non-empty query parameter, or null when absent/blank. */
    static String queryText(Map<String, String> params, String name) {
        String raw = params == null ? null : params.get(name);
        if (raw == null) return null;
        String t = raw.trim();
        return t.isEmpty() ? null : t;
    }

    /**
     * Query-string UUID filter: malformed values are 422 VALIDATION_FAILED (path UUIDs are a
     * different rule: malformed and missing both map to the resource-domain 404).
     */
    static String queryUuid(Map<String, String> params, String name) {
        String raw = queryText(params, name);
        if (raw == null) return null;
        String canonical = Ids.uuidOrNull(raw);
        if (canonical == null) throw Validate.fail(name, "INVALID", "参数必须为合法的 UUID。");
        return canonical;
    }

    /** ISO-8601 timestamp with Z/offset; date-only and malformed values are rejected. */
    static Instant queryInstant(Map<String, String> params, String name) {
        String raw = queryText(params, name);
        if (raw == null) return null;
        Instant instant = Times.parse(raw);
        if (instant == null) throw Validate.fail(name, "INVALID", "时间格式须为带时区的 ISO 8601。");
        return instant;
    }

    /**
     * The shared Text helper deliberately tolerates tab; A1 short texts (and {@code reason})
     * forbid every control character, so admin short-text validation checks ISO controls too,
     * mirroring the auth module's A1 rules.
     */
    private static boolean hasIsoControl(String s) {
        if (s == null) return false;
        for (int i = 0; i < s.length(); ) {
            int cp = s.codePointAt(i);
            i += Character.charCount(cp);
            if (Character.isISOControl(cp)) return true;
        }
        return false;
    }

    /**
     * Builds a literal contains-LIKE pattern. User input is never interpreted as SQL wildcards:
     * {@code %}, {@code _} and the escape character {@code !} are escaped. {@code ESCAPE '!'}
     * is portable across H2 (MySQL mode) and MySQL 8 without backslash literal ambiguity.
     */
    static String likePattern(String keyword) {
        String lower = keyword.toLowerCase(Locale.ROOT);
        StringBuilder out = new StringBuilder(lower.length() + 8).append('%');
        for (int i = 0; i < lower.length(); i++) {
            char c = lower.charAt(i);
            if (c == '!' || c == '%' || c == '_') out.append('!');
            out.append(c);
        }
        out.append('%');
        return out.toString();
    }
}
