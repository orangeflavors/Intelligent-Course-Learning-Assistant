package cn.icla.common;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Request validation helpers with stable field error codes:
 * REQUIRED / INVALID / TOO_SHORT / TOO_LONG / NOT_ALLOWED.
 */
public final class Validate {
    private Validate() {}

    public static Map<String, Object> issue(String field, String code, String message) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("field", field);
        m.put("code", code);
        m.put("message", message);
        return m;
    }

    public static ApiException fail(String field, String code, String message) {
        return ApiException.validationField(field, code, message);
    }

    public static ApiException fail(List<Map<String, Object>> issues) {
        return ApiException.validationFields(issues);
    }

    public static boolean present(Map<String, Object> body, String field) {
        return body != null && body.containsKey(field) && body.get(field) != null;
    }

    public static String rawString(Map<String, Object> body, String field) {
        if (body == null || body.get(field) == null) return null;
        Object v = body.get(field);
        if (!(v instanceof String s)) throw fail(field, "INVALID", "该字段必须为字符串。");
        return s;
    }

    /** Trimmed single-line text with control-character and code-point length checks. */
    public static String text(Map<String, Object> body, String field, int min, int max) {
        return textValue(body == null ? null : body.get(field), field, min, max, false, true);
    }

    public static String optionalText(Map<String, Object> body, String field, int max) {
        if (body == null || !body.containsKey(field) || body.get(field) == null) return null;
        return textValue(body.get(field), field, 1, max, false, true);
    }

    /** Descriptions allow newlines and empty string. Missing/null -> null. */
    public static String description(Map<String, Object> body, String field, int max) {
        if (body == null || !body.containsKey(field) || body.get(field) == null) return null;
        Object v = body.get(field);
        if (!(v instanceof String s)) throw fail(field, "INVALID", "该字段必须为字符串。");
        String t = s.trim();
        if (Text.hasForbiddenControl(t, true)) throw fail(field, "NOT_ALLOWED", "该字段包含不允许的控制字符。");
        if (Text.cpLength(t) > max) throw fail(field, "TOO_LONG", "该字段长度不能超过 " + max + " 个字符。");
        return t;
    }

    public static String textValue(Object value, String field, int min, int max, boolean allowNewlines, boolean trim) {
        if (value == null) throw fail(field, "REQUIRED", "该字段为必填项。");
        if (!(value instanceof String s)) throw fail(field, "INVALID", "该字段必须为字符串。");
        String t = trim ? s.trim() : s;
        if (t.isEmpty() || Text.cpLength(t) < min) {
            throw fail(field, t.isEmpty() ? "REQUIRED" : "TOO_SHORT", "该字段长度不能少于 " + Math.max(1, min) + " 个字符。");
        }
        if (Text.hasForbiddenControl(t, allowNewlines)) throw fail(field, "NOT_ALLOWED", "该字段包含不允许的控制字符。");
        if (Text.cpLength(t) > max) throw fail(field, "TOO_LONG", "该字段长度不能超过 " + max + " 个字符。");
        return t;
    }

    public static String uuid(Object value, String field) {
        if (value == null) throw fail(field, "REQUIRED", "该字段为必填项。");
        if (!(value instanceof String s) || Ids.uuidOrNull(s) == null) {
            throw fail(field, "INVALID", "该字段必须为合法的 UUID。");
        }
        return Ids.uuidOrNull(s);
    }

    public static List<String> uuidList(Object value, String field, int min, int max) {
        if (value == null) return List.of();
        if (!(value instanceof List<?> raw)) throw fail(field, "INVALID", "该字段必须为 UUID 数组。");
        Set<String> seen = new LinkedHashSet<>();
        for (Object x : raw) {
            if (!(x instanceof String s) || Ids.uuidOrNull(s) == null) {
                throw fail(field, "INVALID", "该字段必须为合法的 UUID 数组。");
            }
            seen.add(Ids.uuidOrNull(s));
        }
        if (seen.size() < min || seen.size() > max) {
            throw fail(field, "INVALID", "该字段的元素数量须在 " + min + " 到 " + max + " 之间。");
        }
        return new ArrayList<>(seen);
    }

    public static int integer(Object value, String field, int min, int max, int defaultValue) {
        if (value == null) return defaultValue;
        if (!(value instanceof Number n)) throw fail(field, "INVALID", "该字段必须为整数。");
        double d = n.doubleValue();
        if (d != Math.rint(d) || d < Long.MIN_VALUE || d > Long.MAX_VALUE) {
            throw fail(field, "INVALID", "该字段必须为整数。");
        }
        long l = n.longValue();
        if (l < min || l > max) throw fail(field, "INVALID", "该字段取值超出允许范围。");
        return (int) l;
    }

    public static Boolean booleanValue(Object value, String field) {
        if (value == null) return null;
        if (!(value instanceof Boolean b)) throw fail(field, "INVALID", "该字段必须为布尔值。");
        return b;
    }

    public static boolean booleanValue(Map<String, Object> body, String field, boolean defaultValue) {
        if (body == null || !body.containsKey(field) || body.get(field) == null) return defaultValue;
        return booleanValue(body.get(field), field);
    }

    public static int queryInt(Map<String, String> params, String name, int min, int max, int defaultValue) {
        String raw = params == null ? null : params.get(name);
        if (raw == null || raw.isBlank()) return defaultValue;
        try {
            int v = Integer.parseInt(raw.trim());
            if (v < min || v > max) throw fail(name, "INVALID", "参数取值超出允许范围。");
            return v;
        } catch (NumberFormatException e) {
            throw fail(name, "INVALID", "参数必须为整数。");
        }
    }

    public static PageArgs page(Map<String, String> params, int defaultSize, int maxSize) {
        int page = queryInt(params, "page", 1, 100000, 1);
        int size = queryInt(params, "pageSize", 1, maxSize, defaultSize);
        return new PageArgs(page, size);
    }

    public static String keyword(Map<String, String> params) {
        if (params == null) return null;
        String k = params.get("keyword");
        if (k == null) return null;
        k = k.trim();
        if (k.isEmpty()) return null;
        if (Text.cpLength(k) > 100) throw fail("keyword", "TOO_LONG", "关键词不能超过 100 个字符。");
        return k;
    }

    public static String queryEnum(Map<String, String> params, String name, Set<String> allowed) {
        if (params == null) return null;
        String raw = params.get(name);
        if (raw == null || raw.isEmpty()) return null;
        if (!allowed.contains(raw)) throw fail(name, "INVALID", "不支持的枚举值。");
        return raw;
    }

    public static void requireAtLeastOne(Map<String, Object> body, String... fields) {
        for (String f : fields) {
            if (body != null && body.containsKey(f) && body.get(f) != null) return;
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("field", fields.length == 0 ? "body" : fields[0]);
        m.put("code", "REQUIRED");
        m.put("message", "至少需要提供一个可修改字段。");
        throw ApiException.validationFields(List.of(m));
    }
}
