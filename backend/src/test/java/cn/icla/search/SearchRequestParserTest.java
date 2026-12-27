package cn.icla.search;

import cn.icla.common.ApiException;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SearchRequestParserTest {
    private static final String UUID_A = "0190c0de-0101-7000-8000-000000000101";
    private static final String UUID_B = "0190c0de-0102-7000-8000-000000000102";

    private static Map<String, Object> body(Object... pairs) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i < pairs.length; i += 2) m.put((String) pairs[i], pairs[i + 1]);
        return m;
    }

    private static ApiException invalid(Map<String, Object> body) {
        ApiException ex = assertThrows(ApiException.class, () -> SearchRequestParser.parse(body));
        assertEquals(422, ex.status().value());
        assertEquals("VALIDATION_FAILED", ex.code());
        assertNotNull(ex.details());
        return ex;
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> fields(ApiException ex) {
        Map<String, Object> details = (Map<String, Object>) ex.details();
        return (List<Map<String, Object>>) details.get("fields");
    }

    private static Map<String, Object> field(ApiException ex, String name) {
        return fields(ex).stream().filter(f -> name.equals(f.get("field"))).findFirst().orElse(null);
    }

    @Test
    void minimalRequestAppliesDefaultsAndTrimsQuery() {
        SearchRequest r = SearchRequestParser.parse(body("query", "  过程考核成绩  "));
        assertEquals("过程考核成绩", r.query());
        assertEquals(1, r.page());
        assertEquals(10, r.pageSize());
        assertTrue(r.kbIds().isEmpty());
        assertTrue(r.materialIds().isEmpty());
        assertTrue(r.fileTypes().isEmpty());
    }

    @Test
    void unicodeWhitespaceIsTrimmedAtBothEnds() {
        SearchRequest r = SearchRequestParser.parse(body("query", "\u3000\u00a0过程考核成绩\u3000"));
        assertEquals("过程考核成绩", r.query());
        assertEquals("abc", SearchRequestParser.stripWhitespace("\t abc \n"));
        assertEquals("", SearchRequestParser.stripWhitespace(" \u3000 "));
    }

    @Test
    void queryLengthIsMeasuredInUnicodeCodePoints() {
        String emoji300 = "😀".repeat(300);
        assertEquals(300, emoji300.codePointCount(0, emoji300.length()));
        assertEquals(emoji300, SearchRequestParser.parse(body("query", emoji300)).query());
        ApiException ex = invalid(body("query", "😀".repeat(301)));
        assertEquals("TOO_LONG", field(ex, "query").get("code"));

        assertEquals("a".repeat(300), SearchRequestParser.parse(body("query", "a".repeat(300))).query());
        assertNotNull(field(invalid(body("query", "a".repeat(301))), "query"));
    }

    @Test
    void queryTypeEmptyAndControlCharacterValidation() {
        assertEquals("REQUIRED", field(invalid(body()), "query").get("code"));
        assertEquals("REQUIRED", field(invalid(body("query", null)), "query").get("code"));
        assertEquals("REQUIRED", field(invalid(body("query", "   \u3000 ")), "query").get("code"));
        assertEquals("INVALID", field(invalid(body("query", 123)), "query").get("code"));
        assertEquals("INVALID", field(invalid(body("query", List.of("x"))), "query").get("code"));
        assertEquals("NOT_ALLOWED", field(invalid(body("query", "abc\u0000")), "query").get("code"));
        assertEquals("NOT_ALLOWED", field(invalid(body("query", "a\nb")), "query").get("code"));
        assertEquals("NOT_ALLOWED", field(invalid(body("query", "a\tb")), "query").get("code"));
        assertEquals("NOT_ALLOWED", field(invalid(body("query", "a\u202Eb")), "query").get("code"));
        // Leading/trailing whitespace (including line breaks) is trimmed before checks.
        assertEquals("abc", SearchRequestParser.parse(body("query", "\nabc\n")).query());
    }

    @Test
    void unknownFieldIsRejectedWithNotAllowed() {
        ApiException ex = invalid(body("query", "成绩", "foo", "bar"));
        Map<String, Object> f = field(ex, "foo");
        assertNotNull(f);
        assertEquals("NOT_ALLOWED", f.get("code"));
        assertEquals(1, fields(ex).size());
        // Attempts to smuggle server-side fields are rejected rather than ignored.
        for (String sneaky : List.of("courseId", "versionId", "status", "pageSizeX", "topK")) {
            assertNotNull(field(invalid(body("query", "成绩", sneaky, 1)), sneaky), sneaky);
        }
    }

    @Test
    void uuidListsAreValidatedDeduplicatedAndCanonicalised() {
        SearchRequest r = SearchRequestParser.parse(body(
                "query", "成绩",
                "kbIds", List.of(UUID_A, UUID_A.toUpperCase(), UUID_B),
                "materialIds", List.of(UUID_B, UUID_B)));
        assertEquals(List.of(UUID_A, UUID_B), r.kbIds());
        assertEquals(List.of(UUID_B), r.materialIds());
        assertTrue(SearchRequestParser.parse(body("query", "成绩", "kbIds", List.of())).kbIds().isEmpty());
        assertTrue(SearchRequestParser.parse(body("query", "成绩", "fileTypes", List.of())).fileTypes().isEmpty());

        assertEquals("INVALID", field(invalid(body("query", "成绩", "kbIds", "x")), "kbIds").get("code"));
        assertEquals("INVALID", field(invalid(body("query", "成绩", "kbIds", null)), "kbIds").get("code"));
        assertEquals("INVALID", field(invalid(body("query", "成绩", "kbIds", List.of("not-a-uuid"))), "kbIds").get("code"));
        assertEquals("INVALID", field(invalid(body("query", "成绩", "kbIds", List.of(123))), "kbIds").get("code"));
        assertEquals("INVALID", field(invalid(body("query", "成绩", "materialIds", Arrays.asList(UUID_A, null))), "materialIds").get("code"));

        List<String> many = new ArrayList<>();
        for (int i = 0; i < 21; i++) many.add(String.format("0190c0de-0000-7000-8000-%012d", i));
        assertEquals("INVALID", field(invalid(body("query", "成绩", "kbIds", many)), "kbIds").get("code"));
        // 25 raw entries that deduplicate to one are fine ("按首次出现去重" then count).
        assertEquals(1, SearchRequestParser.parse(body("query", "成绩", "kbIds",
                java.util.Collections.nCopies(25, UUID_A))).kbIds().size());

        List<String> manyMaterials = new ArrayList<>();
        for (int i = 0; i < 101; i++) manyMaterials.add(String.format("0190c0de-0000-7000-8000-%012d", i));
        assertEquals("INVALID", field(invalid(body("query", "成绩", "materialIds", manyMaterials)), "materialIds").get("code"));
        manyMaterials.remove(100);
        assertEquals(100, SearchRequestParser.parse(body("query", "成绩", "materialIds", manyMaterials)).materialIds().size());
    }

    @Test
    void fileTypesAreStrictCaseSensitiveEnumsDeduplicated() {
        SearchRequest r = SearchRequestParser.parse(body("query", "成绩",
                "fileTypes", List.of("PDF", "DOCX", "PDF", "MARKDOWN", "PPTX", "TXT")));
        assertEquals(List.of("PDF", "DOCX", "MARKDOWN", "PPTX", "TXT"), r.fileTypes());
        assertEquals("INVALID", field(invalid(body("query", "成绩", "fileTypes", List.of("pdf"))), "fileTypes").get("code"));
        assertEquals("INVALID", field(invalid(body("query", "成绩", "fileTypes", List.of("XLSX"))), "fileTypes").get("code"));
        assertEquals("INVALID", field(invalid(body("query", "成绩", "fileTypes", "PDF")), "fileTypes").get("code"));
        assertEquals("INVALID", field(invalid(body("query", "成绩", "fileTypes", null)), "fileTypes").get("code"));
    }

    @Test
    void pageAndPageSizeBounds() {
        SearchRequest r = SearchRequestParser.parse(body("query", "成绩",
                "kbIds", List.of(UUID_A), "materialIds", List.of(UUID_B), "fileTypes", List.of("PDF"),
                "page", 5, "pageSize", 20));
        assertEquals(5, r.page());
        assertEquals(20, r.pageSize());
        assertEquals(10, SearchRequestParser.parse(body("query", "成绩", "page", 10, "pageSize", 10)).page());
        assertEquals(20, SearchRequestParser.parse(body("query", "成绩", "page", 1, "pageSize", 20)).pageSize());

        assertEquals("INVALID", field(invalid(body("query", "成绩", "page", 0)), "page").get("code"));
        assertEquals("INVALID", field(invalid(body("query", "成绩", "page", -1)), "page").get("code"));
        assertEquals("INVALID", field(invalid(body("query", "成绩", "page", "1")), "page").get("code"));
        assertEquals("INVALID", field(invalid(body("query", "成绩", "page", 1.5)), "page").get("code"));
        assertEquals("INVALID", field(invalid(body("query", "成绩", "page", 1.0)), "page").get("code"));
        assertEquals("INVALID", field(invalid(body("query", "成绩", "page", null)), "page").get("code"));
        assertEquals("INVALID", field(invalid(body("query", "成绩", "page", 9999999999L)), "page").get("code"));
        assertEquals("INVALID", field(invalid(body("query", "成绩", "pageSize", 21)), "pageSize").get("code"));
        assertEquals("INVALID", field(invalid(body("query", "成绩", "pageSize", 0)), "pageSize").get("code"));
        assertEquals("INVALID", field(invalid(body("query", "成绩", "pageSize", "10")), "pageSize").get("code"));
        assertEquals("INVALID", field(invalid(body("query", "成绩", "pageSize", null)), "pageSize").get("code"));
    }

    @Test
    void pageTimesPageSizeMustNotExceed100() {
        ApiException ex = invalid(body("query", "成绩", "page", 11, "pageSize", 10));
        assertNotNull(field(ex, "page"));
        assertNotNull(field(ex, "pageSize"));
        assertEquals("INVALID", field(ex, "page").get("code"));

        ApiException ex2 = invalid(body("query", "成绩", "page", 6, "pageSize", 20));
        assertNotNull(field(ex2, "page"));
        assertNotNull(field(ex2, "pageSize"));

        assertEquals(100, SearchRequestParser.parse(body("query", "成绩", "page", 10, "pageSize", 10)).page() * 10);
        assertEquals(100, SearchRequestParser.parse(body("query", "成绩", "page", 5, "pageSize", 20)).page() * 20);
        // Defaults are applied before the product check: page=11, pageSize omitted -> 110.
        assertNotNull(field(invalid(body("query", "成绩", "page", 11)), "page"));
    }

    @Test
    void validationIssuesAccumulateAcrossFields() {
        ApiException ex = invalid(body("query", "", "page", 0, "bogus", true, "fileTypes", List.of("BAD")));
        Map<String, Boolean> present = new LinkedHashMap<>();
        for (Map<String, Object> f : fields(ex)) present.put(String.valueOf(f.get("field")), true);
        assertTrue(present.containsKey("query"));
        assertTrue(present.containsKey("page"));
        assertTrue(present.containsKey("bogus"));
        assertTrue(present.containsKey("fileTypes"));
    }

    @Test
    void nullBodyIsABadRequestNotValidationFailure() {
        ApiException ex = assertThrows(ApiException.class, () -> SearchRequestParser.parse(null));
        assertEquals(400, ex.status().value());
        assertEquals("BAD_REQUEST", ex.code());
        assertNull(ex.details());
    }

    @Test
    void contentTypesAreAcceptedOnlyWhenJson() {
        assertTrue(SearchService.isJsonContentType("application/json"));
        assertTrue(SearchService.isJsonContentType("application/json; charset=UTF-8"));
        assertTrue(SearchService.isJsonContentType("Application/JSON;charset=utf-8"));
        assertTrue(SearchService.isJsonContentType("application/problem+json"));
        assertFalse(SearchService.isJsonContentType(null));
        assertFalse(SearchService.isJsonContentType("text/plain"));
        assertFalse(SearchService.isJsonContentType("application/x-www-form-urlencoded"));
        assertFalse(SearchService.isJsonContentType("multipart/form-data"));
    }
}
