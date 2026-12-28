package cn.icla.content;

import cn.icla.common.ApiException;
import cn.icla.common.Ids;
import cn.icla.common.Json;
import cn.icla.common.Text;
import cn.icla.parser.DocumentInspector;
import cn.icla.parser.DocumentParser;
import cn.icla.parser.ExtractedDocument;
import cn.icla.parser.FileKind;
import cn.icla.parser.Locator;
import cn.icla.parser.ParseWarning;
import cn.icla.parser.ParsedChunk;
import cn.icla.parser.ParserException;
import cn.icla.parser.SearchText;
import cn.icla.parser.TextChunker;
import cn.icla.parser.UploadInspect;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Pure unit tests for upload inspection, extraction, chunking and locating (no Spring context). */
class ParserUnitTest {
    private static final long MAX_BYTES = 50L * 1024 * 1024;
    private static final int MAX_PAGES = 200;
    private static final int MAX_CHARS = 2_000_000;

    private static final String W_NS = "http://schemas.openxmlformats.org/wordprocessingml/2006/main";
    private static final String A_NS = "http://schemas.openxmlformats.org/drawingml/2006/main";
    private static final String P_NS = "http://schemas.openxmlformats.org/presentationml/2006/main";
    private static final String R_NS = "http://schemas.openxmlformats.org/officeDocument/2006/relationships";

    // ------------------------------------------------------------------ TXT / chunking

    @Test
    void txtChunkingRespectsParagraphBoundariesAndLineLocators() {
        String line1 = "第一段：课程总评成绩由过程考核与期末考试共同构成。";
        String line2 = "第二段：过程考核成绩包括实验成绩与作业成绩两部分。";
        String line3 = "第三段：期末考试采用闭卷形式，重点考查课程核心概念与综合应用能力。";
        String text = line1 + "\n" + line2 + "\n\n" + line3;
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);

        ExtractedDocument doc = DocumentParser.parse(FileKind.TXT, bytes, MAX_CHARS, MAX_BYTES);
        assertEquals(3, doc.blocks().size());
        assertEquals(4, doc.blocks().get(2).locator().lineStart(), "blank lines still count for line numbers");
        assertEquals(0, doc.blocks().get(0).charStart());
        assertEquals(Text.cpLength(text.replace("\n\n", "\n")), doc.extractedCharCount());

        List<ParsedChunk> chunks = TextChunker.chunk(doc, 60, 80, "build-1", "local-hash-1024");
        assertEquals(2, chunks.size());

        ParsedChunk first = chunks.get(0);
        assertEquals(1, first.chunkNo());
        assertEquals(line1 + "\n" + line2, first.text());
        assertEquals(Locator.TXT, first.locator().type());
        assertEquals(1, first.locator().lineStart());
        assertEquals(2, first.locator().lineEnd());
        assertEquals("第 1\u20132 行", first.locatorLabel());
        assertEquals(0, first.charStart());
        assertEquals(Text.cpLength(first.text()), first.charEnd());
        assertEquals(Json.sha256Hex(first.text()), first.contentHash());
        assertEquals(SearchText.normalize(first.text()), first.searchText());
        assertTrue(first.tokenCount() > 0);
        assertTrue(Ids.isUuid(first.id()));
        assertEquals("build-1", first.indexBuildId());
        assertEquals("local-hash-1024", first.embeddingSpaceId());
        assertTrue(Text.cpLength(first.text()) <= 60);
        assertFalse(first.locator().toMap().containsKey("headingPath"));

        ParsedChunk second = chunks.get(1);
        assertEquals(2, second.chunkNo());
        assertEquals(line3, second.text());
        assertEquals(4, second.locator().lineStart());
        assertEquals(4, second.locator().lineEnd());
        assertEquals("第 4 行", second.locatorLabel());
        assertTrue(second.charStart() > first.charEnd());
        assertEquals(Text.cpLength(second.text()), second.charEnd() - second.charStart());
    }

    @Test
    void oversizedParagraphIsSplitOnSentenceBoundariesWithoutLosingText() {
        String sentence = "这是一个用于验证超长段落拆分的句子。";
        String longLine = sentence.repeat(20);
        byte[] bytes = longLine.getBytes(StandardCharsets.UTF_8);
        ExtractedDocument doc = DocumentParser.parse(FileKind.TXT, bytes, MAX_CHARS, MAX_BYTES);
        List<ParsedChunk> chunks = TextChunker.chunk(doc, 80, 120, "b", "local-hash-1024");
        assertTrue(chunks.size() >= 3, "long paragraph must be split into several chunks");
        StringBuilder rebuilt = new StringBuilder();
        int expectedNo = 1;
        int lastEnd = -1;
        for (ParsedChunk chunk : chunks) {
            assertEquals(expectedNo++, chunk.chunkNo());
            assertTrue(Text.cpLength(chunk.text()) <= 120, "chunk must respect maxChunkChars");
            assertEquals(1, chunk.locator().lineStart());
            assertEquals(1, chunk.locator().lineEnd());
            assertEquals("第 1 行", chunk.locatorLabel());
            assertTrue(chunk.charStart() >= lastEnd, "chunks must not overlap");
            lastEnd = chunk.charEnd();
            rebuilt.append(chunk.text());
        }
        assertEquals(longLine, rebuilt.toString(), "splitting must not rewrite original text");
    }

    @Test
    void searchTextNormalizationAndTokenCount() {
        assertEquals("abc 课程 123", SearchText.normalize("ＡＢＣ，课程 123！"));
        assertEquals("课程总评成绩 过程考核 期末", SearchText.normalize("课程总评成绩 = 过程考核 × 期末"));
        assertTrue(SearchText.tokenCount("课程总评成绩 = 过程考核") >= 8);
        assertEquals(0, SearchText.tokenCount(""));
    }

    // ------------------------------------------------------------------ Markdown

    @Test
    void markdownBuildsHeadingPathsAndIgnoresHeadingsInsideFences() {
        String md = String.join("\n",
                "# 第一章 总评",
                "课程总评成绩 = 过程考核成绩 × 40% + 期末考试成绩 × 60%。",
                "## 1.1 过程考核",
                "过程考核成绩由实验成绩与作业成绩构成。",
                "```text",
                "# 这不是标题",
                "```",
                "# 第二章 考试",
                "期末考试采用闭卷形式。");
        ExtractedDocument doc = DocumentParser.parse(FileKind.MARKDOWN, md.getBytes(StandardCharsets.UTF_8),
                MAX_CHARS, MAX_BYTES);
        List<ParsedChunk> chunks = TextChunker.chunk(doc, 520, 800, "b", "local-hash-1024");
        assertEquals(3, chunks.size());

        ParsedChunk first = chunks.get(0);
        assertEquals(List.of("第一章 总评"), first.locator().headingPath());
        assertEquals("第一章 总评", first.locator().headingPath().get(0));
        assertEquals(1, first.locator().lineStart());
        assertEquals(2, first.locator().lineEnd());
        assertEquals("第 1\u20132 行", first.locatorLabel());
        assertTrue(first.text().startsWith("# 第一章 总评"));
        assertEquals(List.of("第一章 总评"), first.locator().toMap().get("headingPath"));

        ParsedChunk second = chunks.get(1);
        assertEquals(List.of("第一章 总评", "1.1 过程考核"), second.locator().headingPath());
        assertEquals(3, second.locator().lineStart());
        assertEquals(7, second.locator().lineEnd());
        assertTrue(second.text().contains("# 这不是标题"), "fenced code is content, not a heading");
        assertEquals(List.of("第一章 总评", "1.1 过程考核"), SearchTextTestHelper.list(second.locator().toMap().get("headingPath")));

        ParsedChunk third = chunks.get(2);
        assertEquals(List.of("第二章 考试"), third.locator().headingPath());
        assertEquals(8, third.locator().lineStart());
        assertEquals(9, third.locator().lineEnd());
    }

    private static final class SearchTextTestHelper {
        static List<String> list(Object value) {
            List<String> out = new ArrayList<>();
            if (value instanceof List<?> raw) for (Object x : raw) out.add(String.valueOf(x));
            return out;
        }
    }

    // ------------------------------------------------------------------ DOCX

    @Test
    void docxExtractsParagraphNumbersAndHeadingPaths() throws Exception {
        String paragraphs = ""
                + "<w:p><w:pPr><w:pStyle w:val=\"Heading1\"/></w:pPr><w:r><w:t>第一章 成绩评定</w:t></w:r></w:p>"
                + "<w:p><w:r><w:t>课程总评成绩 = 过程考核成绩 × 40% + 期末考试成绩 × 60%。</w:t></w:r></w:p>"
                + "<w:p><w:pPr><w:pStyle w:val=\"Heading2\"/></w:pPr><w:r><w:t>1.1 过程考核</w:t></w:r></w:p>"
                + "<w:p/>"
                + "<w:p><w:r><w:t>过程考核成绩由实验成绩与作业成绩构成。</w:t></w:r></w:p>";
        String document = "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>"
                + "<w:document xmlns:w=\"" + W_NS + "\"><w:body>" + paragraphs + "</w:body></w:document>";
        String styles = "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>"
                + "<w:styles xmlns:w=\"" + W_NS + "\">"
                + "<w:style w:type=\"paragraph\" w:styleId=\"Heading1\"><w:name w:val=\"heading 1\"/></w:style>"
                + "<w:style w:type=\"paragraph\" w:styleId=\"Heading2\"><w:name w:val=\"heading 2\"/></w:style>"
                + "</w:styles>";
        byte[] bytes = zip(Map.of(
                "[Content_Types].xml", contentTypes().getBytes(StandardCharsets.UTF_8),
                "word/document.xml", document.getBytes(StandardCharsets.UTF_8),
                "word/styles.xml", styles.getBytes(StandardCharsets.UTF_8)));

        UploadInspect inspect = DocumentInspector.inspect("成绩评定.docx", bytes, MAX_BYTES, MAX_PAGES, MAX_CHARS);
        assertEquals(FileKind.DOCX, inspect.kind());
        assertEquals(64, inspect.sha256().length());
        assertEquals("成绩评定.docx", inspect.originalFilename());
        assertEquals(null, inspect.pageCount());
        assertEquals(null, inspect.slideCount());

        ExtractedDocument doc = DocumentParser.parse(FileKind.DOCX, bytes, MAX_CHARS, MAX_BYTES);
        assertEquals(4, doc.blocks().size(), "empty paragraph 4 is skipped as text but still counted");
        assertEquals(5, doc.blocks().get(3).locator().paragraphStart());

        List<ParsedChunk> chunks = TextChunker.chunk(doc, 520, 800, "b", "local-hash-1024");
        assertEquals(2, chunks.size());
        ParsedChunk first = chunks.get(0);
        assertEquals(1, first.locator().paragraphStart());
        assertEquals(2, first.locator().paragraphEnd());
        assertEquals("段落 1\u20132", first.locatorLabel());
        assertEquals(List.of("第一章 成绩评定"), first.locator().headingPath());
        assertEquals("第一章 成绩评定\n课程总评成绩 = 过程考核成绩 × 40% + 期末考试成绩 × 60%。", first.text());

        ParsedChunk second = chunks.get(1);
        assertEquals(3, second.locator().paragraphStart());
        assertEquals(5, second.locator().paragraphEnd());
        assertEquals("段落 3\u20135", second.locatorLabel());
        assertEquals(List.of("第一章 成绩评定", "1.1 过程考核"), second.locator().headingPath());
        assertTrue(second.text().contains("过程考核成绩由实验成绩与作业成绩构成。"));
    }

    // ------------------------------------------------------------------ PPTX

    @Test
    void pptxUsesPresentationOrderAndWarnsOnHiddenOrEmptySlides() throws Exception {
        String presentation = "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>"
                + "<p:presentation xmlns:a=\"" + A_NS + "\" xmlns:r=\"" + R_NS + "\" xmlns:p=\"" + P_NS + "\">"
                + "<p:sldIdLst>"
                + "<p:sldId id=\"256\" r:id=\"rId2\"/>"
                + "<p:sldId id=\"257\" r:id=\"rId3\"/>"
                + "<p:sldId id=\"258\" r:id=\"rId4\"/>"
                + "<p:sldId id=\"259\" r:id=\"rId5\"/>"
                + "</p:sldIdLst></p:presentation>";
        String rels = "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>"
                + "<Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\">"
                + "<Relationship Id=\"rId2\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/slide\" Target=\"slides/slide2.xml\"/>"
                + "<Relationship Id=\"rId3\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/slide\" Target=\"slides/slide1.xml\"/>"
                + "<Relationship Id=\"rId4\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/slide\" Target=\"slides/slide3.xml\"/>"
                + "<Relationship Id=\"rId5\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/slide\" Target=\"slides/slide4.xml\"/>"
                + "</Relationships>";
        String slideXmlOpen = "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>"
                + "<p:sld xmlns:a=\"" + A_NS + "\" xmlns:r=\"" + R_NS + "\" xmlns:p=\"" + P_NS + "\"";
        String first = slideXmlOpen + "><p:cSld><p:spTree><p:sp><p:txBody><a:bodyPr/>"
                + "<a:p><a:r><a:t>第一页标题</a:t></a:r></a:p>"
                + "<a:p><a:r><a:t>第一页正文</a:t></a:r></a:p>"
                + "</p:txBody></p:sp></p:spTree></p:cSld></p:sld>";
        String hidden = slideXmlOpen + " show=\"0\"><p:cSld><p:spTree><p:sp><p:txBody><a:bodyPr/>"
                + "<a:p><a:r><a:t>隐藏页内容</a:t></a:r></a:p>"
                + "</p:txBody></p:sp></p:spTree></p:cSld></p:sld>";
        String third = slideXmlOpen + "><p:cSld><p:spTree><p:sp><p:txBody><a:bodyPr/>"
                + "<a:p><a:r><a:t>第三页内容</a:t></a:r></a:p>"
                + "</p:txBody></p:sp></p:spTree></p:cSld></p:sld>";
        String empty = slideXmlOpen + "><p:cSld><p:spTree/></p:cSld></p:sld>";

        Map<String, byte[]> parts = new LinkedHashMap<>();
        parts.put("[Content_Types].xml", contentTypes().getBytes(StandardCharsets.UTF_8));
        parts.put("ppt/presentation.xml", presentation.getBytes(StandardCharsets.UTF_8));
        parts.put("ppt/_rels/presentation.xml.rels", rels.getBytes(StandardCharsets.UTF_8));
        parts.put("ppt/slides/slide1.xml", hidden.getBytes(StandardCharsets.UTF_8));
        parts.put("ppt/slides/slide2.xml", first.getBytes(StandardCharsets.UTF_8));
        parts.put("ppt/slides/slide3.xml", third.getBytes(StandardCharsets.UTF_8));
        parts.put("ppt/slides/slide4.xml", empty.getBytes(StandardCharsets.UTF_8));
        parts.put("ppt/notesSlides/notesSlide1.xml", "<notes/>".getBytes(StandardCharsets.UTF_8));
        byte[] bytes = zip(parts);

        UploadInspect inspect = DocumentInspector.inspect("演示.pptx", bytes, MAX_BYTES, MAX_PAGES, MAX_CHARS);
        assertEquals(FileKind.PPTX, inspect.kind());
        assertEquals(4, inspect.slideCount());
        assertEquals(null, inspect.pageCount());

        ExtractedDocument doc = DocumentParser.parse(FileKind.PPTX, bytes, MAX_CHARS, MAX_BYTES);
        assertEquals(4, doc.slideCount());
        assertEquals(3, doc.blocks().size(), "two paragraphs on slide 1 and one on slide 3");
        assertEquals(1, doc.blocks().get(0).locator().slideStart());
        assertEquals(1, doc.blocks().get(1).locator().slideStart());
        assertEquals(3, doc.blocks().get(2).locator().slideStart());

        List<ParsedChunk> chunks = TextChunker.chunk(doc, 520, 800, "b", "local-hash-1024");
        assertEquals(2, chunks.size());
        assertEquals("第一页标题\n第一页正文", chunks.get(0).text());
        assertEquals(1, chunks.get(0).locator().slideStart());
        assertEquals(1, chunks.get(0).locator().slideEnd());
        assertEquals("幻灯片 1", chunks.get(0).locatorLabel());
        assertEquals("第三页内容", chunks.get(1).text());
        assertEquals(3, chunks.get(1).locator().slideStart());
        assertEquals("幻灯片 3", chunks.get(1).locatorLabel());

        List<String> codes = new ArrayList<>();
        for (ParseWarning w : doc.warnings()) codes.add(w.code());
        assertEquals(List.of("HIDDEN_SLIDE_SKIPPED", "EMPTY_PAGE_OR_SLIDE", "SPEAKER_NOTES_EXCLUDED"), codes);
        ParseWarning hiddenWarning = doc.warnings().get(0);
        assertEquals(2, hiddenWarning.locator().slideStart());
        assertEquals("幻灯片 2", hiddenWarning.locatorLabel());
        assertEquals(1, hiddenWarning.affectedCount());
        ParseWarning emptyWarning = doc.warnings().get(1);
        assertEquals(4, emptyWarning.locator().slideStart());
        assertEquals("幻灯片 4", emptyWarning.locatorLabel());
        assertEquals(1, doc.warnings().get(2).affectedCount());
        assertTrue(doc.warnings().get(2).toMap().containsKey("affectedCount"));
    }

    // ------------------------------------------------------------------ PDF

    @Test
    void pdfExtractsTextPagesAndWarnsOnEmptyPages() throws Exception {
        byte[] bytes = pdfPages("Course assessment overview.", null, "Final exam counts for 60 percent.");
        UploadInspect inspect = DocumentInspector.inspect("syllabus.pdf", bytes, MAX_BYTES, MAX_PAGES, MAX_CHARS);
        assertEquals(FileKind.PDF, inspect.kind());
        assertEquals(3, inspect.pageCount());
        assertEquals(null, inspect.slideCount());

        ExtractedDocument doc = DocumentParser.parse(FileKind.PDF, bytes, MAX_CHARS, MAX_BYTES);
        assertEquals(3, doc.pageCount());
        assertEquals(2, doc.blocks().size());
        assertEquals(1, doc.warnings().size());
        ParseWarning warning = doc.warnings().get(0);
        assertEquals("EMPTY_PAGE_OR_SLIDE", warning.code());
        assertEquals(2, warning.locator().pageStart());
        assertEquals("第 2 页", warning.locatorLabel());

        List<ParsedChunk> chunks = TextChunker.chunk(doc, 520, 800, "b", "local-hash-1024");
        assertEquals(2, chunks.size());
        assertEquals("PDF", chunks.get(0).locator().type());
        assertEquals(1, chunks.get(0).locator().pageStart());
        assertEquals(1, chunks.get(0).locator().pageEnd());
        assertEquals("第 1 页", chunks.get(0).locatorLabel());
        assertTrue(chunks.get(0).text().contains("Course assessment overview."));
        assertEquals(3, chunks.get(1).locator().pageStart());
        assertEquals("第 3 页", chunks.get(1).locatorLabel());
        assertTrue(chunks.get(1).text().contains("Final exam counts for 60 percent."));
    }

    @Test
    void scannedPdfWithoutTextFailsWithNoExtractableText() throws Exception {
        byte[] bytes = pdfPages((String) null);
        UploadInspect inspect = DocumentInspector.inspect("scan.pdf", bytes, MAX_BYTES, MAX_PAGES, MAX_CHARS);
        assertEquals(1, inspect.pageCount());
        ParserException ex = assertThrows(ParserException.class,
                () -> DocumentParser.parse(FileKind.PDF, bytes, MAX_CHARS, MAX_BYTES));
        assertEquals("NO_EXTRACTABLE_TEXT", ex.code());
        assertFalse(ex.retryable());
        assertTrue(ContentConstants.NON_RETRYABLE_FAILURES.contains(ex.code()));
    }

    // ------------------------------------------------------------------ synchronous inspection

    @Test
    void inspectRejectsUnsupportedEmptyCorruptAndMismatchedFiles() {
        ApiException unsupported = assertThrows(ApiException.class, () -> DocumentInspector.inspect(
                "payload.exe", new byte[]{1, 2, 3}, MAX_BYTES, MAX_PAGES, MAX_CHARS));
        assertEquals(415, unsupported.status().value());
        assertEquals("FILE_TYPE_UNSUPPORTED", unsupported.code());

        ApiException empty = assertThrows(ApiException.class, () -> DocumentInspector.inspect(
                "empty.txt", new byte[0], MAX_BYTES, MAX_PAGES, MAX_CHARS));
        assertEquals(422, empty.status().value());
        assertEquals("FILE_EMPTY", empty.code());

        ApiException tooLarge = assertThrows(ApiException.class, () -> DocumentInspector.inspect(
                "big.txt", "1234567890".getBytes(StandardCharsets.UTF_8), 5, MAX_PAGES, MAX_CHARS));
        assertEquals(413, tooLarge.status().value());
        assertEquals("FILE_TOO_LARGE", tooLarge.code());

        ApiException pdfMismatch = assertThrows(ApiException.class, () -> DocumentInspector.inspect(
                "fake.pdf", "hello world".getBytes(StandardCharsets.UTF_8), MAX_BYTES, MAX_PAGES, MAX_CHARS));
        assertEquals("FILE_FORMAT_MISMATCH", pdfMismatch.code());

        ApiException docxMismatch = assertThrows(ApiException.class, () -> DocumentInspector.inspect(
                "fake.docx", "hello world".getBytes(StandardCharsets.UTF_8), MAX_BYTES, MAX_PAGES, MAX_CHARS));
        assertEquals("FILE_FORMAT_MISMATCH", docxMismatch.code());

        ApiException decode = assertThrows(ApiException.class, () -> DocumentInspector.inspect(
                "bad.txt", new byte[]{(byte) 0xC3, 0x28, (byte) 0xFF}, MAX_BYTES, MAX_PAGES, MAX_CHARS));
        assertEquals("FILE_DECODE_FAILED", decode.code());

        ApiException binary = assertThrows(ApiException.class, () -> DocumentInspector.inspect(
                "hidden.txt", new byte[]{'a', 0, 'b', 0, 1, 2}, MAX_BYTES, MAX_PAGES, MAX_CHARS));
        assertEquals("FILE_FORMAT_MISMATCH", binary.code());

        ApiException blank = assertThrows(ApiException.class, () -> DocumentInspector.inspect(
                "blank.md", " \n\t \n".getBytes(StandardCharsets.UTF_8), MAX_BYTES, MAX_PAGES, MAX_CHARS));
        assertEquals("FILE_EMPTY", blank.code());

        ApiException tooManyChars = assertThrows(ApiException.class, () -> DocumentInspector.inspect(
                "long.txt", "a".repeat(50).getBytes(StandardCharsets.UTF_8), MAX_BYTES, MAX_PAGES, 20));
        assertEquals("FILE_CONTENT_TOO_LARGE", tooManyChars.code());

        ApiException ole = assertThrows(ApiException.class, () -> DocumentInspector.inspect(
                "locked.docx", new byte[]{(byte) 0xD0, (byte) 0xCF, 0x11, (byte) 0xE0, (byte) 0xA1, (byte) 0xB1, 0x1A, (byte) 0xE1},
                MAX_BYTES, MAX_PAGES, MAX_CHARS));
        assertEquals("FILE_ENCRYPTED", ole.code());
    }

    @Test
    void inspectRejectsWrongOoxmlTypeMacrosAndPageLimits() throws Exception {
        // A plain ZIP without OOXML main parts is not a DOCX.
        byte[] plainZip = zip(Map.of("[Content_Types].xml", contentTypes().getBytes(StandardCharsets.UTF_8),
                "hello.txt", "hi".getBytes(StandardCharsets.UTF_8)));
        ApiException notDocx = assertThrows(ApiException.class, () -> DocumentInspector.inspect(
                "fake.docx", plainZip, MAX_BYTES, MAX_PAGES, MAX_CHARS));
        assertEquals("FILE_FORMAT_MISMATCH", notDocx.code());

        // Macros are rejected as an unsafe/unsupported package.
        Map<String, byte[]> macro = new LinkedHashMap<>();
        macro.put("[Content_Types].xml", contentTypes().getBytes(StandardCharsets.UTF_8));
        macro.put("word/document.xml", ("<w:document xmlns:w=\"" + W_NS + "\"><w:body><w:p><w:r><w:t>text</w:t></w:r></w:p></w:body></w:document>").getBytes(StandardCharsets.UTF_8));
        macro.put("word/vbaProject.bin", new byte[]{1, 2, 3});
        ApiException macroEx = assertThrows(ApiException.class, () -> DocumentInspector.inspect(
                "macro.docx", zip(macro), MAX_BYTES, MAX_PAGES, MAX_CHARS));
        assertEquals("FILE_FORMAT_MISMATCH", macroEx.code());

        // 3 PDF pages against a 2-page limit.
        byte[] pdf = pdfPages("one", "two", "three");
        ApiException pagesEx = assertThrows(ApiException.class, () -> DocumentInspector.inspect(
                "long.pdf", pdf, MAX_BYTES, 2, MAX_CHARS));
        assertEquals("FILE_PAGE_LIMIT_EXCEEDED", pagesEx.code());
    }

    @Test
    void pdfTextExtractionFailureIsNonRetryableAndMappedToStableCode() {
        // A PDF with a valid header but unparseable body is caught as corrupted during inspection.
        byte[] broken = "%PDF-1.7\nthis is not a real pdf body".getBytes(StandardCharsets.UTF_8);
        ApiException ex = assertThrows(ApiException.class, () -> DocumentInspector.inspect(
                "broken.pdf", broken, MAX_BYTES, MAX_PAGES, MAX_CHARS));
        assertEquals("FILE_CORRUPTED", ex.code());
        assertEquals(422, ex.status().value());
        assertNotNull(ContentConstants.failureMessage("DOCUMENT_PARSE_FAILED"));
        assertFalse(ContentConstants.failureRetryable("DOCUMENT_PARSE_FAILED"));
        assertTrue(ContentConstants.failureRetryable("INTERNAL_ERROR"));
        assertTrue(ContentConstants.failureRetryable("STORAGE_FAILED"));
    }

    // ------------------------------------------------------------------ helpers

    private static String contentTypes() {
        return "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>"
                + "<Types xmlns=\"http://schemas.openxmlformats.org/package/2006/content-types\">"
                + "<Default Extension=\"xml\" ContentType=\"application/xml\"/></Types>";
    }

    private static byte[] zip(Map<String, byte[]> entries) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        try (ZipOutputStream zos = new ZipOutputStream(bos)) {
            for (Map.Entry<String, byte[]> e : entries.entrySet()) {
                zos.putNextEntry(new ZipEntry(e.getKey()));
                zos.write(e.getValue());
                zos.closeEntry();
            }
        }
        return bos.toByteArray();
    }

    private static byte[] pdfPages(String... pageTexts) throws IOException {
        try (PDDocument document = new PDDocument(); ByteArrayOutputStream bos = new ByteArrayOutputStream()) {
            for (String text : pageTexts) {
                PDPage page = new PDPage();
                document.addPage(page);
                if (text != null && !text.isBlank()) {
                    try (PDPageContentStream cs = new PDPageContentStream(document, page)) {
                        cs.beginText();
                        cs.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA), 12);
                        cs.newLineAtOffset(72, 700);
                        cs.showText(text);
                        cs.endText();
                    }
                }
            }
            document.save(bos);
            return bos.toByteArray();
        }
    }
}
