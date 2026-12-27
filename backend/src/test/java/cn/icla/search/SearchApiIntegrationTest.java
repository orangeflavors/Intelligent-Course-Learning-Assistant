package cn.icla.search;

import cn.icla.common.Json;
import cn.icla.common.Text;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * F1/F2 integration tests against a real (in-memory H2, MySQL mode) Flyway schema with real
 * services and a standalone MockMvc + GlobalExceptionHandler. No Spring context is started.
 */
class SearchApiIntegrationTest {
    private SearchTestFixture fx;

    private static final String M1 = id(101);
    private static final String V1 = id(111);
    private static final String B1 = "build-v1";
    private static final String C1 = id(1001);
    private static final String C2 = id(1002);
    private static final String C3 = id(1003);
    private static final String C4 = id(1004);
    private static final String M2 = id(102);
    private static final String V2 = id(112);
    private static final String B2 = "build-v2";
    private static final String D1 = id(1011);
    private static final String D2 = id(1012);

    private static final String T1 = "考核成绩由过程考核与期末考试两部分组成，均按百分制计。";
    private static final String T2 = "课程总评成绩 = 过程考核成绩 × 40% + 期末考试成绩 × 60%。";
    private static final String T3 = "过程考核成绩由实验成绩与作业成绩构成，实验成绩占过程考核的 60%。";
    private static final String T4 = "课程总评成绩按百分制计，60 分及以上为合格，不设其他修正项。";
    private static final String T5 = "快速排序是一种分治排序算法，平均时间复杂度为 O(n log n)。";
    private static final String T6 = "快速排序通过一趟划分将待排序列分成独立的两部分，再递归排序。";

    private static String id(int n) {
        return SearchTestFixture.id(n);
    }

    private static Map<String, Object> body(Object... kv) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) m.put((String) kv[i], kv[i + 1]);
        return m;
    }

    @BeforeEach
    void setUp() {
        fx = new SearchTestFixture();
        fx.seedBaseCourse();
        fx.kb(SearchTestFixture.KB_A, SearchTestFixture.COURSE_ID, "课程资料");
        fx.kb(SearchTestFixture.KB_B, SearchTestFixture.COURSE_ID, "考核资料");
        fx.course(SearchTestFixture.OTHER_COURSE_ID, SearchTestFixture.OUTSIDER_ID, "ACTIVE");
        fx.kb(SearchTestFixture.KB_OTHER, SearchTestFixture.OTHER_COURSE_ID, "他课资料");
        fx.course(SearchTestFixture.DISABLED_COURSE_ID, SearchTestFixture.TEACHER_ID, "DISABLED");
        fx.member(SearchTestFixture.DISABLED_COURSE_ID, SearchTestFixture.STUDENT_ID, "STUDENT");
    }

    @AfterEach
    void tearDown() {
        fx.logout();
    }

    private void seedStandard() {
        fx.material(M1, SearchTestFixture.COURSE_ID, SearchTestFixture.KB_A, "课程考核办法", "PUBLISHED", V1);
        fx.version(V1, M1, 1, "PDF", "PUBLISHED", B1, SearchTestFixture.SPACE);
        fx.pdfChunk(C1, V1, 1, T1, B1, SearchTestFixture.SPACE, 1, "第 1 页");
        fx.pdfChunk(C2, V1, 2, T2, B1, SearchTestFixture.SPACE, 2, "第 2 页");
        fx.pdfChunk(C3, V1, 3, T3, B1, SearchTestFixture.SPACE, 3, "第 3 页");
        fx.pdfChunk(C4, V1, 4, T4, B1, SearchTestFixture.SPACE, 4, "第 4 页");

        fx.material(M2, SearchTestFixture.COURSE_ID, SearchTestFixture.KB_B, "实验评分细则", "PUBLISHED", V2);
        fx.version(V2, M2, 1, "DOCX", "PUBLISHED", B2, SearchTestFixture.SPACE);
        fx.docxChunk(D1, V2, 1, T5, B2, SearchTestFixture.SPACE, 1, 2,
                "[\"第3章 排序算法\",\"3.2 快速排序\"]", "段落 1–2 · 3.2 快速排序");
        fx.docxChunk(D2, V2, 2, T6, B2, SearchTestFixture.SPACE, 3, 3,
                "[\"第3章 排序算法\",\"3.2 快速排序\"]", "段落 3 · 3.2 快速排序");
    }

    private ResultActions postSearch(String courseId, Map<String, Object> body) throws Exception {
        return fx.mockMvc.perform(post("/api/v1/courses/{courseId}/search", courseId)
                .contentType(MediaType.APPLICATION_JSON)
                .content(Json.write(body)));
    }

    private ResultActions getSource(String courseId, String chunkId) throws Exception {
        return fx.mockMvc.perform(get("/api/v1/courses/{courseId}/search/sources/{chunkId}", courseId, chunkId));
    }

    private static JsonNode json(MvcResult result) throws Exception {
        return Json.mapper().readTree(result.getResponse().getContentAsString(StandardCharsets.UTF_8));
    }

    private static JsonNode item(JsonNode root, String chunkId) {
        for (JsonNode it : root.path("items")) {
            if (chunkId.equals(it.path("chunkId").asText())) return it;
        }
        return null;
    }

    private static JsonNode fieldError(JsonNode error, String field) {
        for (JsonNode f : error.path("details").path("fields")) {
            if (field.equals(f.path("field").asText())) return f;
        }
        return null;
    }

    private void expectFilterInvalid(Map<String, Object> request, String category, String secretId) throws Exception {
        MvcResult res = postSearch(SearchTestFixture.COURSE_ID, request)
                .andExpect(status().isUnprocessableEntity()).andReturn();
        String raw = res.getResponse().getContentAsString(StandardCharsets.UTF_8);
        JsonNode err = Json.mapper().readTree(raw);
        assertEquals("SEARCH_FILTER_INVALID", err.path("code").asText());
        assertEquals("筛选条件无效，请刷新可选范围后重试。", err.path("message").asText());
        assertFalse(err.path("retryable").asBoolean());
        JsonNode invalid = err.path("details").path("invalidFilters");
        assertEquals(1, invalid.size());
        assertEquals(category, invalid.get(0).asText());
        if (secretId != null) assertFalse(raw.contains(secretId), "error must not echo the offending id");
        assertFalse(raw.contains("过程考核") || raw.contains("快速排序"), "no content in errors");
    }

    // ------------------------------------------------------------------ F1 happy path

    @Test
    void f1HappyPathContractFieldsAndCodePointHighlights() throws Exception {
        fx.loginStudent();
        seedStandard();

        MvcResult res = postSearch(SearchTestFixture.COURSE_ID, body("query", "  过程考核成绩  ", "pageSize", 10))
                .andExpect(status().isOk()).andReturn();
        JsonNode root = json(res);
        String raw = res.getResponse().getContentAsString(StandardCharsets.UTF_8);

        assertEquals("过程考核成绩", root.path("query").asText(), "query must echo trimmed original, not expansions");
        assertEquals(1, root.path("page").asInt());
        assertEquals(10, root.path("pageSize").asInt());
        assertFalse(root.has("total"));
        assertFalse(root.has("score"));
        assertFalse(root.path("degraded").asBoolean());
        assertEquals(0, root.path("degradedModes").size());
        assertTrue(root.path("notice").isNull(), root.path("notice").toString());
        assertFalse(root.path("hasMore").asBoolean());
        assertTrue(res.getResponse().getHeader("Cache-Control").contains("no-store"));
        assertFalse(raw.contains("quicksort"));
        assertFalse(raw.contains("平时"));
        assertFalse(raw.contains("rrf") || raw.contains("cosine") || raw.contains("rank"));

        JsonNode items = root.path("items");
        assertTrue(items.size() >= 2 && items.size() <= 4, "items=" + items.size());
        Set<String> top2 = new HashSet<>();
        top2.add(items.get(0).path("chunkId").asText());
        top2.add(items.get(1).path("chunkId").asText());
        assertEquals(Set.of(C2, C3), top2, "the two chunks containing the full phrase should lead");

        JsonNode it = item(root, C2);
        assertNotNull(it);
        assertEquals(M1, it.path("materialId").asText());
        assertEquals("课程考核办法", it.path("materialTitle").asText());
        assertEquals(V1, it.path("versionId").asText());
        assertEquals(1, it.path("versionNo").asInt());
        assertEquals("PDF", it.path("fileType").asText());
        assertEquals(SearchTestFixture.KB_A, it.path("kbId").asText());
        assertEquals("课程资料", it.path("kbName").asText());
        JsonNode loc = it.path("locator");
        assertEquals("PDF", loc.path("type").asText());
        assertEquals(2, loc.path("pageStart").asInt());
        assertEquals(2, loc.path("pageEnd").asInt());
        assertFalse(loc.has("headingPath"));
        assertEquals("第 2 页", it.path("locatorLabel").asText());
        assertFalse(it.has("score"));

        String snippet = it.path("snippet").asText();
        assertEquals(T2, snippet);
        assertEquals(Text.cpLength(T2), Text.cpLength(snippet));
        assertFalse(it.path("truncated").asBoolean());

        JsonNode hs = it.path("highlights");
        assertTrue(hs.isArray());
        assertTrue(hs.size() >= 1 && hs.size() <= 10);
        int prevEnd = 0;
        boolean phraseFound = false;
        for (JsonNode h : hs) {
            int s = h.path("start").asInt();
            int e = h.path("end").asInt();
            assertTrue(s >= 0 && s < e && e <= Text.cpLength(snippet));
            assertTrue(s >= prevEnd, "highlights sorted and non-overlapping");
            prevEnd = e;
            if ("过程考核成绩".equals(Text.cpSubstring(snippet, s, e))) phraseFound = true;
        }
        assertTrue(phraseFound, "must highlight the merged full query phrase");
    }

    @Test
    void f1DocxLocatorHeadingPathAndHighlights() throws Exception {
        fx.loginStudent();
        seedStandard();

        MvcResult res = postSearch(SearchTestFixture.COURSE_ID,
                body("query", "快速排序", "kbIds", List.of(SearchTestFixture.KB_B)))
                .andExpect(status().isOk()).andReturn();
        JsonNode root = json(res);
        assertEquals(2, root.path("items").size());
        JsonNode it = item(root, D1);
        assertNotNull(it);
        assertEquals("DOCX", it.path("fileType").asText());
        JsonNode loc = it.path("locator");
        assertEquals("DOCX", loc.path("type").asText());
        assertEquals(1, loc.path("paragraphStart").asInt());
        assertEquals(2, loc.path("paragraphEnd").asInt());
        assertEquals(2, loc.path("headingPath").size());
        assertEquals("3.2 快速排序", loc.path("headingPath").get(1).asText());
        assertEquals("段落 1–2 · 3.2 快速排序", it.path("locatorLabel").asText());

        String snippet = it.path("snippet").asText();
        assertEquals(T5, snippet);
        boolean highlighted = false;
        for (JsonNode h : it.path("highlights")) {
            String part = Text.cpSubstring(snippet, h.path("start").asInt(), h.path("end").asInt());
            if (part.contains("快速排序")) highlighted = true;
        }
        assertTrue(highlighted);
        assertFalse(it.path("truncated").asBoolean());
    }

    // ------------------------------------------------------------------ validation & malformed input

    @Test
    void f1RequestValidationErrorCodesAndMalformedJson() throws Exception {
        fx.loginStudent();
        seedStandard();

        // unknown field
        MvcResult unknown = postSearch(SearchTestFixture.COURSE_ID, body("query", "成绩", "foo", 1))
                .andExpect(status().isUnprocessableEntity()).andReturn();
        JsonNode ue = json(unknown);
        assertEquals("VALIDATION_FAILED", ue.path("code").asText());
        assertFalse(ue.path("retryable").asBoolean());
        assertNotNull(fieldError(ue, "foo"));
        assertEquals("NOT_ALLOWED", fieldError(ue, "foo").path("code").asText());

        // missing / empty / too long / control characters
        assertNotNull(fieldError(json(postSearch(SearchTestFixture.COURSE_ID, body()).andExpect(status().isUnprocessableEntity()).andReturn()), "query"));
        JsonNode empty = json(postSearch(SearchTestFixture.COURSE_ID, body("query", "   ")).andExpect(status().isUnprocessableEntity()).andReturn());
        assertEquals("REQUIRED", fieldError(empty, "query").path("code").asText());
        JsonNode tooLong = json(postSearch(SearchTestFixture.COURSE_ID, body("query", "a".repeat(301)))
                .andExpect(status().isUnprocessableEntity()).andReturn());
        assertEquals("TOO_LONG", fieldError(tooLong, "query").path("code").asText());
        JsonNode ctrl = json(postSearch(SearchTestFixture.COURSE_ID, body("query", "成绩\u0000"))
                .andExpect(status().isUnprocessableEntity()).andReturn());
        assertEquals("NOT_ALLOWED", fieldError(ctrl, "query").path("code").asText());

        // page / pageSize boundaries
        JsonNode pageZero = json(postSearch(SearchTestFixture.COURSE_ID, body("query", "成绩", "page", 0))
                .andExpect(status().isUnprocessableEntity()).andReturn());
        assertEquals("INVALID", fieldError(pageZero, "page").path("code").asText());
        JsonNode sizeBig = json(postSearch(SearchTestFixture.COURSE_ID, body("query", "成绩", "pageSize", 21))
                .andExpect(status().isUnprocessableEntity()).andReturn());
        assertEquals("INVALID", fieldError(sizeBig, "pageSize").path("code").asText());
        JsonNode product = json(postSearch(SearchTestFixture.COURSE_ID, body("query", "成绩", "page", 11, "pageSize", 10))
                .andExpect(status().isUnprocessableEntity()).andReturn());
        assertNotNull(fieldError(product, "page"));
        assertNotNull(fieldError(product, "pageSize"));
        // defaults take part in the product check: 11 * 10 > 100
        assertNotNull(fieldError(json(postSearch(SearchTestFixture.COURSE_ID, body("query", "成绩", "page", 11))
                .andExpect(status().isUnprocessableEntity()).andReturn()), "page"));

        // structural enum/uuid errors are VALIDATION_FAILED, not SEARCH_FILTER_INVALID
        JsonNode badFilter = json(postSearch(SearchTestFixture.COURSE_ID,
                body("query", "成绩", "kbIds", List.of("not-a-uuid")))
                .andExpect(status().isUnprocessableEntity()).andReturn());
        assertEquals("VALIDATION_FAILED", badFilter.path("code").asText());
        assertEquals("INVALID", fieldError(badFilter, "kbIds").path("code").asText());
        JsonNode badEnum = json(postSearch(SearchTestFixture.COURSE_ID,
                body("query", "成绩", "fileTypes", List.of("pdf")))
                .andExpect(status().isUnprocessableEntity()).andReturn());
        assertEquals("VALIDATION_FAILED", badEnum.path("code").asText());
        assertEquals("INVALID", fieldError(badEnum, "fileTypes").path("code").asText());

        // malformed JSON -> 400 BAD_REQUEST from the global handler
        MvcResult malformed = fx.mockMvc.perform(post("/api/v1/courses/{courseId}/search", SearchTestFixture.COURSE_ID)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"query\": \"broken\""))
                .andExpect(status().isBadRequest()).andReturn();
        assertEquals("BAD_REQUEST", json(malformed).path("code").asText());
        assertFalse(json(malformed).path("requestId").asText("").isEmpty());
        assertFalse(json(malformed).path("retryable").asBoolean());

        // non-JSON Content-Type -> 400 BAD_REQUEST
        MvcResult nonJson = fx.mockMvc.perform(post("/api/v1/courses/{courseId}/search", SearchTestFixture.COURSE_ID)
                        .contentType(MediaType.TEXT_PLAIN).content("{\"query\":\"成绩\"}"))
                .andExpect(status().isBadRequest()).andReturn();
        assertEquals("BAD_REQUEST", json(nonJson).path("code").asText());

        // JSON array / missing body -> 400 BAD_REQUEST
        MvcResult array = fx.mockMvc.perform(post("/api/v1/courses/{courseId}/search", SearchTestFixture.COURSE_ID)
                        .contentType(MediaType.APPLICATION_JSON).content("[1,2,3]"))
                .andExpect(status().isBadRequest()).andReturn();
        assertEquals("BAD_REQUEST", json(array).path("code").asText());
        MvcResult noBody = fx.mockMvc.perform(post("/api/v1/courses/{courseId}/search", SearchTestFixture.COURSE_ID)
                        .contentType(MediaType.APPLICATION_JSON))
                .andExpect(status().isBadRequest()).andReturn();
        assertEquals("BAD_REQUEST", json(noBody).path("code").asText());

        // valid boundary values still work
        postSearch(SearchTestFixture.COURSE_ID,
                body("query", "成绩", "page", 5, "pageSize", 20, "fileTypes", List.of("PDF", "DOCX")))
                .andExpect(status().isOk());
        postSearch(SearchTestFixture.COURSE_ID, body("query", "a".repeat(300)))
                .andExpect(status().isOk());
        postSearch(SearchTestFixture.COURSE_ID, body("query", "😀".repeat(300)))
                .andExpect(status().isOk());
    }

    // ------------------------------------------------------------------ authorization

    @Test
    void f1AuthorizationNonMemberAdminDisabledCourse() throws Exception {
        seedStandard();
        Map<String, Object> req = body("query", "过程考核成绩");

        fx.loginOutsider();
        MvcResult outsider = postSearch(SearchTestFixture.COURSE_ID, req).andExpect(status().isNotFound()).andReturn();
        assertEquals("RESOURCE_NOT_FOUND", json(outsider).path("code").asText());
        // unknown course (as a logged-in student)
        fx.loginStudent();
        MvcResult unknown = postSearch(id(9999), req).andExpect(status().isNotFound()).andReturn();
        assertEquals("RESOURCE_NOT_FOUND", json(unknown).path("code").asText());

        fx.loginAdmin();
        MvcResult admin = postSearch(SearchTestFixture.COURSE_ID, req).andExpect(status().isForbidden()).andReturn();
        assertEquals("FORBIDDEN", json(admin).path("code").asText());
        assertFalse(admin.getResponse().getContentAsString(StandardCharsets.UTF_8).contains("过程考核"));

        fx.loginStudent();
        MvcResult disabled = postSearch(SearchTestFixture.DISABLED_COURSE_ID, req)
                .andExpect(status().isForbidden()).andReturn();
        assertEquals("COURSE_DISABLED", json(disabled).path("code").asText());

        // non-member on a disabled course is still 404 (not 403)
        fx.loginOutsider();
        postSearch(SearchTestFixture.DISABLED_COURSE_ID, req).andExpect(status().isNotFound());

        // unauthenticated business call (AuthFilter normally rejects earlier with the same code)
        fx.logout();
        MvcResult unauth = postSearch(SearchTestFixture.COURSE_ID, req).andExpect(status().isUnauthorized()).andReturn();
        assertEquals("TOKEN_INVALID", json(unauth).path("code").asText());

        // teacher (member) can search
        fx.loginTeacher();
        postSearch(SearchTestFixture.COURSE_ID, req).andExpect(status().isOk());
    }

    // ------------------------------------------------------------------ semantic filter validation

    @Test
    void f1FilterSemanticsAndAntiEnumeration() throws Exception {
        fx.loginStudent();
        seedStandard();

        String kbEmpty = id(25);
        fx.kb(kbEmpty, SearchTestFixture.COURSE_ID, "空知识库");
        String kbDeleted = id(26);
        fx.kb(kbDeleted, SearchTestFixture.COURSE_ID, "待删除知识库");

        String mOther = id(131);
        String vOther = id(141);
        fx.material(mOther, SearchTestFixture.OTHER_COURSE_ID, SearchTestFixture.KB_OTHER, "他课资料", "PUBLISHED", vOther);
        fx.version(vOther, mOther, 1, "PDF", "PUBLISHED", "build-other", SearchTestFixture.SPACE);
        fx.pdfChunk(id(1200), vOther, 1, "他课的过程考核成绩说明。", "build-other", SearchTestFixture.SPACE, 1, "第 1 页");

        String mWithdrawn = id(132);
        String vWithdrawn = id(142);
        fx.material(mWithdrawn, SearchTestFixture.COURSE_ID, SearchTestFixture.KB_A, "已撤回资料", "WITHDRAWN", vWithdrawn);
        fx.version(vWithdrawn, mWithdrawn, 1, "PDF", "PUBLISHED", "build-w", SearchTestFixture.SPACE);
        fx.pdfChunk(id(1201), vWithdrawn, 1, "撤回资料里的过程考核成绩说明。", "build-w", SearchTestFixture.SPACE, 1, "第 1 页");

        String mNoChunks = id(133);
        String vNoChunks = id(143);
        fx.material(mNoChunks, SearchTestFixture.COURSE_ID, SearchTestFixture.KB_A, "无片段资料", "PUBLISHED", vNoChunks);
        fx.version(vNoChunks, mNoChunks, 1, "PDF", "PUBLISHED", "build-n", SearchTestFixture.SPACE);

        String mDeletedKb = id(134);
        String vDeletedKb = id(144);
        fx.material(mDeletedKb, SearchTestFixture.COURSE_ID, kbDeleted, "已删库资料", "PUBLISHED", vDeletedKb);
        fx.version(vDeletedKb, mDeletedKb, 1, "PDF", "PUBLISHED", "build-dk", SearchTestFixture.SPACE);
        fx.pdfChunk(id(1202), vDeletedKb, 1, "已删库资料过程考核成绩说明。", "build-dk", SearchTestFixture.SPACE, 1, "第 1 页");
        fx.deleteKb(kbDeleted);

        // kbIds validation and anti-enumeration (no id echoed, same message regardless of reason)
        expectFilterInvalid(body("query", "过程考核成绩", "kbIds", List.of(kbDeleted)), "kbIds", kbDeleted);
        expectFilterInvalid(body("query", "过程考核成绩", "kbIds", List.of(SearchTestFixture.KB_OTHER)), "kbIds", SearchTestFixture.KB_OTHER);
        expectFilterInvalid(body("query", "过程考核成绩", "kbIds", List.of(id(9001))), "kbIds", id(9001));

        // materialIds validation
        expectFilterInvalid(body("query", "过程考核成绩", "materialIds", List.of(mWithdrawn)), "materialIds", mWithdrawn);
        expectFilterInvalid(body("query", "过程考核成绩", "materialIds", List.of(mNoChunks)), "materialIds", mNoChunks);
        expectFilterInvalid(body("query", "过程考核成绩", "materialIds", List.of(mOther)), "materialIds", mOther);
        expectFilterInvalid(body("query", "过程考核成绩", "materialIds", List.of(id(9002))), "materialIds", id(9002));
        expectFilterInvalid(body("query", "过程考核成绩", "materialIds", List.of(mDeletedKb)), "materialIds", mDeletedKb);

        // materialIds outside the selected kbIds -> SEARCH_FILTER_INVALID ["materialIds"]
        expectFilterInvalid(body("query", "快速排序", "kbIds", List.of(SearchTestFixture.KB_A), "materialIds", List.of(M2)),
                "materialIds", M2);

        // valid combinations
        postSearch(SearchTestFixture.COURSE_ID, body("query", "快速排序", "kbIds", List.of(SearchTestFixture.KB_B),
                "materialIds", List.of(M2))).andExpect(status().isOk());
        MvcResult filtered = postSearch(SearchTestFixture.COURSE_ID, body("query", "过程考核成绩", "materialIds", List.of(M1)))
                .andExpect(status().isOk()).andReturn();
        JsonNode filteredRoot = json(filtered);
        assertTrue(filteredRoot.path("items").size() > 0);
        for (JsonNode it : filteredRoot.path("items")) assertEquals(M1, it.path("materialId").asText());

        // kbIds valid but empty library is a normal empty result
        MvcResult emptyKb = postSearch(SearchTestFixture.COURSE_ID, body("query", "过程考核成绩", "kbIds", List.of(kbEmpty)))
                .andExpect(status().isOk()).andReturn();
        JsonNode emptyKbRoot = json(emptyKb);
        assertEquals(0, emptyKbRoot.path("items").size());
        assertFalse(emptyKbRoot.path("degraded").asBoolean());
        assertFalse(emptyKbRoot.path("hasMore").asBoolean());
        assertTrue(emptyKbRoot.path("notice").asText().contains("未找到匹配内容"));

        // fileTypes only narrow results, never invalidate materialIds
        MvcResult typeOnly = postSearch(SearchTestFixture.COURSE_ID,
                body("query", "过程考核成绩", "materialIds", List.of(M1), "fileTypes", List.of("TXT")))
                .andExpect(status().isOk()).andReturn();
        JsonNode typeRoot = json(typeOnly);
        assertEquals(0, typeRoot.path("items").size());
        assertTrue(typeRoot.path("notice").asText().contains("未找到匹配内容"));

        // empty kbIds/materialIds arrays mean "no restriction"
        postSearch(SearchTestFixture.COURSE_ID, body("query", "过程考核成绩", "kbIds", List.of(), "materialIds", List.of()))
                .andExpect(status().isOk());
    }

    // ------------------------------------------------------------------ degraded / unavailable

    @Test
    void f1DegradedRoutesNoMatchOutOfRangeAnd503() throws Exception {
        fx.loginStudent();
        seedStandard();
        String kbEmpty = id(25);
        fx.kb(kbEmpty, SearchTestFixture.COURSE_ID, "空知识库");

        // vector unavailable -> keyword-only, degraded notice, still returns results
        fx.props.retrieval.vectorEnabled = false;
        MvcResult keywordOnly = postSearch(SearchTestFixture.COURSE_ID, body("query", "过程考核成绩"))
                .andExpect(status().isOk()).andReturn();
        JsonNode ko = json(keywordOnly);
        assertTrue(ko.path("degraded").asBoolean());
        assertEquals(1, ko.path("degradedModes").size());
        assertEquals("VECTOR_UNAVAILABLE", ko.path("degradedModes").get(0).asText());
        assertTrue(ko.path("items").size() >= 1);
        assertEquals(SearchService.DEGRADED_VECTOR_NOTICE, ko.path("notice").asText());

        // degraded + no match keeps BOTH parts in order: degraded -> no match
        MvcResult koEmpty = postSearch(SearchTestFixture.COURSE_ID, body("query", "量子纠缠退相干xyz"))
                .andExpect(status().isOk()).andReturn();
        JsonNode koe = json(koEmpty);
        assertTrue(koe.path("degraded").asBoolean());
        assertEquals(0, koe.path("items").size());
        assertEquals(SearchService.DEGRADED_VECTOR_NOTICE + " " + SearchService.NO_MATCH_NOTICE,
                koe.path("notice").asText());

        // degraded + out of range
        MvcResult koRange = postSearch(SearchTestFixture.COURSE_ID, body("query", "过程考核成绩", "page", 2, "pageSize", 10))
                .andExpect(status().isOk()).andReturn();
        JsonNode kor = json(koRange);
        assertTrue(kor.path("degraded").asBoolean());
        assertEquals(0, kor.path("items").size());
        assertFalse(kor.path("hasMore").asBoolean());
        assertEquals(SearchService.DEGRADED_VECTOR_NOTICE + " " + SearchService.OUT_OF_RANGE_NOTICE,
                kor.path("notice").asText());

        // keyword unavailable -> vector-only degraded
        fx.props.retrieval.vectorEnabled = true;
        fx.props.retrieval.keywordEnabled = false;
        MvcResult vectorOnly = postSearch(SearchTestFixture.COURSE_ID, body("query", "过程考核成绩"))
                .andExpect(status().isOk()).andReturn();
        JsonNode vo = json(vectorOnly);
        assertTrue(vo.path("degraded").asBoolean());
        assertEquals(1, vo.path("degradedModes").size());
        assertEquals("KEYWORD_UNAVAILABLE", vo.path("degradedModes").get(0).asText());
        assertTrue(vo.path("items").size() >= 1, "dense route should find the phrase chunk");
        assertTrue(vo.path("notice").asText().startsWith(SearchService.DEGRADED_KEYWORD_NOTICE),
                vo.path("notice").asText());

        // both unavailable -> 503 SEARCH_SERVICE_UNAVAILABLE, retryable, Retry-After, no items
        fx.props.retrieval.vectorEnabled = false;
        fx.props.retrieval.keywordEnabled = false;
        MvcResult down = postSearch(SearchTestFixture.COURSE_ID, body("query", "过程考核成绩"))
                .andExpect(status().isServiceUnavailable()).andReturn();
        JsonNode de = json(down);
        assertEquals("SEARCH_SERVICE_UNAVAILABLE", de.path("code").asText());
        assertTrue(de.path("retryable").asBoolean());
        assertFalse(de.has("items"));
        assertNotNull(down.getResponse().getHeader("Retry-After"));
        assertTrue(Integer.parseInt(down.getResponse().getHeader("Retry-After")) >= 1);
        assertTrue(down.getResponse().getHeader("Cache-Control").contains("no-store"));
        assertFalse(down.getResponse().getContentAsString(StandardCharsets.UTF_8).contains("过程考核"));

        // both unavailable must NOT become an empty 200 even when the scope is empty
        postSearch(SearchTestFixture.COURSE_ID, body("query", "过程考核成绩", "kbIds", List.of(kbEmpty)))
                .andExpect(status().isServiceUnavailable());
    }

    // ------------------------------------------------------------------ pagination, notices

    @Test
    void f1PaginationHasMoreAndOutOfRangeNotices() throws Exception {
        fx.loginStudent();
        String m = id(121);
        String v = id(151);
        String b = "build-page";
        fx.material(m, SearchTestFixture.COURSE_ID, SearchTestFixture.KB_A, "排序算法讲义", "PUBLISHED", v);
        fx.version(v, m, 1, "PDF", "PUBLISHED", b, SearchTestFixture.SPACE);
        for (int i = 1; i <= 12; i++) {
            String text = "排序算法要点 " + i + "：本段讲解排序算法的基本思想与常见实现方式，并分析时间复杂度。";
            fx.pdfChunk(id(2000 + i), v, i, text, b, SearchTestFixture.SPACE, i, "第 " + i + " 页");
        }

        List<String> seen = new ArrayList<>();
        for (int page = 1; page <= 3; page++) {
            MvcResult res = postSearch(SearchTestFixture.COURSE_ID,
                    body("query", "排序算法", "page", page, "pageSize", 5)).andExpect(status().isOk()).andReturn();
            JsonNode root = json(res);
            int expected = page <= 2 ? 5 : 2;
            assertEquals(expected, root.path("items").size(), "page " + page);
            assertEquals(page, root.path("page").asInt());
            assertEquals(5, root.path("pageSize").asInt());
            assertEquals(page <= 2, root.path("hasMore").asBoolean(), "hasMore page " + page);
            assertTrue(root.path("notice").isNull(), "notice page " + page + " -> " + root.path("notice"));
            for (JsonNode it : root.path("items")) seen.add(it.path("chunkId").asText());
        }
        assertEquals(12, seen.size());
        assertEquals(12, new HashSet<>(seen).size(), "no duplicates across pages");

        // page 4 of 12 (product 20 <= 100): valid request, empty page, out-of-range notice
        MvcResult beyond = postSearch(SearchTestFixture.COURSE_ID,
                body("query", "排序算法", "page", 4, "pageSize", 5)).andExpect(status().isOk()).andReturn();
        JsonNode br = json(beyond);
        assertEquals(0, br.path("items").size());
        assertFalse(br.path("hasMore").asBoolean());
        assertFalse(br.path("degraded").asBoolean());
        assertEquals(SearchService.OUT_OF_RANGE_NOTICE, br.path("notice").asText());

        // page 2, pageSize 10: only 2 remaining
        MvcResult tail = postSearch(SearchTestFixture.COURSE_ID,
                body("query", "排序算法", "page", 2, "pageSize", 10)).andExpect(status().isOk()).andReturn();
        JsonNode tr = json(tail);
        assertEquals(2, tr.path("items").size());
        assertFalse(tr.path("hasMore").asBoolean());
        assertTrue(tr.path("notice").isNull());

        // normal no-match notice (not an out-of-range notice)
        MvcResult none = postSearch(SearchTestFixture.COURSE_ID, body("query", "量子纠缠退相干xyz"))
                .andExpect(status().isOk()).andReturn();
        JsonNode nr = json(none);
        assertEquals(0, nr.path("items").size());
        assertFalse(nr.path("hasMore").asBoolean());
        assertFalse(nr.path("degraded").asBoolean());
        assertEquals(SearchService.NO_MATCH_NOTICE, nr.path("notice").asText());

        // exactly the first page with 20 fits
        MvcResult twenty = postSearch(SearchTestFixture.COURSE_ID,
                body("query", "排序算法", "page", 1, "pageSize", 20)).andExpect(status().isOk()).andReturn();
        assertEquals(12, json(twenty).path("items").size());
    }

    @Test
    void f1DeepPagingExpandsTopKAndReachesHundredResultPool() throws Exception {
        fx.loginStudent();
        String m = id(122);
        String v = id(152);
        String b = "build-deep";
        fx.material(m, SearchTestFixture.COURSE_ID, SearchTestFixture.KB_A, "排序算法汇编", "PUBLISHED", v);
        fx.version(v, m, 1, "PDF", "PUBLISHED", b, SearchTestFixture.SPACE);
        for (int i = 1; i <= 105; i++) {
            String text = "排序算法要点" + i + "：排序算法的时间复杂度分析。";
            fx.pdfChunk(id(3000 + i), v, i, text, b, SearchTestFixture.SPACE, i, "第 " + i + " 页");
        }

        // page=4, pageSize=20 -> per-route topK expands from 30 to 80 so page 4 is reachable
        MvcResult page4 = postSearch(SearchTestFixture.COURSE_ID,
                body("query", "排序算法", "page", 4, "pageSize", 20)).andExpect(status().isOk()).andReturn();
        JsonNode p4 = json(page4);
        assertEquals(20, p4.path("items").size(), "deep page should be reachable through topK expansion");
        assertEquals(4, p4.path("page").asInt());

        // page=10, pageSize=10 -> reaches the 100-candidate pool
        MvcResult page10 = postSearch(SearchTestFixture.COURSE_ID,
                body("query", "排序算法", "page", 10, "pageSize", 10)).andExpect(status().isOk()).andReturn();
        JsonNode p10 = json(page10);
        assertEquals(10, p10.path("items").size());
        assertFalse(p10.path("hasMore").asBoolean());
        assertFalse(p10.path("degraded").asBoolean());
        String n10 = p10.path("notice").isNull() ? "" : p10.path("notice").asText();
        // Pool is truncated at 100 when the two top-100 routes contribute more than 100 deduped chunks.
        if (!n10.isEmpty()) assertEquals(SearchService.TRUNCATED_NOTICE, n10);

        // 11 * 10 > 100 is a validation error, not an empty page
        postSearch(SearchTestFixture.COURSE_ID, body("query", "排序算法", "page", 11, "pageSize", 10))
                .andExpect(status().isUnprocessableEntity());
    }

    @Test
    void f1PoolTruncationAppendsNoticeEvenWhenCurrentPageHasResults() throws Exception {
        fx.loginStudent();
        String m = id(123);
        String v = id(153);
        String b = "build-cap";
        fx.material(m, SearchTestFixture.COURSE_ID, SearchTestFixture.KB_A, "排序算法小测", "PUBLISHED", v);
        fx.version(v, m, 1, "PDF", "PUBLISHED", b, SearchTestFixture.SPACE);
        for (int i = 1; i <= 12; i++) {
            fx.pdfChunk(id(4000 + i), v, i,
                    "排序算法要点 " + i + "：排序算法时间复杂度简要说明。", b, SearchTestFixture.SPACE, i, "第 " + i + " 页");
        }

        // Test-only lowered pool cap exercises the exact truncation branch; production default is 100.
        fx.props.retrieval.maxResults = 5;
        MvcResult first = postSearch(SearchTestFixture.COURSE_ID, body("query", "排序算法", "pageSize", 2))
                .andExpect(status().isOk()).andReturn();
        JsonNode f = json(first);
        assertEquals(2, f.path("items").size());
        assertTrue(f.path("hasMore").asBoolean());
        assertEquals(SearchService.TRUNCATED_NOTICE, f.path("notice").asText(),
                "cap notice is appended even when the current page has results");

        MvcResult full = postSearch(SearchTestFixture.COURSE_ID, body("query", "排序算法", "pageSize", 10))
                .andExpect(status().isOk()).andReturn();
        JsonNode fr = json(full);
        assertEquals(5, fr.path("items").size());
        assertFalse(fr.path("hasMore").asBoolean());
        assertEquals(SearchService.TRUNCATED_NOTICE, fr.path("notice").asText());

        fx.props.retrieval.maxResults = 100;
        MvcResult restored = postSearch(SearchTestFixture.COURSE_ID, body("query", "排序算法", "pageSize", 20))
                .andExpect(status().isOk()).andReturn();
        assertTrue(json(restored).path("notice").isNull());
    }

    // ------------------------------------------------------------------ consistency, only-current-effective

    @Test
    void f1NoChunksIsEmptyButBuildOrSpaceMismatchIs503() throws Exception {
        fx.loginStudent();
        // no chunks at all -> normal empty result, not 503
        String mEmpty = id(161);
        String vEmpty = id(171);
        fx.material(mEmpty, SearchTestFixture.COURSE_ID, SearchTestFixture.KB_A, "空资料", "PUBLISHED", vEmpty);
        fx.version(vEmpty, mEmpty, 1, "PDF", "PUBLISHED", "build-empty", SearchTestFixture.SPACE);
        MvcResult empty = postSearch(SearchTestFixture.COURSE_ID, body("query", "过程考核成绩"))
                .andExpect(status().isOk()).andReturn();
        assertEquals(0, json(empty).path("items").size());
        assertEquals(SearchService.NO_MATCH_NOTICE, json(empty).path("notice").asText());

        // build mismatch in KB_B: scoped query on KB_A still works, unscope or KB_B is 503
        fx.material(M1, SearchTestFixture.COURSE_ID, SearchTestFixture.KB_A, "课程考核办法", "PUBLISHED", V1);
        fx.version(V1, M1, 1, "PDF", "PUBLISHED", B1, SearchTestFixture.SPACE);
        fx.pdfChunk(C1, V1, 1, T2, B1, SearchTestFixture.SPACE, 2, "第 2 页");

        String mBad = id(162);
        String vBad = id(172);
        fx.material(mBad, SearchTestFixture.COURSE_ID, SearchTestFixture.KB_B, "构建错位资料", "PUBLISHED", vBad);
        fx.version(vBad, mBad, 1, "PDF", "PUBLISHED", "build-new", SearchTestFixture.SPACE);
        fx.pdfChunk(id(5001), vBad, 1, "构建错位的过程考核成绩内容。", "build-old", SearchTestFixture.SPACE, 1, "第 1 页");

        postSearch(SearchTestFixture.COURSE_ID, body("query", "过程考核成绩", "kbIds", List.of(SearchTestFixture.KB_A)))
                .andExpect(status().isOk());
        MvcResult bad = postSearch(SearchTestFixture.COURSE_ID, body("query", "过程考核成绩"))
                .andExpect(status().isServiceUnavailable()).andReturn();
        JsonNode be = json(bad);
        assertEquals("SEARCH_SERVICE_UNAVAILABLE", be.path("code").asText());
        assertTrue(be.path("retryable").asBoolean());
        assertNotNull(bad.getResponse().getHeader("Retry-After"));
        assertFalse(be.has("items"));
        String raw = bad.getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertFalse(raw.contains("构建错位") || raw.contains("过程考核成绩"));
        // A materialId whose chunks are not searchable is a filter error, not an empty result.
        expectFilterInvalid(body("query", "过程考核成绩", "materialIds", List.of(mBad)), "materialIds", mBad);

        // embedding-space mismatch also fails closed with 503
        String mSpace = id(163);
        String vSpace = id(173);
        fx.material(mSpace, SearchTestFixture.COURSE_ID, SearchTestFixture.KB_A, "空间错位资料", "PUBLISHED", vSpace);
        fx.version(vSpace, mSpace, 1, "PDF", "PUBLISHED", "build-space", SearchTestFixture.SPACE);
        fx.pdfChunk(id(5002), vSpace, 1, "空间错位的过程考核成绩内容。", "build-space", "other-space", 1, "第 1 页");
        MvcResult space = postSearch(SearchTestFixture.COURSE_ID,
                body("query", "过程考核成绩", "kbIds", List.of(SearchTestFixture.KB_A)))
                .andExpect(status().isServiceUnavailable()).andReturn();
        assertEquals("SEARCH_SERVICE_UNAVAILABLE", json(space).path("code").asText());
    }

    @Test
    void f1OnlyCurrentEffectiveVersionsAreSearchableForStudentsAndTeachers() throws Exception {
        // current effective v2
        String mCur = id(181);
        String vCur = id(191);
        String cCur = id(6001);
        fx.material(mCur, SearchTestFixture.COURSE_ID, SearchTestFixture.KB_A, "当前生效资料", "PUBLISHED", vCur);
        fx.version(vCur, mCur, 2, "PDF", "PUBLISHED", "build-cur", SearchTestFixture.SPACE);
        fx.pdfChunk(cCur, vCur, 1, "火烈鸟甲乙丙丁：排序算法时间复杂度分析。", "build-cur", SearchTestFixture.SPACE, 1, "第 1 页");

        // superseded v1 of the same material
        String vOld = id(192);
        String cOld = id(6002);
        fx.version(vOld, mCur, 1, "PDF", "SUPERSEDED", "build-old", SearchTestFixture.SPACE);
        fx.pdfChunk(cOld, vOld, 1, "长颈鹿戊己庚辛：快速排序旧讲义说明。", "build-old", SearchTestFixture.SPACE, 1, "第 1 页");

        // draft version (not effective)
        String mDraft = id(182);
        String vDraft = id(193);
        String cDraft = id(6003);
        fx.material(mDraft, SearchTestFixture.COURSE_ID, SearchTestFixture.KB_A, "草稿资料", "UNPUBLISHED", null);
        fx.version(vDraft, mDraft, 1, "PDF", "PENDING_PUBLISH", "build-draft", SearchTestFixture.SPACE);
        fx.pdfChunk(cDraft, vDraft, 1, "紫罗兰壬癸子丑：未发布归档草稿。", "build-draft", SearchTestFixture.SPACE, 1, "第 1 页");

        // withdrawn material keeps its PUBLISHED effective version but is hidden from retrieval
        String mWithdrawn = id(183);
        String vWithdrawn = id(194);
        String cWithdrawn = id(6004);
        fx.material(mWithdrawn, SearchTestFixture.COURSE_ID, SearchTestFixture.KB_A, "已撤回资料", "WITHDRAWN", vWithdrawn);
        fx.version(vWithdrawn, mWithdrawn, 1, "PDF", "PUBLISHED", "build-wd", SearchTestFixture.SPACE);
        fx.pdfChunk(cWithdrawn, vWithdrawn, 1, "北极熊寅卯辰巳：已撤回存放副本。", "build-wd", SearchTestFixture.SPACE, 1, "第 1 页");

        // deleted material
        String mDeleted = id(184);
        String vDeleted = id(195);
        String cDeleted = id(6005);
        fx.material(mDeleted, SearchTestFixture.COURSE_ID, SearchTestFixture.KB_A, "已删除资料", "PUBLISHED", vDeleted);
        fx.version(vDeleted, mDeleted, 1, "PDF", "PUBLISHED", "build-del", SearchTestFixture.SPACE);
        fx.pdfChunk(cDeleted, vDeleted, 1, "帝企鹅午未申酉：已删除留档副本。", "build-del", SearchTestFixture.SPACE, 1, "第 1 页");
        fx.deleteMaterial(mDeleted);

        for (int who = 0; who < 2; who++) {
            if (who == 0) fx.loginStudent();
            else fx.loginTeacher();

            for (String unique : List.of("长颈鹿戊己庚辛", "紫罗兰壬癸子丑", "北极熊寅卯辰巳", "帝企鹅午未申酉")) {
                MvcResult hidden = postSearch(SearchTestFixture.COURSE_ID, body("query", unique))
                        .andExpect(status().isOk()).andReturn();
                JsonNode hr = json(hidden);
                assertEquals(0, hr.path("items").size(), who + ":" + unique + " must not be searchable");
                assertEquals(SearchService.NO_MATCH_NOTICE, hr.path("notice").asText());
            }
            MvcResult current = postSearch(SearchTestFixture.COURSE_ID, body("query", "火烈鸟甲乙丙丁"))
                    .andExpect(status().isOk()).andReturn();
            JsonNode cr = json(current);
            assertEquals(1, cr.path("items").size());
            assertEquals(cCur, cr.path("items").get(0).path("chunkId").asText());
            assertEquals(vCur, cr.path("items").get(0).path("versionId").asText());
            assertEquals(2, cr.path("items").get(0).path("versionNo").asInt());
        }
    }

    // ------------------------------------------------------------------ F2

    @Test
    void f2SourceViewHasFullContentContextAndNotice() throws Exception {
        fx.loginStudent();
        seedStandard();

        MvcResult res = getSource(SearchTestFixture.COURSE_ID, C2).andExpect(status().isOk()).andReturn();
        JsonNode v = json(res);
        String raw = res.getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertTrue(res.getResponse().getHeader("Cache-Control").contains("no-store"));
        assertEquals(C2, v.path("chunkId").asText());
        assertEquals(M1, v.path("materialId").asText());
        assertEquals("课程考核办法", v.path("materialTitle").asText());
        assertEquals("PDF", v.path("fileType").asText());
        assertEquals(SearchTestFixture.KB_A, v.path("kbId").asText());
        assertEquals("课程资料", v.path("kbName").asText());
        JsonNode version = v.path("version");
        assertEquals(V1, version.path("id").asText());
        assertEquals(1, version.path("versionNo").asInt());
        assertTrue(version.path("publishedAt").asText().endsWith("Z"));
        assertEquals(3, version.size(), "only id/versionNo/publishedAt are exposed");
        assertFalse(version.has("relation"));
        assertFalse(version.has("currentVersionNo"));
        JsonNode loc = v.path("locator");
        assertEquals("PDF", loc.path("type").asText());
        assertEquals(2, loc.path("pageStart").asInt());
        assertEquals(2, loc.path("pageEnd").asInt());
        assertEquals("第 2 页", v.path("locatorLabel").asText());
        assertEquals(T2, v.path("content").asText());
        assertEquals(Text.cpLength(T2), v.path("contentLength").asInt());

        JsonNode before = v.path("context").path("before");
        JsonNode after = v.path("context").path("after");
        assertEquals(1, before.size());
        assertEquals(1, after.size());
        assertEquals(T1, before.get(0).path("text").asText());
        assertEquals("PDF", before.get(0).path("locator").path("type").asText());
        assertEquals(1, before.get(0).path("locator").path("pageStart").asInt());
        assertEquals("第 1 页", before.get(0).path("locatorLabel").asText());
        assertEquals(T3, after.get(0).path("text").asText());
        assertEquals(3, after.get(0).path("locator").path("pageStart").asInt());
        assertEquals("第 3 页", after.get(0).path("locatorLabel").asText());

        String notice = v.path("notice").asText();
        assertTrue(notice.contains("文本定位视图"));
        assertTrue(notice.contains("解析文本为准"));
        assertTrue(notice.contains("不提供原文件"));
        assertFalse(raw.contains("storageKey") || raw.contains("storage_key"));
        assertFalse(raw.contains("download") || raw.contains("originalFilename"));

        // boundary chunks have only one neighbour
        JsonNode first = json(getSource(SearchTestFixture.COURSE_ID, C1).andExpect(status().isOk()).andReturn());
        assertEquals(0, first.path("context").path("before").size());
        assertEquals(1, first.path("context").path("after").size());
        assertEquals(T2, first.path("context").path("after").get(0).path("text").asText());
        JsonNode last = json(getSource(SearchTestFixture.COURSE_ID, C4).andExpect(status().isOk()).andReturn());
        assertEquals(1, last.path("context").path("before").size());
        assertEquals(0, last.path("context").path("after").size());

        // DOCX locator + headingPath survive in F2
        JsonNode docx = json(getSource(SearchTestFixture.COURSE_ID, D1).andExpect(status().isOk()).andReturn());
        assertEquals("DOCX", docx.path("locator").path("type").asText());
        assertEquals(1, docx.path("locator").path("paragraphStart").asInt());
        assertEquals(2, docx.path("locator").path("paragraphEnd").asInt());
        assertEquals("3.2 快速排序", docx.path("locator").path("headingPath").get(1).asText());
        assertEquals("段落 1–2 · 3.2 快速排序", docx.path("locatorLabel").asText());
        assertEquals(1, docx.path("context").path("after").size());
        assertEquals(T6, docx.path("context").path("after").get(0).path("text").asText());
    }

    @Test
    void f2Uniform404ForEverythingNotCurrentAndAuthorization() throws Exception {
        // current
        String mCur = id(211);
        String vCur = id(221);
        String cCur = id(7001);
        fx.material(mCur, SearchTestFixture.COURSE_ID, SearchTestFixture.KB_A, "当前资料", "PUBLISHED", vCur);
        fx.version(vCur, mCur, 2, "PDF", "PUBLISHED", "build-f2cur", SearchTestFixture.SPACE);
        fx.pdfChunk(cCur, vCur, 1, "当前生效来源正文独有内容。", "build-f2cur", SearchTestFixture.SPACE, 1, "第 1 页");

        // superseded old version
        String vOld = id(222);
        String cOld = id(7002);
        fx.version(vOld, mCur, 1, "PDF", "SUPERSEDED", "build-f2old", SearchTestFixture.SPACE);
        fx.pdfChunk(cOld, vOld, 1, "旧版历史来源正文。", "build-f2old", SearchTestFixture.SPACE, 1, "第 1 页");

        // draft
        String mDraft = id(212);
        String vDraft = id(223);
        String cDraft = id(7003);
        fx.material(mDraft, SearchTestFixture.COURSE_ID, SearchTestFixture.KB_A, "草稿资料", "UNPUBLISHED", null);
        fx.version(vDraft, mDraft, 1, "PDF", "PENDING_PUBLISH", "build-f2draft", SearchTestFixture.SPACE);
        fx.pdfChunk(cDraft, vDraft, 1, "草稿来源正文。", "build-f2draft", SearchTestFixture.SPACE, 1, "第 1 页");

        // withdrawn
        String mWithdrawn = id(213);
        String vWithdrawn = id(224);
        String cWithdrawn = id(7004);
        fx.material(mWithdrawn, SearchTestFixture.COURSE_ID, SearchTestFixture.KB_A, "撤回资料", "WITHDRAWN", vWithdrawn);
        fx.version(vWithdrawn, mWithdrawn, 1, "PDF", "PUBLISHED", "build-f2wd", SearchTestFixture.SPACE);
        fx.pdfChunk(cWithdrawn, vWithdrawn, 1, "撤回来源正文。", "build-f2wd", SearchTestFixture.SPACE, 1, "第 1 页");

        // deleted material (chunks remain in DB for this test, but material.deleted_at is set)
        String mDeleted = id(214);
        String vDeleted = id(225);
        String cDeleted = id(7005);
        fx.material(mDeleted, SearchTestFixture.COURSE_ID, SearchTestFixture.KB_A, "删除资料", "PUBLISHED", vDeleted);
        fx.version(vDeleted, mDeleted, 1, "PDF", "PUBLISHED", "build-f2del", SearchTestFixture.SPACE);
        fx.pdfChunk(cDeleted, vDeleted, 1, "删除来源正文。", "build-f2del", SearchTestFixture.SPACE, 1, "第 1 页");

        // build mismatch (chunk not on the version's current build)
        String mBad = id(215);
        String vBad = id(226);
        String cBad = id(7006);
        fx.material(mBad, SearchTestFixture.COURSE_ID, SearchTestFixture.KB_A, "错位资料", "PUBLISHED", vBad);
        fx.version(vBad, mBad, 1, "PDF", "PUBLISHED", "build-f2new", SearchTestFixture.SPACE);
        fx.pdfChunk(cBad, vBad, 1, "错位来源正文。", "build-f2old", SearchTestFixture.SPACE, 1, "第 1 页");

        // other course chunk
        String mOther = id(216);
        String vOther = id(227);
        String cOther = id(7007);
        fx.material(mOther, SearchTestFixture.OTHER_COURSE_ID, SearchTestFixture.KB_OTHER, "他课资料", "PUBLISHED", vOther);
        fx.version(vOther, mOther, 1, "PDF", "PUBLISHED", "build-f2other", SearchTestFixture.SPACE);
        fx.pdfChunk(cOther, vOther, 1, "他课来源正文。", "build-f2other", SearchTestFixture.SPACE, 1, "第 1 页");
        fx.deleteMaterial(mDeleted);

        fx.loginStudent();
        for (String hidden : List.of(cOld, cDraft, cWithdrawn, cDeleted, cBad, cOther, id(9999), "not-a-uuid")) {
            MvcResult r = getSource(SearchTestFixture.COURSE_ID, hidden)
                    .andExpect(status().isNotFound()).andReturn();
            String raw = r.getResponse().getContentAsString(StandardCharsets.UTF_8);
            assertEquals("RESOURCE_NOT_FOUND", json(r).path("code").asText(), hidden);
            assertEquals("资源不存在或不可访问。", json(r).path("message").asText());
            for (String leak : List.of("来源正文", "当前资料", "撤回资料", "草稿资料", "错位资料", "他课资料")) {
                assertFalse(raw.contains(leak), "404 for " + hidden + " leaked " + leak);
            }
        }
        // Teacher still only opens the current effective version.
        fx.loginTeacher();
        getSource(SearchTestFixture.COURSE_ID, cOld).andExpect(status().isNotFound());
        getSource(SearchTestFixture.COURSE_ID, cCur).andExpect(status().isOk());

        // current one works for the student
        fx.loginStudent();
        getSource(SearchTestFixture.COURSE_ID, cCur).andExpect(status().isOk());
        // cross-course chunk under the other course id as its teacher (outsider owns OTHER_COURSE)
        fx.loginOutsider();
        getSource(SearchTestFixture.OTHER_COURSE_ID, cOther).andExpect(status().isOk());
        getSource(SearchTestFixture.COURSE_ID, cCur).andExpect(status().isNotFound());

        // admin -> 403; disabled course member -> 403
        fx.loginAdmin();
        MvcResult admin = getSource(SearchTestFixture.COURSE_ID, cCur).andExpect(status().isForbidden()).andReturn();
        assertEquals("FORBIDDEN", json(admin).path("code").asText());

        String mDisabled = id(217);
        String vDisabled = id(228);
        String cDisabled = id(7008);
        String kbDisabled = id(27);
        fx.kb(kbDisabled, SearchTestFixture.DISABLED_COURSE_ID, "停用课知识库");
        fx.material(mDisabled, SearchTestFixture.DISABLED_COURSE_ID, kbDisabled, "停用课资料", "PUBLISHED", vDisabled);
        fx.version(vDisabled, mDisabled, 1, "PDF", "PUBLISHED", "build-f2dis", SearchTestFixture.SPACE);
        fx.pdfChunk(cDisabled, vDisabled, 1, "停用课来源正文。", "build-f2dis", SearchTestFixture.SPACE, 1, "第 1 页");
        fx.loginStudent();
        MvcResult dis = getSource(SearchTestFixture.DISABLED_COURSE_ID, cDisabled)
                .andExpect(status().isForbidden()).andReturn();
        assertEquals("COURSE_DISABLED", json(dis).path("code").asText());
        assertFalse(dis.getResponse().getContentAsString(StandardCharsets.UTF_8).contains("停用课来源正文"));
    }

    // ------------------------------------------------------------------ rate limit

    @Test
    void f1AndF2ShareSixtyPerMinuteRateLimit() throws Exception {
        fx.loginStudent();
        seedStandard();

        for (int i = 0; i < 60; i++) {
            fx.rateLimiter.acquire(SearchService.RATE_CATEGORY, SearchTestFixture.STUDENT_ID,
                    SearchService.RATE_LIMIT, SearchService.RATE_WINDOW_SECONDS);
        }
        MvcResult limited = postSearch(SearchTestFixture.COURSE_ID, body("query", "过程考核成绩"))
                .andExpect(status().isTooManyRequests()).andReturn();
        JsonNode le = json(limited);
        assertEquals("RATE_LIMITED", le.path("code").asText());
        assertTrue(le.path("retryable").asBoolean());
        assertNotNull(limited.getResponse().getHeader("Retry-After"));
        assertTrue(Integer.parseInt(limited.getResponse().getHeader("Retry-After")) >= 1);
        assertFalse(le.has("items"));

        // F2 shares the F1_SEARCH bucket
        MvcResult limitedF2 = getSource(SearchTestFixture.COURSE_ID, C2)
                .andExpect(status().isTooManyRequests()).andReturn();
        assertEquals("RATE_LIMITED", json(limitedF2).path("code").asText());
        assertNotNull(limitedF2.getResponse().getHeader("Retry-After"));

        // another user has an independent bucket
        fx.loginTeacher();
        postSearch(SearchTestFixture.COURSE_ID, body("query", "过程考核成绩")).andExpect(status().isOk());
        getSource(SearchTestFixture.COURSE_ID, C2).andExpect(status().isOk());
    }

    @Test
    void f1EmptyScopeStillReturnsDegradedNoticeWhenOneRouteIsOff() throws Exception {
        fx.loginStudent();
        String kbEmpty = id(25);
        fx.kb(kbEmpty, SearchTestFixture.COURSE_ID, "空知识库");

        fx.props.retrieval.vectorEnabled = false;
        MvcResult res = postSearch(SearchTestFixture.COURSE_ID,
                body("query", "过程考核成绩", "kbIds", List.of(kbEmpty))).andExpect(status().isOk()).andReturn();
        JsonNode root = json(res);
        assertTrue(root.path("degraded").asBoolean());
        assertEquals("VECTOR_UNAVAILABLE", root.path("degradedModes").get(0).asText());
        assertEquals(0, root.path("items").size());
        assertFalse(root.path("hasMore").asBoolean());
        assertEquals(SearchService.DEGRADED_VECTOR_NOTICE + " " + SearchService.NO_MATCH_NOTICE,
                root.path("notice").asText());
    }
}
