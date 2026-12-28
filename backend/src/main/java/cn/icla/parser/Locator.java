package cn.icla.parser;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Text locator for one block/chunk. All positions are 1-based and start <= end.
 * Type is one of PDF / DOCX / PPTX / TXT / MARKDOWN.
 */
public record Locator(String type, Integer pageStart, Integer pageEnd,
                      Integer paragraphStart, Integer paragraphEnd,
                      Integer slideStart, Integer slideEnd,
                      Integer lineStart, Integer lineEnd,
                      List<String> headingPath) {

    public static final String PDF = "PDF";
    public static final String DOCX = "DOCX";
    public static final String PPTX = "PPTX";
    public static final String TXT = "TXT";
    public static final String MARKDOWN = "MARKDOWN";

    public Locator {
        headingPath = headingPath == null ? List.of() : List.copyOf(headingPath);
    }

    public static Locator pdf(int page) {
        return new Locator(PDF, page, page, null, null, null, null, null, null, List.of());
    }

    public static Locator docx(int paragraph, List<String> headingPath) {
        return new Locator(DOCX, null, null, paragraph, paragraph, null, null, null, null, headingPath);
    }

    public static Locator pptx(int slide) {
        return new Locator(PPTX, null, null, null, null, slide, slide, null, null, List.of());
    }

    public static Locator lines(String type, int line, List<String> headingPath) {
        return new Locator(type, null, null, null, null, null, null, line, line, headingPath);
    }

    /** Merge the start of the first block with the end of the last block of a chunk. */
    public static Locator merge(Locator first, Locator last) {
        if (first == null) return last;
        if (last == null) return first;
        String type = first.type;
        Integer ps = first.pageStart != null ? first.pageStart : last.pageStart;
        Integer pe = last.pageEnd != null ? last.pageEnd : first.pageEnd;
        Integer pas = first.paragraphStart != null ? first.paragraphStart : last.paragraphStart;
        Integer pae = last.paragraphEnd != null ? last.paragraphEnd : first.paragraphEnd;
        Integer ss = first.slideStart != null ? first.slideStart : last.slideStart;
        Integer se = last.slideEnd != null ? last.slideEnd : first.slideEnd;
        Integer ls = first.lineStart != null ? first.lineStart : last.lineStart;
        Integer le = last.lineEnd != null ? last.lineEnd : first.lineEnd;
        return new Locator(type, ps, pe, pas, pae, ss, se, ls, le, first.headingPath);
    }

    /** JSON-friendly view matching interface appendix 13.3. */
    public Map<String, Object> toMap() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("type", type);
        switch (type == null ? "" : type) {
            case PDF -> {
                m.put("pageStart", pageStart);
                m.put("pageEnd", pageEnd);
            }
            case DOCX -> {
                m.put("paragraphStart", paragraphStart);
                m.put("paragraphEnd", paragraphEnd);
            }
            case PPTX -> {
                m.put("slideStart", slideStart);
                m.put("slideEnd", slideEnd);
            }
            case TXT, MARKDOWN -> {
                m.put("lineStart", lineStart);
                m.put("lineEnd", lineEnd);
            }
            default -> {
                // Unknown locator type: only the type marker is exposed.
            }
        }
        if (!headingPath.isEmpty()) m.put("headingPath", new ArrayList<>(headingPath));
        return m;
    }

    /** Chinese display label, e.g. 第 3 页 / 段落 12–14 / 幻灯片 4 / 第 10–18 行. */
    public String label() {
        return switch (type == null ? "" : type) {
            case PDF -> pageStart == null ? "PDF 文本定位"
                    : (pageStart.equals(pageEnd) ? "第 " + pageStart + " 页" : "第 " + pageStart + "\u2013" + pageEnd + " 页");
            case DOCX -> paragraphStart == null ? "DOCX 文本定位"
                    : (paragraphStart.equals(paragraphEnd) ? "段落 " + paragraphStart : "段落 " + paragraphStart + "\u2013" + paragraphEnd);
            case PPTX -> slideStart == null ? "PPTX 文本定位"
                    : (slideStart.equals(slideEnd) ? "幻灯片 " + slideStart : "幻灯片 " + slideStart + "\u2013" + slideEnd);
            case TXT, MARKDOWN -> lineStart == null ? "文本定位"
                    : (lineStart.equals(lineEnd) ? "第 " + lineStart + " 行" : "第 " + lineStart + "\u2013" + lineEnd + " 行");
            default -> "文本定位";
        };
    }
}
