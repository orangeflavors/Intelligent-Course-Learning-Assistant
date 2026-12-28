package cn.icla.parser;

import java.util.ArrayList;
import java.util.List;

/** Small shared text helpers for the extractors. */
final class TextSupport {
    private TextSupport() {}

    /** Normalize line endings and harmless unicode whitespace; does not alter wording. */
    static String normalize(String s) {
        if (s == null) return "";
        String t = s.replace("\r\n", "\n").replace('\r', '\n');
        t = t.replace('\u00A0', ' ').replace("\uFEFF", "");
        return t;
    }

    /** Split page text into paragraphs on blank lines. */
    static List<String> paragraphs(String normalized) {
        List<String> out = new ArrayList<>();
        if (normalized == null) return out;
        for (String part : normalized.split("\\n[\\t ]*\\n")) {
            String p = part.strip();
            if (!p.isEmpty()) out.add(p);
        }
        return out;
    }
}
