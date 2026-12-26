package cn.icla.common;

import java.util.ArrayList;
import java.util.List;

/** Unicode code-point aware helpers. */
public final class Text {
    private Text() {}

    public static int cpLength(String s) {
        return s == null ? 0 : s.codePointCount(0, s.length());
    }

    public static String cpSubstring(String s, int startCp, int endCp) {
        if (s == null) return null;
        int len = cpLength(s);
        int a = Math.max(0, Math.min(startCp, len));
        int b = Math.max(a, Math.min(endCp, len));
        int sIdx = s.offsetByCodePoints(0, a);
        int eIdx = s.offsetByCodePoints(0, b);
        return s.substring(sIdx, eIdx);
    }

    public static List<String> cpChars(String s) {
        List<String> out = new ArrayList<>();
        if (s == null) return out;
        s.codePoints().forEach(cp -> out.add(new String(Character.toChars(cp))));
        return out;
    }

    public static String truncateCp(String s, int maxCp) {
        if (s == null || cpLength(s) <= maxCp) return s;
        return cpSubstring(s, 0, maxCp);
    }

    /** Control characters other than allowed line breaks/tabs. */
    public static boolean hasForbiddenControl(String s, boolean allowLineBreaks) {
        if (s == null) return false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\n' || c == '\r') {
                if (!allowLineBreaks) return true;
                continue;
            }
            if (c == '\t') continue;
            if (Character.isISOControl(c)) return true;
            if (c == '\uFEFF' || c == '\u200B') return true;
        }
        return false;
    }

    public static String collapseWhitespace(String s) {
        return s == null ? null : s.trim().replaceAll("\\s+", " ");
    }

    public static String stripPathAndControl(String filename) {
        if (filename == null) return "未命名文件";
        String base = filename.replace('\\', '/');
        int slash = base.lastIndexOf('/');
        if (slash >= 0) base = base.substring(slash + 1);
        base = base.replace('\u0000', ' ').replaceAll("[\\p{Cntrl}]", " ").trim();
        if (base.isEmpty()) base = "未命名文件";
        return truncateCp(base, 255);
    }
}
