package cn.icla.search;

import cn.icla.common.Text;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SnippetBuilderTest {
    private final SnippetBuilder builder = new SnippetBuilder();
    private final TextAnalyzer analyzer = new TextAnalyzer();

    @Test
    void shortChunkIsReturnedWholeWithCodePointHighlights() {
        String text = "课程总评成绩 = 过程考核成绩 × 40% + 期末考试成绩 × 60%。";
        List<String> terms = analyzer.queryTerms("过程考核成绩");
        SnippetBuilder.Snippet sn = builder.build(text, terms, 240);
        assertFalse(sn.truncated());
        assertEquals(text, sn.text());
        assertValidHighlights(sn);
        assertEquals(3, sn.highlights().size());
        // "成绩" inside "总评成绩", the merged phrase "过程考核成绩", and "成绩" inside "期末考试成绩".
        assertEquals("成绩", Text.cpSubstring(sn.text(), sn.highlights().get(0).start(), sn.highlights().get(0).end()));
        SnippetBuilder.Highlight phrase = sn.highlights().get(1);
        assertEquals("过程考核成绩", Text.cpSubstring(sn.text(), phrase.start(), phrase.end()));
        assertEquals("成绩", Text.cpSubstring(sn.text(), sn.highlights().get(2).start(), sn.highlights().get(2).end()));
    }

    @Test
    void emojiCodePointIndicesAreNotUtf16Indices() {
        String text = "😀😀 过程考核成绩很重要。";
        SnippetBuilder.Snippet sn = builder.build(text, analyzer.queryTerms("过程考核成绩"), 240);
        assertFalse(sn.truncated());
        assertEquals(text, sn.text());
        assertEquals(1, sn.highlights().size());
        SnippetBuilder.Highlight h = sn.highlights().get(0);
        assertEquals(3, h.start());
        assertEquals(9, h.end());
        assertEquals("过程考核成绩", Text.cpSubstring(sn.text(), h.start(), h.end()));
        // The UTF-16 offset of the phrase is larger because each emoji takes two chars.
        assertTrue(sn.text().indexOf("过程考核成绩") > h.start());
    }

    @Test
    void longChunkIsWindowedAroundBestHitAtMost240CodePoints() {
        String filler = "这是一段与查询无关的课程说明文字，用于填充篇幅。";
        String text = filler.repeat(12) + "过程考核成绩由实验成绩与作业成绩构成。" + filler.repeat(12);
        assertTrue(Text.cpLength(text) > 240);
        SnippetBuilder.Snippet sn = builder.build(text, analyzer.queryTerms("过程考核成绩"), 240);
        assertTrue(sn.truncated());
        assertTrue(Text.cpLength(sn.text()) <= 240, "snippet code points=" + Text.cpLength(sn.text()));
        assertTrue(sn.text().startsWith("…"));
        assertTrue(sn.text().endsWith("…"));
        assertTrue(sn.text().contains("过程考核成绩"));
        assertValidHighlights(sn);
        SnippetBuilder.Highlight phrase = sn.highlights().stream()
                .filter(h -> Text.cpSubstring(sn.text(), h.start(), h.end()).equals("过程考核成绩"))
                .findFirst().orElseThrow();
        assertEquals(6, phrase.end() - phrase.start());
        for (SnippetBuilder.Highlight h : sn.highlights()) {
            String part = Text.cpSubstring(sn.text(), h.start(), h.end());
            assertTrue(part.contains("过程") || part.contains("考核") || part.contains("成绩"), part);
        }
    }

    @Test
    void longChunkWithoutMatchStartsAtBeginningAndHasNoHighlights() {
        String filler = "这是一段与查询无关的课程说明文字，用于填充篇幅。";
        String text = filler.repeat(20);
        SnippetBuilder.Snippet sn = builder.build(text, List.of("不存在的词"), 240);
        assertTrue(sn.truncated());
        assertTrue(sn.highlights().isEmpty());
        assertTrue(Text.cpLength(sn.text()) <= 240);
        assertTrue(sn.text().startsWith("这是一段"));
        assertTrue(sn.text().endsWith("…"));
    }

    @Test
    void longEmojiTextWindowKeepsCodePointIntegrity() {
        String text = "😀".repeat(200) + "过程考核成绩" + "😀".repeat(100);
        assertEquals(306, Text.cpLength(text));
        SnippetBuilder.Snippet sn = builder.build(text, analyzer.queryTerms("过程考核成绩"), 240);
        assertTrue(sn.truncated());
        assertEquals(240, Text.cpLength(sn.text()));
        assertEquals(sn.text().codePointCount(0, sn.text().length()), Text.cpLength(sn.text()));
        assertTrue(sn.text().contains("过程考核成绩"));
        assertValidHighlights(sn);
        SnippetBuilder.Highlight phrase = sn.highlights().stream()
                .filter(h -> Text.cpSubstring(sn.text(), h.start(), h.end()).equals("过程考核成绩"))
                .findFirst().orElseThrow();
        assertEquals(200, phrase.start());
        assertEquals(206, phrase.end());
    }

    @Test
    void highlightsAreCappedAtTenAndRemainOrdered() {
        String text = String.join(" ", java.util.Collections.nCopies(20, "成绩"));
        SnippetBuilder.Snippet sn = builder.build(text, List.of("成绩"), 240);
        assertFalse(sn.truncated());
        assertEquals(10, sn.highlights().size());
        assertValidHighlights(sn);
        assertEquals("成绩", Text.cpSubstring(sn.text(), sn.highlights().get(0).start(), sn.highlights().get(0).end()));
    }

    @Test
    void englishTokensRespectWordBoundariesAndFullWidthIsMappedBack() {
        String text = "使用 MySQL 数据库，学习 SQL 语言，SQL 是结构化查询语言。";
        SnippetBuilder.Snippet sn = builder.build(text, List.of("sql"), 240);
        assertValidHighlights(sn);
        assertEquals(2, sn.highlights().size());
        for (SnippetBuilder.Highlight h : sn.highlights()) {
            assertEquals("SQL", Text.cpSubstring(sn.text(), h.start(), h.end()));
        }

        String fullWidth = "协议采用 ＴＣＰ 三次握手建立连接。";
        SnippetBuilder.Snippet fw = builder.build(fullWidth, List.of("tcp"), 240);
        assertEquals(1, fw.highlights().size());
        assertEquals("ＴＣＰ", Text.cpSubstring(fw.text(), fw.highlights().get(0).start(), fw.highlights().get(0).end()));
    }

    @Test
    void exact240IsNotTruncatedAndLimitClampsTo240() {
        String exactly = "a".repeat(240);
        SnippetBuilder.Snippet sn = builder.build(exactly, List.of("a"), 240);
        assertFalse(sn.truncated());
        assertEquals(240, Text.cpLength(sn.text()));

        String longText = "a".repeat(500);
        SnippetBuilder.Snippet clamped = builder.build(longText, List.of("a"), 500);
        assertTrue(clamped.truncated());
        assertEquals(240, Text.cpLength(clamped.text()));
    }

    @Test
    void emptyTextAndNullTermsAreHandled() {
        SnippetBuilder.Snippet sn = builder.build("", List.of("成绩"), 240);
        assertFalse(sn.truncated());
        assertEquals("", sn.text());
        assertTrue(sn.highlights().isEmpty());
        SnippetBuilder.Snippet sn2 = builder.build("短文本", null, 240);
        assertEquals("短文本", sn2.text());
        assertTrue(sn2.highlights().isEmpty());
    }

    private static void assertValidHighlights(SnippetBuilder.Snippet sn) {
        int len = Text.cpLength(sn.text());
        int previousEnd = 0;
        assertTrue(sn.highlights().size() <= 10);
        for (SnippetBuilder.Highlight h : sn.highlights()) {
            assertTrue(h.start() >= 0, "negative start");
            assertTrue(h.start() < h.end(), "empty highlight");
            assertTrue(h.end() <= len, "highlight beyond snippet");
            assertTrue(h.start() >= previousEnd, "highlights must be sorted and non-overlapping");
            previousEnd = h.end();
        }
        assertTrue(Text.cpLength(sn.text()) <= 240);
    }
}
