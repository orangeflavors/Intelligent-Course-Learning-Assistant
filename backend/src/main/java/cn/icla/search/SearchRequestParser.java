package cn.icla.search;

import cn.icla.common.ApiException;
import cn.icla.common.Ids;
import cn.icla.common.Text;
import cn.icla.common.Validate;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Strict, closed-structure F1 request validation. Every issue is reported as 422 VALIDATION_FAILED
 * with a stable {@code details.fields} entry. Semantic filter checks (course membership, published
 * state) belong to the allow-list builder and use SEARCH_FILTER_INVALID instead.
 */
public final class SearchRequestParser {
    public static final Set<String> ALLOWED_FIELDS = Set.of(
            "query", "kbIds", "materialIds", "fileTypes", "page", "pageSize");
    public static final Set<String> FILE_TYPES = Set.of("PDF", "DOCX", "PPTX", "TXT", "MARKDOWN");

    public static final int MAX_QUERY_CODE_POINTS = 300;
    public static final int MAX_KB_IDS = 20;
    public static final int MAX_MATERIAL_IDS = 100;
    public static final int MAX_FILE_TYPES = 5;
    public static final int MAX_PAGE_SIZE = 20;
    public static final int MAX_PAGE_WINDOW = 100;
    public static final int DEFAULT_PAGE = 1;
    public static final int DEFAULT_PAGE_SIZE = 10;

    private SearchRequestParser() {}

    public static SearchRequest parse(Map<String, Object> body) {
        if (body == null) throw ApiException.badRequest("BAD_REQUEST", "请求体不能为空。");
        List<Map<String, Object>> issues = new ArrayList<>();

        for (String key : body.keySet()) {
            if (!ALLOWED_FIELDS.contains(key)) {
                issues.add(Validate.issue(key, "NOT_ALLOWED", "不支持的请求字段。"));
            }
        }

        String query = parseQuery(body.get("query"), issues);
        List<String> kbIds = parseUuidList(body, "kbIds", MAX_KB_IDS, issues);
        List<String> materialIds = parseUuidList(body, "materialIds", MAX_MATERIAL_IDS, issues);
        List<String> fileTypes = parseFileTypes(body, issues);

        Integer page = parseInteger(body, "page", issues);
        Integer pageSize = parseInteger(body, "pageSize", issues);
        if (page != null && (page < 1)) {
            issues.add(Validate.issue("page", "INVALID", "该字段取值必须大于等于 1。"));
            page = null;
        }
        if (pageSize != null && (pageSize < 1 || pageSize > MAX_PAGE_SIZE)) {
            issues.add(Validate.issue("pageSize", "INVALID", "该字段取值须在 1 到 20 之间。"));
            pageSize = null;
        }
        // Defaults participate in the product check (page=11 with omitted pageSize -> 11*10).
        boolean pageUsable = !body.containsKey("page") || page != null;
        boolean pageSizeUsable = !body.containsKey("pageSize") || pageSize != null;
        int effectivePage = page == null ? DEFAULT_PAGE : page;
        int effectivePageSize = pageSize == null ? DEFAULT_PAGE_SIZE : pageSize;
        if (pageUsable && pageSizeUsable && (long) effectivePage * effectivePageSize > MAX_PAGE_WINDOW) {
            String msg = "page 与 pageSize 的乘积不能超过 100。";
            issues.add(Validate.issue("page", "INVALID", msg));
            issues.add(Validate.issue("pageSize", "INVALID", msg));
        }

        if (!issues.isEmpty()) throw ApiException.validationFields(issues);

        return new SearchRequest(
                query,
                kbIds,
                materialIds,
                fileTypes,
                page == null ? DEFAULT_PAGE : page,
                pageSize == null ? DEFAULT_PAGE_SIZE : pageSize
        );
    }

    /**
     * Unicode-aware trim: Character.isWhitespace covers ASCII / ideographic space and line breaks;
     * isSpaceChar additionally covers no-break spaces. Only leading/trailing whitespace is removed.
     */
    public static String stripWhitespace(String s) {
        if (s == null || s.isEmpty()) return "";
        int start = 0;
        int end = s.length();
        while (start < end) {
            int cp = s.codePointAt(start);
            if (!isTrimmable(cp)) break;
            start += Character.charCount(cp);
        }
        while (end > start) {
            int cp = s.codePointBefore(end);
            if (!isTrimmable(cp)) break;
            end -= Character.charCount(cp);
        }
        return s.substring(start, end);
    }

    private static boolean isTrimmable(int cp) {
        return Character.isWhitespace(cp) || Character.isSpaceChar(cp);
    }

    private static String parseQuery(Object value, List<Map<String, Object>> issues) {
        if (value == null) {
            issues.add(Validate.issue("query", "REQUIRED", "该字段为必填项。"));
            return null;
        }
        if (!(value instanceof String raw)) {
            issues.add(Validate.issue("query", "INVALID", "该字段必须为字符串。"));
            return null;
        }
        String trimmed = stripWhitespace(raw);
        if (trimmed.isEmpty()) {
            issues.add(Validate.issue("query", "REQUIRED", "该字段不能为空。"));
            return null;
        }
        if (hasForbiddenControl(trimmed)) {
            issues.add(Validate.issue("query", "NOT_ALLOWED", "该字段包含不允许的控制字符。"));
            return null;
        }
        if (Text.cpLength(trimmed) > MAX_QUERY_CODE_POINTS) {
            issues.add(Validate.issue("query", "TOO_LONG", "该字段长度不能超过 300 个字符。"));
            return null;
        }
        return trimmed;
    }

    /** ISO control characters (including NUL, tabs and line breaks) and invisible bidi/BOM marks. */
    static boolean hasForbiddenControl(String s) {
        int i = 0;
        while (i < s.length()) {
            int cp = s.codePointAt(i);
            i += Character.charCount(cp);
            if (Character.isISOControl(cp)) return true;
            if (cp == 0xFEFF || cp == 0x200B) return true;
            if (cp >= 0x202A && cp <= 0x202E) return true;
            if (cp >= 0x2066 && cp <= 0x2069) return true;
        }
        return false;
    }

    private static List<String> parseUuidList(Map<String, Object> body, String field, int max,
                                               List<Map<String, Object>> issues) {
        if (!body.containsKey(field)) return List.of();
        Object value = body.get(field);
        if (value == null) {
            issues.add(Validate.issue(field, "INVALID", "该字段不能为 null。"));
            return List.of();
        }
        if (!(value instanceof List<?> raw)) {
            issues.add(Validate.issue(field, "INVALID", "该字段必须为 UUID 数组。"));
            return List.of();
        }
        LinkedHashSet<String> seen = new LinkedHashSet<>();
        for (Object item : raw) {
            if (!(item instanceof String s)) {
                issues.add(Validate.issue(field, "INVALID", "该字段元素必须为合法的 UUID。"));
                return List.of();
            }
            String canonical = Ids.uuidOrNull(s);
            if (canonical == null) {
                issues.add(Validate.issue(field, "INVALID", "该字段元素必须为合法的 UUID。"));
                return List.of();
            }
            seen.add(canonical);
        }
        if (seen.size() > max) {
            issues.add(Validate.issue(field, "INVALID", "该字段的元素数量不能超过 " + max + " 个。"));
            return List.of();
        }
        return List.copyOf(seen);
    }

    private static List<String> parseFileTypes(Map<String, Object> body, List<Map<String, Object>> issues) {
        String field = "fileTypes";
        if (!body.containsKey(field)) return List.of();
        Object value = body.get(field);
        if (value == null) {
            issues.add(Validate.issue(field, "INVALID", "该字段不能为 null。"));
            return List.of();
        }
        if (!(value instanceof List<?> raw)) {
            issues.add(Validate.issue(field, "INVALID", "该字段必须为字符串数组。"));
            return List.of();
        }
        LinkedHashSet<String> seen = new LinkedHashSet<>();
        for (Object item : raw) {
            if (!(item instanceof String s) || !FILE_TYPES.contains(s)) {
                issues.add(Validate.issue(field, "INVALID", "该字段包含不支持的枚举值。"));
                return List.of();
            }
            seen.add(s);
        }
        if (seen.size() > MAX_FILE_TYPES) {
            issues.add(Validate.issue(field, "INVALID", "该字段的元素数量不能超过 5 个。"));
            return List.of();
        }
        return List.copyOf(seen);
    }

    private static Integer parseInteger(Map<String, Object> body, String field,
                                        List<Map<String, Object>> issues) {
        if (!body.containsKey(field)) return null;
        Object value = body.get(field);
        if (value == null) {
            issues.add(Validate.issue(field, "INVALID", "该字段不能为 null。"));
            return null;
        }
        Long integral = toIntegral(value);
        if (integral == null || integral < Integer.MIN_VALUE || integral > Integer.MAX_VALUE) {
            issues.add(Validate.issue(field, "INVALID", "该字段必须为整数。"));
            return null;
        }
        return integral.intValue();
    }

    private static Long toIntegral(Object v) {
        if (v instanceof Integer || v instanceof Long || v instanceof Short || v instanceof Byte) {
            return ((Number) v).longValue();
        }
        if (v instanceof BigInteger bi) {
            try {
                return bi.longValueExact();
            } catch (ArithmeticException e) {
                return null;
            }
        }
        return null;
    }
}
