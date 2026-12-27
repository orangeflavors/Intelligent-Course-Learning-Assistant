package cn.icla.search;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ChunkLocatorsTest {
    private static ChunkRecord chunk(String locatorType, String fileType, String label, String headingPath,
                                     Integer pageStart, Integer pageEnd, Integer paraStart, Integer paraEnd,
                                     Integer slideStart, Integer slideEnd, Integer lineStart, Integer lineEnd) {
        return new ChunkRecord("c", "v", 3, "text", "text", locatorType, pageStart, pageEnd,
                paraStart, paraEnd, slideStart, slideEnd, lineStart, lineEnd, headingPath,
                0, 4, "h", "build", "space", 1, label, "m", "资料", 1, fileType, "kb", "知识库",
                null, "PUBLISHED", "PUBLISHED");
    }

    @Test
    void pdfLocatorAndDatabaseLabelWins() {
        ChunkRecord c = chunk("PDF", "PDF", "第 3 页", null, 3, 3, null, null, null, null, null, null);
        Map<String, Object> loc = ChunkLocators.locator(c);
        assertEquals("PDF", loc.get("type"));
        assertEquals(3, loc.get("pageStart"));
        assertEquals(3, loc.get("pageEnd"));
        assertEquals(3, loc.size());
        assertEquals("第 3 页", ChunkLocators.label(c));
    }

    @Test
    void fallbackLabelsForEveryLocatorType() {
        assertEquals("第 3–4 页", ChunkLocators.label(
                chunk("PDF", "PDF", null, null, 3, 4, null, null, null, null, null, null)));
        assertEquals("段落 12–14 · 3.2 总评构成", ChunkLocators.label(
                chunk("DOCX", "DOCX", " ", "[\"第3章 成绩评定\",\"3.2 总评构成\"]", null, null, 12, 14, null, null, null, null)));
        assertEquals("幻灯片 4", ChunkLocators.label(
                chunk("PPTX", "PPTX", null, null, null, null, null, null, 4, 4, null, null)));
        assertEquals("第 10–18 行", ChunkLocators.label(
                chunk("TXT", "TXT", null, null, null, null, null, null, null, null, 10, 18)));
        assertEquals("第 20 行 · 实验评分细则", ChunkLocators.label(
                chunk("MARKDOWN", "MARKDOWN", null, "实验评分细则", null, null, null, null, null, null, 20, 20)));
    }

    @Test
    void locatorIncludesOnlyNonNullFieldsAndParsedHeadingPath() {
        Map<String, Object> docx = ChunkLocators.locator(chunk("DOCX", "DOCX", "段落 12–14",
                "[\"第3章 成绩评定\",\"3.2 总评构成\"]", null, null, 12, 14, null, null, null, null));
        assertEquals("DOCX", docx.get("type"));
        assertEquals(12, docx.get("paragraphStart"));
        assertEquals(14, docx.get("paragraphEnd"));
        assertEquals(List.of("第3章 成绩评定", "3.2 总评构成"), docx.get("headingPath"));
        assertFalse(docx.containsKey("pageStart"));
        assertFalse(docx.containsKey("lineStart"));

        Map<String, Object> markdown = ChunkLocators.locator(chunk("MARKDOWN", "MARKDOWN", null,
                "实验评分细则\n过程考核", null, null, null, null, null, null, 20, 28));
        assertEquals("MARKDOWN", markdown.get("type"));
        assertEquals(20, markdown.get("lineStart"));
        assertEquals(28, markdown.get("lineEnd"));
        assertEquals(List.of("实验评分细则", "过程考核"), markdown.get("headingPath"));

        Map<String, Object> plainPath = ChunkLocators.locator(chunk("TXT", "TXT", null,
                "一级 > 二级", null, null, null, null, null, null, 1, 2));
        assertEquals(List.of("一级", "二级"), plainPath.get("headingPath"));
    }

    @Test
    void locatorTypeFallsBackToFileTypeWhenMissingOrUnknown() {
        ChunkRecord missing = chunk(null, "MARKDOWN", null, null, null, null, null, null, null, null, 5, 6);
        assertEquals("MARKDOWN", ChunkLocators.locator(missing).get("type"));
        assertEquals("第 5–6 行", ChunkLocators.label(missing));
        ChunkRecord weird = chunk("UNKNOWN", "PDF", null, null, 2, 2, null, null, null, null, null, null);
        assertEquals("PDF", ChunkLocators.locator(weird).get("type"));
        assertEquals("第 2 页", ChunkLocators.label(weird));
    }

    @Test
    void headingPathParsingIsForgiving() {
        assertTrue(ChunkLocators.headingPath(null).isEmpty());
        assertTrue(ChunkLocators.headingPath("  ").isEmpty());
        assertEquals(List.of("A", "B"), ChunkLocators.headingPath("[\"A\", \"B\"]"));
        assertEquals(List.of("A", "B"), ChunkLocators.headingPath("A\nB"));
        assertEquals(List.of("A", "B"), ChunkLocators.headingPath("A → B"));
        // invalid JSON falls back to plain splitting rather than throwing
        assertEquals(List.of("[坏的", "路径"), ChunkLocators.headingPath("[坏的 > 路径"));
    }
}
