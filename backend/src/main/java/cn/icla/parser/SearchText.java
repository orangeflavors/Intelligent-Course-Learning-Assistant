package cn.icla.parser;

import java.text.Normalizer;
import java.util.Locale;

/** Deterministic search-text normalization and a small language-agnostic token estimate. */
public final class SearchText {
    private SearchText() {}

    /** NFKC, lower-case, keep letters/digits (incl. CJK), collapse everything else to single spaces. */
    public static String normalize(String text) {
        if (text == null || text.isEmpty()) return "";
        String s = Normalizer.normalize(text, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT);
        StringBuilder sb = new StringBuilder(s.length());
        boolean pendingSpace = false;
        for (int i = 0; i < s.length(); ) {
            int cp = s.codePointAt(i);
            i += Character.charCount(cp);
            if (Character.isLetterOrDigit(cp)) {
                if (pendingSpace && sb.length() > 0) sb.append(' ');
                pendingSpace = false;
                sb.appendCodePoint(cp);
            } else {
                pendingSpace = true;
            }
        }
        return sb.toString();
    }

    /** CJK code points count as one token each; runs of Latin letters/digits count as one token. */
    public static int tokenCount(String text) {
        if (text == null || text.isEmpty()) return 0;
        int count = 0;
        boolean inWord = false;
        for (int i = 0; i < text.length(); ) {
            int cp = text.codePointAt(i);
            i += Character.charCount(cp);
            if (isCjk(cp)) {
                count++;
                inWord = false;
            } else if (Character.isLetterOrDigit(cp)) {
                if (!inWord) {
                    count++;
                    inWord = true;
                }
            } else {
                inWord = false;
            }
        }
        return count;
    }

    public static boolean isCjk(int cp) {
        return (cp >= 0x3040 && cp <= 0x30FF)      // kana
                || (cp >= 0x3400 && cp <= 0x4DBF)   // CJK ext A
                || (cp >= 0x4E00 && cp <= 0x9FFF)   // CJK unified
                || (cp >= 0xAC00 && cp <= 0xD7AF)   // Hangul
                || (cp >= 0xF900 && cp <= 0xFAFF)   // compatibility ideographs
                || (cp >= 0x20000 && cp <= 0x2FA1F); // CJK ext B+
    }
}
