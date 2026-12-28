package cn.icla.parser;

import cn.icla.common.Text;

import java.util.ArrayList;
import java.util.List;

/**
 * Normalized extracted document: ordered blocks with character ranges in a virtual
 * extracted-text buffer (blocks joined by a single newline), plus parser warnings.
 */
public final class ExtractedDocument {
    private final List<ParsedBlock> blocks;
    private final List<ParseWarning> warnings;
    private final Integer pageCount;
    private final Integer slideCount;
    private final int extractedCharCount;

    private ExtractedDocument(List<ParsedBlock> blocks, List<ParseWarning> warnings,
                              Integer pageCount, Integer slideCount, int extractedCharCount) {
        this.blocks = blocks;
        this.warnings = warnings;
        this.pageCount = pageCount;
        this.slideCount = slideCount;
        this.extractedCharCount = extractedCharCount;
    }

    public static ExtractedDocument assemble(List<ParsedBlock> rawBlocks, List<ParseWarning> warnings,
                                             Integer pageCount, Integer slideCount) {
        List<ParsedBlock> blocks = new ArrayList<>();
        if (rawBlocks != null) {
            for (ParsedBlock b : rawBlocks) {
                if (b != null && b.text() != null && !b.text().isEmpty()) blocks.add(b);
            }
        }
        int offset = 0;
        for (ParsedBlock b : blocks) {
            int len = Text.cpLength(b.text());
            b.setCharRange(offset, offset + len);
            offset += len + 1;
        }
        int total = blocks.isEmpty() ? 0 : offset - 1;
        List<ParseWarning> ws = warnings == null ? List.of() : List.copyOf(warnings);
        return new ExtractedDocument(List.copyOf(blocks), ws, pageCount, slideCount, total);
    }

    public List<ParsedBlock> blocks() {
        return blocks;
    }

    public List<ParseWarning> warnings() {
        return warnings;
    }

    public Integer pageCount() {
        return pageCount;
    }

    public Integer slideCount() {
        return slideCount;
    }

    /** Total code points of the normalized extracted text (blocks joined by a newline). */
    public int extractedCharCount() {
        return extractedCharCount;
    }
}
