package cn.icla.parser;

import cn.icla.common.Ids;
import cn.icla.common.Json;
import cn.icla.common.Text;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Deterministic, non-overlapping chunker.
 * <p>Structural boundaries (PDF page, PPTX slide, DOCX/Markdown heading path) always start a new
 * chunk. Within a section, blocks are greedily merged up to the target size but never above the
 * hard maximum. Oversized blocks are split at sentence boundaries (hard split as a last resort).
 * The original text is never rewritten; blocks are only trimmed and joined with newlines.</p>
 */
public final class TextChunker {
    private TextChunker() {}

    private record Piece(ParsedBlock block, String text, int charStart, int charEnd, int cpLen) {}

    public static List<ParsedChunk> chunk(ExtractedDocument doc, int targetChars, int maxChars,
                                          String buildId, String embeddingSpaceId) {
        int max = Math.max(80, maxChars);
        int target = Math.max(40, Math.min(targetChars, max));
        List<Piece> pieces = new ArrayList<>();
        for (ParsedBlock block : doc.blocks()) {
            pieces.addAll(splitBlock(block, max));
        }
        List<ParsedChunk> out = new ArrayList<>();
        List<Piece> current = new ArrayList<>();
        int curLen = 0;
        for (Piece p : pieces) {
            if (!current.isEmpty()) {
                boolean boundary = sectionChanged(current.get(current.size() - 1), p);
                int addLen = p.cpLen() + 1;
                if (boundary || curLen + addLen > target) {
                    out.add(toChunk(out.size() + 1, current, buildId, embeddingSpaceId));
                    current = new ArrayList<>();
                    curLen = 0;
                }
            }
            current.add(p);
            curLen += p.cpLen() + (current.size() > 1 ? 1 : 0);
        }
        if (!current.isEmpty()) out.add(toChunk(out.size() + 1, current, buildId, embeddingSpaceId));
        return out;
    }

    private static boolean sectionChanged(Piece previous, Piece next) {
        Locator a = previous.block().locator();
        Locator b = next.block().locator();
        if (!Objects.equals(a.type(), b.type())) return true;
        return switch (a.type() == null ? "" : a.type()) {
            case Locator.PDF -> !Objects.equals(a.pageStart(), b.pageStart());
            case Locator.PPTX -> !Objects.equals(a.slideStart(), b.slideStart());
            case Locator.DOCX, Locator.MARKDOWN -> !a.headingPath().equals(b.headingPath());
            default -> false;
        };
    }

    private static List<Piece> splitBlock(ParsedBlock block, int max) {
        List<Piece> out = new ArrayList<>();
        String text = block.text();
        int len = Text.cpLength(text);
        if (len <= max) {
            out.add(new Piece(block, text, block.charStart(), block.charEnd(), len));
            return out;
        }
        int start = 0;
        while (start < len) {
            int remaining = len - start;
            int take;
            if (remaining <= max) {
                take = remaining;
            } else {
                int minTake = Math.max(1, (max * 2) / 5);
                int cut = -1;
                for (int k = max; k >= minTake; k--) {
                    int cp = text.codePointAt(text.offsetByCodePoints(start, k - 1));
                    if (isBoundary(cp)) {
                        cut = k;
                        break;
                    }
                }
                take = cut > 0 ? cut : max;
            }
            String raw = Text.cpSubstring(text, start, start + take);
            int lead = 0;
            while (lead < raw.length()) {
                int cp = raw.codePointAt(lead);
                if (Character.isWhitespace(cp)) lead += Character.charCount(cp);
                else break;
            }
            int trail = raw.length();
            while (trail > lead) {
                int cp = raw.codePointBefore(trail);
                if (Character.isWhitespace(cp)) trail -= Character.charCount(cp);
                else break;
            }
            String cleaned = raw.substring(lead, trail);
            if (!cleaned.isEmpty()) {
                int cStart = block.charStart() + start + Text.cpLength(raw.substring(0, lead));
                int cEnd = cStart + Text.cpLength(cleaned);
                out.add(new Piece(block, cleaned, cStart, cEnd, Text.cpLength(cleaned)));
            }
            start += take;
        }
        return out;
    }

    private static boolean isBoundary(int cp) {
        return cp == '\n' || cp == '\u3002' || cp == '\uFF01' || cp == '\uFF1F' || cp == '\uFF1B'
                || cp == '\uFF0E' || cp == '!' || cp == '?' || cp == ';' || cp == '.';
    }

    private static ParsedChunk toChunk(int chunkNo, List<Piece> pieces, String buildId, String embeddingSpaceId) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < pieces.size(); i++) {
            if (i > 0) sb.append('\n');
            sb.append(pieces.get(i).text());
        }
        String text = sb.toString();
        Piece first = pieces.get(0);
        Piece last = pieces.get(pieces.size() - 1);
        Locator locator = Locator.merge(first.block().locator(), last.block().locator());
        return new ParsedChunk(Ids.newId(), chunkNo, text, SearchText.normalize(text), locator, locator.label(),
                first.charStart(), last.charEnd(), Json.sha256Hex(text), SearchText.tokenCount(text),
                buildId, embeddingSpaceId);
    }
}
