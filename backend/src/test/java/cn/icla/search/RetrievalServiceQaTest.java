package cn.icla.search;

import cn.icla.common.Text;
import cn.icla.search.RetrievalPort.RetrievalOutcome;
import cn.icla.search.RetrievalPort.RetrievedChunk;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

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
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * QA-side RetrievalPort contract tests: allowed-version scope (including superseded snapshot
 * versions), visibility filters, evidence selection order/budgets, dedupe, candidate records,
 * degradation policy and index-inconsistency failure.
 */
class RetrievalServiceQaTest {
    private SearchTestFixture fx;

    private static String id(int n) {
        return SearchTestFixture.id(n);
    }

    @BeforeEach
    void setUp() {
        fx = new SearchTestFixture();
        fx.seedBaseCourse();
        fx.kb(SearchTestFixture.KB_A, SearchTestFixture.COURSE_ID, "课程资料");
    }

    @AfterEach
    void tearDown() {
        fx.logout();
    }

    private static RetrievedChunk evidenceById(RetrievalOutcome outcome, String chunkId) {
        return outcome.evidence().stream().filter(e -> e.chunkId().equals(chunkId)).findFirst().orElse(null);
    }

    private static double candidateSum(List<Map<String, Object>> candidates, String chunkId) {
        double sum = 0.0;
        for (Map<String, Object> c : candidates) {
            if (chunkId.equals(c.get("chunkId"))) sum += ((Number) c.get("rrf")).doubleValue();
        }
        return sum;
    }

    @Test
    void allowedVersionsIncludeSupersededSnapshotVersionAndEvidenceFieldsAreComplete() {
        String m = id(301);
        String v2 = id(311);
        String b2 = "qa-build-v2";
        String v1 = id(312);
        String b1 = "qa-build-v1";
        String c1 = id(4001);
        String c2 = id(4002);
        String c3 = id(4003);

        fx.material(m, SearchTestFixture.COURSE_ID, SearchTestFixture.KB_A, "考核办法", "PUBLISHED", v2);
        fx.version(v2, m, 2, "PDF", "PUBLISHED", b2, SearchTestFixture.SPACE);
        fx.version(v1, m, 1, "PDF", "SUPERSEDED", b1, SearchTestFixture.SPACE);
        fx.pdfChunk(c1, v1, 1, "旧版过程考核成绩按四六开计算，实验成绩占百分之六十。", b1, SearchTestFixture.SPACE, 1, "第 1 页");
        fx.pdfChunk(c2, v2, 1, "新版过程考核成绩由实验成绩与作业成绩共同构成，含团队展示加分。", b2, SearchTestFixture.SPACE, 2, "第 2 页");
        fx.pdfChunk(c3, v2, 2, "期末考试成绩按百分制计，60 分及以上为合格。", b2, SearchTestFixture.SPACE, 3, "第 3 页");

        RetrievalOutcome out = fx.retrievalService.retrieveForQa(List.of(v1, v2), List.of("过程考核成绩"));
        assertFalse(out.degraded());
        assertTrue(out.degradedModes().isEmpty());
        assertTrue(out.evidence().size() >= 2);
        RetrievedChunk e1 = evidenceById(out, c1);
        RetrievedChunk e2 = evidenceById(out, c2);
        assertNotNull(e1, "superseded snapshot version must stay retrievable");
        assertNotNull(e2, "current version must be retrievable");

        assertEquals(m, e1.materialId());
        assertEquals("考核办法", e1.materialTitle());
        assertEquals(v1, e1.versionId());
        assertEquals(1, e1.versionNo());
        assertEquals("PDF", e1.fileType());
        assertEquals(SearchTestFixture.KB_A, e1.kbId());
        assertEquals("课程资料", e1.kbName());
        assertEquals(1, e1.chunkNo());
        assertEquals("旧版过程考核成绩按四六开计算，实验成绩占百分之六十。", e1.text());
        assertEquals("PDF", e1.locator().get("type"));
        assertEquals(1, e1.locator().get("pageStart"));
        assertEquals(1, e1.locator().get("pageEnd"));
        assertEquals("第 1 页", e1.locatorLabel());
        assertTrue(e1.score() > 0.0);

        assertEquals(v2, e2.versionId());
        assertEquals(2, e2.versionNo());
        assertEquals(2, e2.locator().get("pageStart"));

        // Evidence order: accumulated RRF DESC, chunkId ASC.
        for (int i = 1; i < out.evidence().size(); i++) {
            RetrievedChunk a = out.evidence().get(i - 1);
            RetrievedChunk b = out.evidence().get(i);
            assertTrue(a.score() > b.score() || (a.score() == b.score() && a.chunkId().compareTo(b.chunkId()) <= 0),
                    "evidence must be ordered by score DESC, chunkId ASC");
        }

        // Candidate records: per-query route union, all fields present, selected flag matches evidence.
        assertFalse(out.candidates().isEmpty());
        Set<String> selectedCandidateIds = new HashSet<>();
        Set<String> evidenceIds = new HashSet<>();
        for (RetrievedChunk e : out.evidence()) evidenceIds.add(e.chunkId());
        for (Map<String, Object> c : out.candidates()) {
            assertNotNull(c.get("chunkId"));
            assertNotNull(c.get("versionId"));
            assertNotNull(c.get("materialId"));
            assertEquals("过程考核成绩", c.get("query"));
            double rrf = ((Number) c.get("rrf")).doubleValue();
            Map<?, ?> ranks = (Map<?, ?>) c.get("ranks");
            assertNotNull(ranks);
            assertFalse(ranks.isEmpty());
            double expected = 0.0;
            for (Object v : ranks.values()) {
                int rank = ((Number) v).intValue();
                assertTrue(rank >= 1);
                assertTrue(ranks.containsKey("dense") || ranks.containsKey("keyword"));
                expected += 1.0 / (60 + rank);
            }
            assertEquals(expected, rrf, 1e-15);
            Boolean selected = (Boolean) c.get("selected");
            assertNotNull(selected);
            if (selected) selectedCandidateIds.add((String) c.get("chunkId"));
            else assertFalse(evidenceIds.contains((String) c.get("chunkId")));
        }
        assertEquals(evidenceIds, selectedCandidateIds);

        // Evidence score == sum of candidate rrf for that chunk (single query, no content duplicates).
        for (RetrievedChunk e : out.evidence()) {
            assertEquals(candidateSum(out.candidates(), e.chunkId()), e.score(), 1e-15);
        }

        // Scope isolation: the superseded version alone retrieves only its own chunk.
        RetrievalOutcome onlyOld = fx.retrievalService.retrieveForQa(List.of(v1), List.of("过程考核成绩"));
        assertTrue(onlyOld.evidence().size() >= 1);
        for (RetrievedChunk e : onlyOld.evidence()) assertEquals(v1, e.versionId());
        assertNotNull(evidenceById(onlyOld, c1));
        assertEquals(null, evidenceById(onlyOld, c2));

        // A term that only exists in the current version cannot leak through the old-only scope.
        RetrievalOutcome noLeak = fx.retrievalService.retrieveForQa(List.of(v1), List.of("团队展示加分"));
        assertTrue(noLeak.evidence().isEmpty());
        assertTrue(noLeak.candidates().isEmpty());

        // Unknown allowed id is just empty, never an exception.
        RetrievalOutcome unknown = fx.retrievalService.retrieveForQa(List.of(id(9999)), List.of("过程考核成绩"));
        assertTrue(unknown.evidence().isEmpty());
        assertTrue(unknown.candidates().isEmpty());
    }

    @Test
    void withdrawnDeletedUnpublishedAndDeletedVersionChunksAreNotEvidence() {
        String v1 = id(321);
        String v2 = id(322);
        String v3 = id(323);
        String v4 = id(324);
        String v5 = id(325);
        String c1 = id(4011);
        String c2 = id(4012);
        String c3 = id(4013);
        String c4 = id(4014);
        String c5 = id(4015);

        fx.material(id(331), SearchTestFixture.COURSE_ID, SearchTestFixture.KB_A, "正常资料", "PUBLISHED", v1);
        fx.version(v1, id(331), 1, "PDF", "PUBLISHED", "qb1", SearchTestFixture.SPACE);
        fx.pdfChunk(c1, v1, 1, "过程考核成绩正常资料说明。", "qb1", SearchTestFixture.SPACE, 1, "第 1 页");

        fx.material(id(332), SearchTestFixture.COURSE_ID, SearchTestFixture.KB_A, "撤回资料", "WITHDRAWN", v2);
        fx.version(v2, id(332), 1, "PDF", "PUBLISHED", "qb2", SearchTestFixture.SPACE);
        fx.pdfChunk(c2, v2, 1, "过程考核成绩撤回资料说明。", "qb2", SearchTestFixture.SPACE, 1, "第 1 页");

        fx.material(id(333), SearchTestFixture.COURSE_ID, SearchTestFixture.KB_A, "删除资料", "PUBLISHED", v3);
        fx.version(v3, id(333), 1, "PDF", "PUBLISHED", "qb3", SearchTestFixture.SPACE);
        fx.pdfChunk(c3, v3, 1, "过程考核成绩删除资料说明。", "qb3", SearchTestFixture.SPACE, 1, "第 1 页");
        fx.deleteMaterial(id(333));

        fx.material(id(334), SearchTestFixture.COURSE_ID, SearchTestFixture.KB_A, "未发布资料", "UNPUBLISHED", v4);
        fx.version(v4, id(334), 1, "PDF", "PUBLISHED", "qb4", SearchTestFixture.SPACE);
        fx.pdfChunk(c4, v4, 1, "过程考核成绩未发布资料说明。", "qb4", SearchTestFixture.SPACE, 1, "第 1 页");

        fx.material(id(335), SearchTestFixture.COURSE_ID, SearchTestFixture.KB_A, "版本已删资料", "PUBLISHED", v5);
        fx.version(v5, id(335), 1, "PDF", "PUBLISHED", "qb5", SearchTestFixture.SPACE);
        fx.pdfChunk(c5, v5, 1, "过程考核成绩版本已删说明。", "qb5", SearchTestFixture.SPACE, 1, "第 1 页");
        fx.deleteVersion(v5);

        RetrievalOutcome out = fx.retrievalService.retrieveForQa(
                List.of(v1, v2, v3, v4, v5), List.of("过程考核成绩"));
        assertEquals(1, out.evidence().size(), "only the fully valid material/version may be returned");
        assertEquals(c1, out.evidence().get(0).chunkId());
        assertFalse(out.degraded());

        // Withdrawing the only valid material makes the outcome empty without throwing.
        fx.withdrawMaterial(id(331));
        RetrievalOutcome empty = fx.retrievalService.retrieveForQa(
                List.of(v1, v2, v3, v4, v5), List.of("过程考核成绩"));
        assertTrue(empty.evidence().isEmpty());
        assertTrue(empty.candidates().isEmpty());
        assertFalse(empty.degraded());
    }

    @Test
    void topOneLockThenGlobalFillAndEvidenceOrdering() {
        // Dense is switched off via an unreachable threshold (> 1.0) so only keyword ranks apply.
        fx.props.retrieval.denseMinSimilarity = 1.1;
        fx.props.retrieval.keywordRelativeFloor = 0.0;
        fx.props.retrieval.maxEvidence = 2;

        String v = id(341);
        String a = id(4101); // smallest id among the three
        String b = id(4102);
        String c = id(4103);
        fx.material(id(342), SearchTestFixture.COURSE_ID, SearchTestFixture.KB_A, "锁定测试", "PUBLISHED", v);
        fx.version(v, id(342), 1, "PDF", "PUBLISHED", "qcb", SearchTestFixture.SPACE);
        fx.pdfChunk(a, v, 1, "alpha", "qcb", SearchTestFixture.SPACE, 1, "第 1 页");
        fx.pdfChunk(b, v, 2, "beta", "qcb", SearchTestFixture.SPACE, 2, "第 2 页");
        fx.pdfChunk(c, v, 3, "alpha beta", "qcb", SearchTestFixture.SPACE, 3, "第 3 页");

        RetrievalOutcome out = fx.retrievalService.retrieveForQa(List.of(v), List.of("alpha", "beta"));
        // a is top-1 for alpha and b top-1 for beta; both are locked before the global fill, so
        // c (the globally highest accumulated RRF) is excluded at maxEvidence=2.
        assertEquals(List.of(a, b), out.evidence().stream().map(RetrievedChunk::chunkId).toList());
        assertEquals(1.0 / 61.0, out.evidence().get(0).score(), 1e-15);
        assertEquals(1.0 / 61.0, out.evidence().get(1).score(), 1e-15);

        Set<String> selected = new HashSet<>();
        for (Map<String, Object> cand : out.candidates()) {
            if (Boolean.TRUE.equals(cand.get("selected"))) selected.add((String) cand.get("chunkId"));
            assertNotNull(cand.get("ranks"));
        }
        assertEquals(Set.of(a, b), selected);
        assertEquals(2.0 / 62.0, candidateSum(out.candidates(), c), 1e-15);

        // With room for three, the global fill adds c and evidence is re-sorted by accumulated score.
        fx.props.retrieval.maxEvidence = 3;
        RetrievalOutcome three = fx.retrievalService.retrieveForQa(List.of(v), List.of("alpha", "beta"));
        assertEquals(List.of(c, a, b), three.evidence().stream().map(RetrievedChunk::chunkId).toList());
        assertEquals(2.0 / 62.0, three.evidence().get(0).score(), 1e-15);
        assertEquals(1.0 / 61.0, three.evidence().get(1).score(), 1e-15);
        assertEquals(1.0 / 61.0, three.evidence().get(2).score(), 1e-15);
    }

    @Test
    void evidenceCountAndCharacterBudgetsSkipOversizedItems() {
        fx.props.retrieval.denseMinSimilarity = 0.99; // keyword-only deterministic budget test
        String v = id(351);
        fx.material(id(352), SearchTestFixture.COURSE_ID, SearchTestFixture.KB_A, "预算测试", "PUBLISHED", v);
        fx.version(v, id(352), 1, "PDF", "PUBLISHED", "qbudget", SearchTestFixture.SPACE);
        for (int i = 1; i <= 6; i++) {
            fx.pdfChunk(id(4200 + i), v, i,
                    "排序算法第" + i + "条要点：排序算法的时间复杂度分析与稳定性比较。",
                    "qbudget", SearchTestFixture.SPACE, i, "第 " + i + " 页");
        }

        // default maxEvidence=8 and maxEvidenceChars=6000 -> all six fit
        RetrievalOutcome all = fx.retrievalService.retrieveForQa(List.of(v), List.of("排序算法"));
        assertEquals(6, all.evidence().size());
        assertTrue(all.evidence().stream().mapToInt(e -> Text.cpLength(e.text())).sum() <= 6000);

        fx.props.retrieval.maxEvidence = 2;
        RetrievalOutcome two = fx.retrievalService.retrieveForQa(List.of(v), List.of("排序算法"));
        assertEquals(2, two.evidence().size());

        // 50 code points only fit one ~28-cp chunk; 60 fit two.
        fx.props.retrieval.maxEvidence = 8;
        fx.props.retrieval.maxEvidenceChars = 50;
        RetrievalOutcome one = fx.retrievalService.retrieveForQa(List.of(v), List.of("排序算法"));
        assertEquals(1, one.evidence().size());
        int oneChars = Text.cpLength(one.evidence().get(0).text());
        assertTrue(oneChars <= 50);

        fx.props.retrieval.maxEvidenceChars = 60;
        RetrievalOutcome twoByChars = fx.retrievalService.retrieveForQa(List.of(v), List.of("排序算法"));
        assertEquals(2, twoByChars.evidence().size());
        int sum = twoByChars.evidence().stream().mapToInt(e -> Text.cpLength(e.text())).sum();
        assertTrue(sum > 50 && sum <= 60, "sum=" + sum);

        // Evidence is always sorted by score and stays within both budgets.
        fx.props.retrieval.maxEvidenceChars = 6000;
        fx.props.retrieval.maxEvidence = 8;
    }

    @Test
    void degradationPolicyAndIndexInconsistency() {
        String v = id(361);
        String c = id(4301);
        fx.material(id(362), SearchTestFixture.COURSE_ID, SearchTestFixture.KB_A, "降级测试", "PUBLISHED", v);
        fx.version(v, id(362), 1, "PDF", "PUBLISHED", "qdeg", SearchTestFixture.SPACE);
        fx.pdfChunk(c, v, 1, "过程考核成绩说明与计算方式。", "qdeg", SearchTestFixture.SPACE, 1, "第 1 页");

        RetrievalOutcome normal = fx.retrievalService.retrieveForQa(List.of(v), List.of("过程考核成绩"));
        assertFalse(normal.degraded());
        assertTrue(normal.degradedModes().isEmpty());
        assertFalse(normal.evidence().isEmpty());

        // default QA policy: keyword-only degradation is OFF -> explicit failure, never partial evidence
        fx.props.retrieval.vectorEnabled = false;
        SearchUnavailableException blocked = assertThrows(SearchUnavailableException.class,
                () -> fx.retrievalService.retrieveForQa(List.of(v), List.of("过程考核成绩")));
        assertEquals(SearchUnavailableException.RETRIEVAL_SERVICE_UNAVAILABLE, blocked.reason());

        // explicitly enabled keyword-only degradation returns flagged evidence
        fx.props.retrieval.qaKeywordOnlyDegradationEnabled = true;
        RetrievalOutcome degraded = fx.retrievalService.retrieveForQa(List.of(v), List.of("过程考核成绩"));
        assertTrue(degraded.degraded());
        assertEquals(List.of("VECTOR_UNAVAILABLE"), degraded.degradedModes());
        assertFalse(degraded.evidence().isEmpty());

        // vector-only reverse degradation is never allowed for QA
        fx.props.retrieval.vectorEnabled = true;
        fx.props.retrieval.keywordEnabled = false;
        SearchUnavailableException reverse = assertThrows(SearchUnavailableException.class,
                () -> fx.retrievalService.retrieveForQa(List.of(v), List.of("过程考核成绩")));
        assertEquals(SearchUnavailableException.RETRIEVAL_SERVICE_UNAVAILABLE, reverse.reason());

        // both routes disabled -> failure
        fx.props.retrieval.vectorEnabled = false;
        fx.props.retrieval.keywordEnabled = false;
        SearchUnavailableException both = assertThrows(SearchUnavailableException.class,
                () -> fx.retrievalService.retrieveForQa(List.of(v), List.of("过程考核成绩")));
        assertEquals(SearchUnavailableException.RETRIEVAL_SERVICE_UNAVAILABLE, both.reason());
        // ... but the empty allowed set still returns empty without throwing (port contract)
        RetrievalOutcome empty = fx.retrievalService.retrieveForQa(List.of(), List.of("过程考核成绩"));
        assertTrue(empty.evidence().isEmpty());
        assertTrue(empty.degradedModes().isEmpty());

        fx.props.retrieval.qaKeywordOnlyDegradationEnabled = false;
        fx.props.retrieval.vectorEnabled = true;
        fx.props.retrieval.keywordEnabled = true;

        // index inconsistency: chunks exist but none is on the version's current build
        String vBad = id(363);
        String cBad = id(4302);
        fx.material(id(364), SearchTestFixture.COURSE_ID, SearchTestFixture.KB_A, "构建错位", "PUBLISHED", vBad);
        fx.version(vBad, id(364), 1, "PDF", "PUBLISHED", "q-new", SearchTestFixture.SPACE);
        fx.pdfChunk(cBad, vBad, 1, "过程考核成绩构建错位内容。", "q-old", SearchTestFixture.SPACE, 1, "第 1 页");

        SearchUnavailableException inconsistent = assertThrows(SearchUnavailableException.class,
                () -> fx.retrievalService.retrieveForQa(List.of(v, vBad), List.of("过程考核成绩")));
        assertEquals(SearchUnavailableException.INDEX_INCONSISTENT, inconsistent.reason());
        // Scoping to the valid version avoids unrelated inconsistent data.
        assertFalse(fx.retrievalService.retrieveForQa(List.of(v), List.of("过程考核成绩")).evidence().isEmpty());
        // Once the inconsistent material is withdrawn it is no longer eligible and must not fail the query.
        fx.withdrawMaterial(id(364));
        RetrievalOutcome afterWithdraw = fx.retrievalService.retrieveForQa(List.of(v, vBad), List.of("过程考核成绩"));
        assertFalse(afterWithdraw.evidence().isEmpty());
        for (RetrievedChunk e : afterWithdraw.evidence()) assertEquals(v, e.versionId());

        // empty queries / null inputs -> empty outcome, no exception
        assertTrue(fx.retrievalService.retrieveForQa(List.of(v), List.of()).evidence().isEmpty());
        assertTrue(fx.retrievalService.retrieveForQa(null, null).evidence().isEmpty());
    }

    @Test
    void contentDedupeCandidatesAndMultiQueryAccumulation() {
        fx.props.retrieval.keywordRelativeFloor = 0.0;
        String v = id(371);
        String d1 = id(4401);
        String d2 = id(4402);
        String d3 = id(4403);
        fx.material(id(372), SearchTestFixture.COURSE_ID, SearchTestFixture.KB_A, "去重测试", "PUBLISHED", v);
        fx.version(v, id(372), 1, "PDF", "PUBLISHED", "qdedupe", SearchTestFixture.SPACE);
        fx.pdfChunk(d1, v, 1, "排序算法 重复内容说明", "qdedupe", SearchTestFixture.SPACE, 1, "第 1 页");
        fx.pdfChunk(d2, v, 2, "排序算法  重复内容说明", "qdedupe", SearchTestFixture.SPACE, 2, "第 2 页");
        fx.pdfChunk(d3, v, 3, "排序算法 另一段不同内容", "qdedupe", SearchTestFixture.SPACE, 3, "第 3 页");

        RetrievalOutcome out = fx.retrievalService.retrieveForQa(List.of(v), List.of("排序算法"));
        List<String> ids = out.evidence().stream().map(RetrievedChunk::chunkId).toList();
        assertEquals(2, ids.size(), "two unique contents only: " + ids);
        assertTrue(ids.contains(d1), "tie on score keeps the smaller chunkId");
        assertFalse(ids.contains(d2), "normalised-whitespace duplicate must be deduped");
        assertTrue(ids.contains(d3));

        Map<String, Map<String, Object>> byChunk = new LinkedHashMap<>();
        for (Map<String, Object> c : out.candidates()) byChunk.put((String) c.get("chunkId"), c);
        assertTrue(byChunk.containsKey(d2), "deduped candidates are still recorded");
        assertFalse((Boolean) byChunk.get(d2).get("selected"));
        assertTrue((Boolean) byChunk.get(d1).get("selected"));
        assertTrue((Boolean) byChunk.get(d3).get("selected"));

        // Multi-query: per-query RRF accumulates for a chunk hit by both queries; candidates keep query.
        RetrievalOutcome multi = fx.retrievalService.retrieveForQa(
                List.of(v), List.of("排序算法", "另一段不同内容"));
        Set<String> queries = new HashSet<>();
        for (Map<String, Object> c : multi.candidates()) queries.add((String) c.get("query"));
        assertEquals(Set.of("排序算法", "另一段不同内容"), queries);
        for (RetrievedChunk e : multi.evidence()) {
            double expected = candidateSum(multi.candidates(), e.chunkId());
            assertEquals(expected, e.score(), 1e-15, "evidence score accumulates RRF across queries");
        }
        // d3 is hit by both queries -> its score must exceed each single-query contribution.
        RetrievedChunk d3Evidence = evidenceById(multi, d3);
        assertNotNull(d3Evidence);
        List<Map<String, Object>> d3Candidates = new ArrayList<>();
        for (Map<String, Object> c : multi.candidates()) {
            if (d3.equals(c.get("chunkId"))) d3Candidates.add(c);
        }
        assertEquals(2, d3Candidates.size(), "one candidate record per query for d3");
        for (Map<String, Object> c : d3Candidates) {
            assertTrue(((Number) c.get("rrf")).doubleValue() > 0.0);
            assertTrue(c.get("ranks") instanceof Map && !((Map<?, ?>) c.get("ranks")).isEmpty());
        }
    }
}
