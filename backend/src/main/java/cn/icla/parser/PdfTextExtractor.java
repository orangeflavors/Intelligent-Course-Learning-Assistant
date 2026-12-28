package cn.icla.parser;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.encryption.InvalidPasswordException;
import org.apache.pdfbox.text.PDFTextStripper;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/** PDF text-layer extraction with PDFBox; one locator page per block and empty-page warnings. */
final class PdfTextExtractor {
    private PdfTextExtractor() {}

    static ExtractedDocument extract(byte[] bytes) {
        try (PDDocument doc = Loader.loadPDF(bytes)) {
            int pages = doc.getNumberOfPages();
            List<ParsedBlock> blocks = new ArrayList<>();
            List<ParseWarning> warnings = new ArrayList<>();
            for (int page = 1; page <= pages; page++) {
                String raw;
                try {
                    PDFTextStripper stripper = new PDFTextStripper();
                    stripper.setStartPage(page);
                    stripper.setEndPage(page);
                    stripper.setSortByPosition(false);
                    raw = stripper.getText(doc);
                } catch (IOException | RuntimeException e) {
                    throw ParserException.parseFailed("pdf page text extraction failed");
                }
                String text = TextSupport.normalize(raw);
                if (text.strip().isEmpty()) {
                    Locator loc = Locator.pdf(page);
                    warnings.add(new ParseWarning("EMPTY_PAGE_OR_SLIDE",
                            "第 " + page + " 页未提取到文本，可能为空白页或图片页，其内容未被入库。",
                            loc, loc.label(), 1));
                    continue;
                }
                for (String paragraph : TextSupport.paragraphs(text)) {
                    String block = paragraph.strip();
                    if (!block.isEmpty()) blocks.add(new ParsedBlock(block, Locator.pdf(page)));
                }
            }
            if (blocks.isEmpty()) throw ParserException.notExtractable();
            return ExtractedDocument.assemble(blocks, warnings, pages, null);
        } catch (ParserException e) {
            throw e;
        } catch (InvalidPasswordException e) {
            throw ParserException.decodeFailed("pdf is password protected");
        } catch (IOException | RuntimeException e) {
            throw ParserException.parseFailed("pdf parse failed");
        }
    }
}
