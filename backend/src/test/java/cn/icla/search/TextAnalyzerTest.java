package cn.icla.search;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TextAnalyzerTest {
    private final TextAnalyzer analyzer = new TextAnalyzer();

    @Test
    void nfkcAndLowerCase() {
        assertEquals("abc123", analyzer.normalize("ＡＢＣ１２３"));
        assertEquals("quicksort", analyzer.normalize("QuickSort"));
        assertEquals("", analyzer.normalize(null));
        assertEquals(List.of("abc", "tcp"), analyzer.indexTerms("ＡＢＣ 和 ＴＣＰ"));
    }

    @Test
    void chineseBigramsWithStopWordRemoval() {
        assertEquals(List.of("过程", "程考", "考核", "核成", "成绩"), analyzer.indexTerms("过程考核成绩"));
        // 怎么/如何/什么/是/的 are removed before n-grams are formed, so no cross-stop-word bigram leaks.
        assertEquals(List.of("成绩", "计算"), analyzer.indexTerms("成绩怎么计算"));
        assertEquals(List.of("快速", "速排", "排序", "序算", "算法"), analyzer.indexTerms("什么是快速排序算法"));
        assertEquals(List.of("过程", "考核"), analyzer.indexTerms("过程的考核"));
        assertEquals(List.of("过程", "考核"), analyzer.indexTerms("过程与考核"));
        assertTrue(analyzer.indexTerms("的").isEmpty());
        assertTrue(analyzer.indexTerms("以及").isEmpty());
    }

    @Test
    void singleHanCharacterFallback() {
        assertEquals(List.of("分"), analyzer.indexTerms("分"));
        assertEquals(List.of("分数"), analyzer.indexTerms("分数"));
        assertEquals(List.of("分", "数"), analyzer.indexTerms("分 数"));
    }

    @Test
    void englishWordsAtLeastTwoCharactersAndStopWordsRemoved() {
        List<String> terms = analyzer.indexTerms("What is the difference between TCP and UDP? A QuickSort uses O(n log n) time.");
        assertTrue(terms.contains("tcp"));
        assertTrue(terms.contains("udp"));
        assertTrue(terms.contains("quicksort"));
        assertTrue(terms.contains("time"));
        assertFalse(terms.contains("a"));
        assertFalse(terms.contains("o"));
        assertFalse(terms.contains("n"));
        assertFalse(terms.contains("what"));
        assertFalse(terms.contains("the"));
        assertFalse(terms.contains("difference"));
        assertFalse(terms.contains("between"));
    }

    @Test
    void mixedChineseEnglishRun() {
        assertEquals(List.of("tcp", "三次", "次握", "握手", "http", "协议"),
                analyzer.indexTerms("TCP 三次握手与 HTTP 协议"));
    }

    @Test
    void aliasExpansionIsQuerySideOnlyAndDeterministic() {
        List<String> quick = analyzer.queryTerms("快速排序");
        assertEquals(List.of("快速", "速排", "排序", "快排", "quicksort"), quick);
        List<String> shortcut = analyzer.queryTerms("快排");
        assertTrue(shortcut.contains("快排"));
        assertTrue(shortcut.contains("快速"));
        assertTrue(shortcut.contains("排序"));
        assertTrue(shortcut.contains("quicksort"));
        List<String> handshake = analyzer.queryTerms("三次握手");
        assertTrue(handshake.contains("三次"));
        assertTrue(handshake.contains("三路"));
        assertTrue(handshake.contains("握手"));
        // Index-side analysis is not expanded.
        assertFalse(analyzer.indexTerms("快速排序").contains("quicksort"));
        assertFalse(analyzer.indexTerms("快排").contains("快速"));
        // repeated calls are identical
        assertEquals(quick, analyzer.queryTerms("快速排序"));
        // ordinary query is unchanged apart from analysis
        assertEquals(List.of("过程", "程考", "考核", "核成", "成绩", "平时", "时成"), analyzer.queryTerms("过程考核成绩"));
    }

    @Test
    void embeddingFeaturesCarryBigramTrigramUnigramWeights() {
        List<TextAnalyzer.Feature> features = analyzer.documentEmbeddingFeatures("过程考核");
        assertTrue(features.stream().anyMatch(f -> f.token().equals("过程") && f.weight() == 1.0));
        assertTrue(features.stream().anyMatch(f -> f.token().equals("过程考") && f.weight() == 0.5));
        assertTrue(features.stream().anyMatch(f -> f.token().equals("过") && f.weight() == 0.25));
        assertTrue(features.stream().anyMatch(f -> f.token().equals("程")));
        assertTrue(features.stream().anyMatch(f -> f.token().equals("核")));
        assertTrue(features.stream().noneMatch(f -> f.token().equals("考") && f.weight() == 1.0));
        List<TextAnalyzer.Feature> query = analyzer.queryEmbeddingFeatures("快速排序");
        assertTrue(query.stream().anyMatch(f -> f.token().equals("快速") && f.weight() == 1.0));
        assertTrue(query.stream().anyMatch(f -> f.token().equals("quicksort")));
    }

    @Test
    void contentFingerprintNormalisesWhitespaceZeroWidthAndNfkc() {
        String a = analyzer.contentFingerprint("过程考核  成绩");
        String b = analyzer.contentFingerprint("  过程考核\u200B 成绩\n");
        String c = analyzer.contentFingerprint("过程考核\t成绩");
        assertEquals(a, b);
        assertEquals(a, c);
        assertNotEquals(a, analyzer.contentFingerprint("过程考核 成绩 其他"));
        assertEquals(64, a.length());
        // NFKC is applied, case is not folded by the fingerprint.
        assertEquals(analyzer.contentFingerprint("ＡＢＣ"), analyzer.contentFingerprint("ABC"));
        assertNotEquals(analyzer.contentFingerprint("ABC"), analyzer.contentFingerprint("abc"));
        assertEquals(analyzer.contentFingerprint(""), analyzer.contentFingerprint("  \n "));
    }
}
