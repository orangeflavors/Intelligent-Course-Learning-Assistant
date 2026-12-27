package cn.icla.search;

import cn.icla.config.IclaProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class HybridRankerTest {
    private IclaProperties props;
    private HybridRanker ranker;

    @BeforeEach
    void setUp() {
        props = new IclaProperties();
        props.retrieval.rrfK = 60;
        props.retrieval.denseMinSimilarity = 0.16;
        props.retrieval.keywordRelativeFloor = 0.30;
        props.retrieval.denseTopK = 30;
        props.retrieval.keywordTopK = 30;
        TextAnalyzer analyzer = new TextAnalyzer();
        ranker = new HybridRanker(analyzer, new EmbeddingService(analyzer), props);
    }

    private static ChunkRecord chunk(String id, String text) {
        return new ChunkRecord(
                id, "v-" + id, 1, text, text, "TXT", null, null, null, null, null, null,
                1, 1, null, 0, text.length(), "h-" + id, "build", "space", 0, "第 1 行",
                "m-" + id, "资料 " + id, 1, "TXT", "kb1", "知识库", null, "PUBLISHED", "PUBLISHED");
    }

    private static List<String> ids(List<HybridRanker.Fused> pool) {
        return pool.stream().map(f -> f.chunk().chunkId()).toList();
    }

    private static List<String> rankedIds(HybridRanker.QueryResult qr) {
        return qr.ranked().stream().map(c -> c.chunk().chunkId()).toList();
    }

    @Test
    void keywordBm25RanksAndRrfFormula() {
        props.retrieval.keywordRelativeFloor = 0.0;
        List<ChunkRecord> chunks = List.of(
                chunk("a", "alpha beta gamma"),
                chunk("b", "alpha beta"),
                chunk("c", "gamma delta"),
                chunk("d", "epsilon zeta"));
        HybridRanker.HybridResult r = ranker.rank(chunks, List.of("alpha beta gamma"), 10, 10, false, true);
        HybridRanker.QueryResult qr = r.perQuery().get(0);
        assertEquals(List.of("a", "b", "c"), rankedIds(qr));
        assertEquals(3, qr.candidates().size());
        assertTrue(qr.candidates().stream().noneMatch(c -> c.chunk().chunkId().equals("d")));
        for (HybridRanker.Candidate c : qr.ranked()) {
            assertNull(c.denseRank());
            assertNotNull(c.keywordRank());
            assertEquals(1.0 / (60 + c.keywordRank()), c.rrf(), 1e-15);
        }
        assertEquals(1, qr.candidates().get(0).keywordRank());
        assertEquals(List.of("a", "b", "c"), ids(r.pool()));
        assertEquals(1.0 / 61, r.pool().get(0).score(), 1e-15);
        assertTrue(r.pool().get(0).score() > r.pool().get(1).score());
        assertTrue(r.pool().get(1).score() > r.pool().get(2).score());
    }

    @Test
    void fusionUsesBothRoutesAndEqualRrfWeights() {
        props.retrieval.denseMinSimilarity = -1.0; // include every doc with a window
        props.retrieval.keywordRelativeFloor = 0.0;
        List<ChunkRecord> chunks = List.of(
                chunk("a", "快速排序是一种分治算法"),
                chunk("b", "课程考核成绩说明"),
                chunk("c", "快速排序与冒泡排序比较"));
        HybridRanker.HybridResult r = ranker.rank(chunks, List.of("快速排序"), 10, 10, true, true);
        HybridRanker.QueryResult qr = r.perQuery().get(0);
        assertEquals(3, qr.candidates().size());
        boolean both = false;
        boolean denseOnly = false;
        for (HybridRanker.Candidate c : qr.candidates()) {
            assertNotNull(c.denseRank());
            if (c.keywordRank() != null) both = true;
            else denseOnly = true;
            double expected = 1.0 / (60 + c.denseRank())
                    + (c.keywordRank() == null ? 0.0 : 1.0 / (60 + c.keywordRank()));
            assertEquals(expected, c.rrf(), 1e-15);
        }
        assertTrue(both, "at least one candidate should be hit by both routes");
        assertTrue(denseOnly, "unrelated text should still be a dense candidate when threshold is -1");
        // Pool sorted by score DESC, chunkId ASC.
        List<HybridRanker.Fused> sorted = new ArrayList<>(r.pool());
        sorted.sort(Comparator.comparingDouble(HybridRanker.Fused::score).reversed()
                .thenComparing(f -> f.chunk().chunkId()));
        assertEquals(ids(sorted), ids(r.pool()));
        for (int i = 1; i < r.pool().size(); i++) {
            assertTrue(r.pool().get(i - 1).score() >= r.pool().get(i).score());
        }
    }

    @Test
    void contentDedupeKeepsHighestRrfAndRecordsDuplicatesInCandidates() {
        props.retrieval.keywordRelativeFloor = 0.0;
        List<ChunkRecord> chunks = List.of(
                chunk("d1", "重复内容 快速排序 快速排序"),
                chunk("d2", "重复内容  快速排序 快速排序"), // same normalised content as d1
                chunk("c", "其他内容 快速排序"));
        HybridRanker.HybridResult r = ranker.rank(chunks, List.of("快速排序"), 10, 10, false, true);
        HybridRanker.QueryResult qr = r.perQuery().get(0);
        // Route candidates still list the duplicate; ranked removes it (tie: smaller chunkId d1 kept).
        assertEquals(List.of("d1", "d2", "c"), qr.candidates().stream().map(c -> c.chunk().chunkId()).toList());
        assertEquals(List.of("d1", "c"), rankedIds(qr));
        assertEquals(List.of("d1", "c"), ids(r.pool()));
        assertEquals(1, r.pool().stream().filter(f -> f.chunk().chunkId().equals("d1")).count());
        assertTrue(r.pool().stream().noneMatch(f -> f.chunk().chunkId().equals("d2")));
    }

    @Test
    void keywordRelativeFloorAndTopKFilterWeakCandidates() {
        List<ChunkRecord> chunks = List.of(
                chunk("a", "alpha alpha alpha alpha"),
                chunk("b", "alpha beta"),
                chunk("c", "beta gamma"));
        // topK=10, floor=0.9 -> only the dominant score survives.
        props.retrieval.keywordRelativeFloor = 0.9;
        HybridRanker.HybridResult strict = ranker.rank(chunks, List.of("alpha"), 10, 10, false, true);
        assertEquals(List.of("a"), rankedIds(strict.perQuery().get(0)));

        props.retrieval.keywordRelativeFloor = 0.0;
        HybridRanker.HybridResult loose = ranker.rank(chunks, List.of("alpha"), 10, 10, false, true);
        assertEquals(List.of("a", "b"), rankedIds(loose.perQuery().get(0)));

        HybridRanker.HybridResult top1 = ranker.rank(chunks, List.of("alpha"), 10, 1, false, true);
        assertEquals(List.of("a"), rankedIds(top1.perQuery().get(0)));
    }

    @Test
    void denseThresholdAndTopK() {
        props.retrieval.denseMinSimilarity = 0.99;
        List<ChunkRecord> chunks = List.of(
                chunk("a", "过程考核成绩占总评成绩的百分之四十。"),
                chunk("b", "课程成绩由期末考试成绩与平时表现共同构成。"));
        HybridRanker.HybridResult none = ranker.rank(chunks, List.of("过程考核成绩"), 10, 10, true, false);
        assertTrue(none.pool().isEmpty());
        assertTrue(none.perQuery().get(0).candidates().isEmpty());

        props.retrieval.denseMinSimilarity = 0.05;
        HybridRanker.HybridResult some = ranker.rank(chunks, List.of("过程考核成绩"), 10, 10, true, false);
        assertFalse(some.pool().isEmpty());
        for (HybridRanker.Candidate c : some.perQuery().get(0).candidates()) {
            assertNotNull(c.denseRank());
            assertNull(c.keywordRank());
            assertEquals(1.0 / (60 + c.denseRank()), c.rrf(), 1e-15);
        }
        HybridRanker.HybridResult limited = ranker.rank(chunks, List.of("过程考核成绩"), 1, 10, true, false);
        assertEquals(1, limited.perQuery().get(0).candidates().size());
    }

    @Test
    void multiQueryRrfAccumulatesAndTieBreaksByChunkId() {
        props.retrieval.keywordRelativeFloor = 0.0;
        List<ChunkRecord> chunks = List.of(
                chunk("a", "alpha beta"),
                chunk("b", "alpha"),
                chunk("c", "beta"));
        HybridRanker.HybridResult r = ranker.rank(chunks, List.of("alpha", "beta"), 10, 10, false, true);
        assertEquals(2, r.perQuery().size());
        assertEquals("alpha", r.perQuery().get(0).query());
        assertEquals("beta", r.perQuery().get(1).query());
        assertEquals(List.of("b", "a"), rankedIds(r.perQuery().get(0)));
        assertEquals(List.of("c", "a"), rankedIds(r.perQuery().get(1)));

        // a is top-2 in both queries -> accumulated 2 * 1/62; b and c tie at 1/61 -> chunkId ASC.
        assertEquals(List.of("a", "b", "c"), ids(r.pool()));
        assertEquals(2.0 / 62.0, r.pool().get(0).score(), 1e-15);
        assertEquals(1.0 / 61.0, r.pool().get(1).score(), 1e-15);
        assertEquals(1.0 / 61.0, r.pool().get(2).score(), 1e-15);
    }

    @Test
    void keywordTieIsBrokenByChunkId() {
        props.retrieval.keywordRelativeFloor = 0.0;
        // Same length and same tf -> identical BM25 score; ids decide the order.
        List<ChunkRecord> chunks = List.of(chunk("z", "alpha x1"), chunk("a", "alpha x2"));
        HybridRanker.HybridResult r = ranker.rank(chunks, List.of("alpha"), 10, 10, false, true);
        assertEquals(List.of("a", "z"), rankedIds(r.perQuery().get(0)));
        assertEquals(1.0 / 61.0, r.pool().get(0).score(), 1e-15);
        assertEquals(1.0 / 62.0, r.pool().get(1).score(), 1e-15);
    }

    @Test
    void stopWordOnlyQueryAndEmptyInputsProduceEmptyResults() {
        List<ChunkRecord> chunks = List.of(chunk("a", "过程考核成绩"));
        HybridRanker.HybridResult stop = ranker.rank(chunks, List.of("的"), 10, 10, true, true);
        assertTrue(stop.pool().isEmpty());
        assertEquals(1, stop.perQuery().size());
        assertTrue(stop.perQuery().get(0).candidates().isEmpty());

        HybridRanker.HybridResult noQueries = ranker.rank(chunks, List.of(), 10, 10, true, true);
        assertTrue(noQueries.pool().isEmpty());
        assertTrue(noQueries.perQuery().isEmpty());
        HybridRanker.HybridResult noChunks = ranker.rank(List.of(), List.of("成绩"), 10, 10, true, true);
        assertTrue(noChunks.pool().isEmpty());
    }

    @Test
    void unavailableRoutesContributeNothing() {
        props.retrieval.keywordRelativeFloor = 0.0;
        List<ChunkRecord> chunks = List.of(chunk("a", "alpha beta gamma"));
        HybridRanker.HybridResult none = ranker.rank(chunks, List.of("alpha"), 10, 10, false, false);
        assertTrue(none.pool().isEmpty());
        HybridRanker.HybridResult denseOnly = ranker.rank(chunks, List.of("alpha"), 10, 10, true, false);
        assertTrue(denseOnly.pool().stream().allMatch(f -> true));
        for (HybridRanker.Candidate c : denseOnly.perQuery().get(0).candidates()) {
            assertNull(c.keywordRank());
        }
        HybridRanker.HybridResult keywordOnly = ranker.rank(chunks, List.of("alpha"), 10, 10, false, true);
        for (HybridRanker.Candidate c : keywordOnly.perQuery().get(0).candidates()) {
            assertNull(c.denseRank());
        }
        assertFalse(keywordOnly.pool().isEmpty());
    }
}
