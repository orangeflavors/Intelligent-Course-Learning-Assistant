package cn.icla.search;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class EmbeddingServiceTest {
    private final TextAnalyzer analyzer = new TextAnalyzer();
    private final EmbeddingService embeddings = new EmbeddingService(analyzer);

    @Test
    void dimensionNormDeterminismAndSelfCosine() {
        float[] v1 = embeddings.embedText("过程考核成绩占总评的百分之四十。");
        float[] v2 = embeddings.embedText("过程考核成绩占总评的百分之四十。");
        assertEquals(EmbeddingService.DIMENSIONS, v1.length);
        assertEquals(EmbeddingService.DIMENSIONS, 1024);
        double norm = 0.0;
        for (float x : v1) norm += (double) x * x;
        assertEquals(1.0, Math.sqrt(norm), 1e-5);
        for (int i = 0; i < v1.length; i++) assertEquals(v1[i], v2[i], 0.0f);
        assertEquals(1.0, embeddings.cosine(v1, v2), 1e-5);

        // A fresh instance produces exactly the same vector (no randomness / process state).
        EmbeddingService other = new EmbeddingService(new TextAnalyzer());
        float[] v3 = other.embedText("过程考核成绩占总评的百分之四十。");
        for (int i = 0; i < v1.length; i++) assertEquals(v1[i], v3[i], 0.0f);
    }

    @Test
    void zeroVectorForStopWordsOnlyAndCosineIsSafe() {
        float[] zero = embeddings.embedText("的 了 是 the and");
        double norm = 0.0;
        for (float x : zero) norm += x * x;
        assertEquals(0.0, norm, 0.0);
        assertEquals(0.0, embeddings.cosine(zero, embeddings.embedQuery("过程考核成绩")), 0.0);
        assertEquals(0.0, embeddings.cosine(zero, zero), 0.0);
        assertEquals(0.0, embeddings.maxWindowCosine(embeddings.embedQuery("过程考核成绩"), ""), 0.0);
    }

    @Test
    void relatedTextScoresHigherThanUnrelatedAtDefaultThreshold() {
        float[] query = embeddings.embedQuery("快速排序");
        double related = embeddings.maxWindowCosine(query,
                "快速排序是一种分治排序算法，平均时间复杂度为 O(n log n)，最坏情况下为 O(n^2)。");
        double unrelated = embeddings.maxWindowCosine(query,
                "课程总评成绩由过程考核成绩与期末考试成绩按比例构成，满分一百分。");
        assertTrue(related > 0.16, "related cosine=" + related);
        assertTrue(unrelated < 0.16, "unrelated cosine=" + unrelated);
        assertTrue(related > unrelated);
    }

    @Test
    void aliasExpandedQueryStillFindsTheSynonymChunk() {
        float[] quick = embeddings.embedQuery("快排");
        double related = embeddings.maxWindowCosine(quick,
                "快速排序采用分治思想，通过一趟划分将待排序列分成独立的两部分。");
        assertTrue(related > 0.16, "related cosine=" + related);
        float[] handshake = embeddings.embedQuery("三次握手");
        double handshakeScore = embeddings.maxWindowCosine(handshake,
                "TCP 建立连接时需要完成三路握手：客户端发送 SYN，服务端回复 SYN+ACK，客户端再发送 ACK。");
        assertTrue(handshakeScore > 0.16, "handshake cosine=" + handshakeScore);
    }

    @Test
    void windowMaximumFindsTargetDeepInsideLongChunk() {
        String filler = "本课程的教学安排包括课堂讲授、案例分析、小组讨论以及课后练习等环节，学生应当按时完成各项学习任务。";
        String chunk = filler + filler + filler + filler
                + "过程考核成绩占总评成绩的百分之四十，由实验成绩与作业成绩共同构成。"
                + filler + filler + filler;
        float[] query = embeddings.embedQuery("过程考核成绩");
        double windowed = embeddings.maxWindowCosine(query, chunk);
        double whole = embeddings.cosine(query, embeddings.embedText(chunk));
        assertTrue(windowed > 0.16, "windowed cosine=" + windowed + " whole=" + whole);
        assertTrue(windowed > whole, "windowed=" + windowed + " whole=" + whole);
    }

    @Test
    void windowsAreBoundedAndCoverLongSentences() {
        String sentence = "快速排序".repeat(60); // 240 code points, no sentence punctuation
        List<String> windows = EmbeddingService.windows(sentence);
        assertTrue(windows.size() > 1);
        int max = 0;
        for (String w : windows) {
            int len = w.codePointCount(0, w.length());
            max = Math.max(max, len);
            assertTrue(len <= EmbeddingService.WINDOW_CODE_POINTS, "window too long: " + len);
        }
        // Last window reaches the end of the sentence.
        assertTrue(windows.get(windows.size() - 1).endsWith("快速排序"));
        assertEquals(windows, EmbeddingService.windows(sentence));

        List<String> shortOnes = EmbeddingService.windows("第一句。第二句！第三句？");
        assertTrue(shortOnes.size() >= 1);
        for (String w : shortOnes) assertTrue(w.codePointCount(0, w.length()) <= 80);
        assertTrue(EmbeddingService.windows("   ").isEmpty());
    }

    @Test
    void smallVectorOperationsAreBounded() {
        float[] a = embeddings.embedQuery("成绩");
        float[] b = embeddings.embedQuery("课程");
        double c = embeddings.cosine(a, b);
        assertTrue(c >= -1.0 && c <= 1.0);
        assertFalse(Double.isNaN(c));
    }
}
