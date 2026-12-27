package cn.icla.auth;

import cn.icla.common.ApiException;
import cn.icla.common.Text;
import cn.icla.common.Validate;
import cn.icla.security.PasswordService;

import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Request field parsing for the auth endpoints. Field errors are 422 VALIDATION_FAILED with
 * {@code details.fields}; password-rule breaches use the dedicated PASSWORD_POLICY_VIOLATION.
 */
final class AuthValidation {
    private static final Pattern USERNAME = Pattern.compile("[A-Za-z0-9_.-]{4,32}");

    private AuthValidation() {}

    /** A1 username: 4-32 chars [A-Za-z0-9_.-], trimmed; the caller lower-cases for uniqueness. */
    static String username(Map<String, Object> body) {
        String t = requiredString(body, "username", "用户名").trim();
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

    /** A1 display name: 1-30 code points, trimmed, no control characters. */
    static String displayName(Map<String, Object> body) {
        String t = requiredString(body, "displayName", "显示名").trim();
        if (t.isEmpty()) throw Validate.fail("displayName", "REQUIRED", "显示名为必填项。");
        if (Text.hasForbiddenControl(t, false) || hasIsoControl(t)) {
            throw Validate.fail("displayName", "NOT_ALLOWED", "显示名包含不允许的控制字符。");
        }
        if (Text.cpLength(t) > 30) {
            throw Validate.fail("displayName", "TOO_LONG", "显示名不能超过 30 个字符。");
        }
        return t;
    }

    /** Present, non-null string without trimming (passwords must not be silently modified). */
    static String requiredString(Map<String, Object> body, String field, String label) {
        Object raw = body == null ? null : body.get(field);
        if (raw == null) throw Validate.fail(field, "REQUIRED", label + "为必填项。");
        if (!(raw instanceof String s)) throw Validate.fail(field, "INVALID", label + "必须为字符串。");
        return s;
    }

    /**
     * Applies the shared P0 password policy (8-64 code points, at least one letter and one
     * digit) plus a strict control-character rejection. The common helper tolerates tab, which
     * A1/A6 forbid, so any ISO control is rejected here before delegating to PasswordService.
     */
    static String passwordPolicy(String password, PasswordService passwords) {
        if (hasIsoControl(password)) {
            throw ApiException.unprocessable("PASSWORD_POLICY_VIOLATION", "密码包含不允许的控制字符。");
        }
        passwords.requirePolicy(password);
        return password;
    }

    static boolean hasIsoControl(String s) {
        if (s == null) return false;
        for (int i = 0; i < s.length(); ) {
            int cp = s.codePointAt(i);
            i += Character.charCount(cp);
            if (Character.isISOControl(cp)) return true;
        }
        return false;
    }

    static String normalizeUsername(String username) {
        return username == null ? "" : username.trim().toLowerCase(Locale.ROOT);
    }
}
