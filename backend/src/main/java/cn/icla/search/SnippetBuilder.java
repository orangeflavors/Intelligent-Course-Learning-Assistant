package cn.icla.search;

import org.springframework.stereotype.Component;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.TreeSet;

/**
 * Code-point safe snippet extraction and query-term highlighting.
 *
 * <p>All positions are Unicode code-point indices. A snippet is at most 240 code points (the
 * configured limit is clamped to that contract bound); ellipses count toward the length and the
 * highlight offsets. Highlight intervals are sorted, non-overlapping and relative to the returned
 * snippet string. Matching is performed on a per-code-point NFKC + lower-case projection mapped
 * back to the original text, so full-width / case variants highlight the original characters.</p>
 */
@Component
public class SnippetBuilder {
    /** Half-open code-point interval [start, end) relative to the returned snippet. */
    public record Highlight(int start, int end) {}

    /** Result of snippet extraction. */
    public record Snippet(String text, List<Highlight> highlights, boolean truncated) {}

    public static final int MAX_SNIPPET_CODE_POINTS = 240;
    public static final int MAX_HIGHLIGHTS = 10;

    public Snippet build(String chunkText, List<String> highlightTerms, int maxCodePoints) {
        String text = chunkText == null ? "" : chunkText;
        int limit = maxCodePoints <= 0 ? MAX_SNIPPET_CODE_POINTS
                : Math.max(1, Math.min(MAX_SNIPPET_CODE_POINTS, maxCodePoints));
        int[] cps = text.codePoints().toArray();
        int n = cps.length;
        List<Highlight> merged = merge(matches(cps, highlightTerms));
        if (n <= limit) {
            return new Snippet(text, cap(merged, MAX_HIGHLIGHTS), false);
        }

        int content = Math.max(1, limit - 2);
        int a = merged.isEmpty() ? 0 : chooseWindowStart(cps, merged, content);
        int b = Math.min(n, a + content);
        int[] bounds = trim(cps, a, b);
        a = bounds[0];
        b = bounds[1];
        if (a >= b) {
            a = 0;
            b = Math.min(n, Math.max(1, content));
        }

        // Use the remaining budget for context while reservations for ellipses are honoured.
        while (true) {
            boolean lead = a > 0;
            boolean trail = b < n;
            int room = limit - (b - a) - (lead ? 1 : 0) - (trail ? 1 : 0);
            if (room <= 0) break;
            if (a > 0) {
                a--;
                continue;
            }
            if (b < n) {
                b++;
                continue;
            }
            break;
        }
        bounds = trim(cps, a, b);
        a = bounds[0];
        b = bounds[1];
        if (a >= b) {
            a = 0;
            b = Math.min(n, Math.max(1, limit - 1));
        }

        boolean lead = a > 0;
        boolean trail = b < n;
        StringBuilder sb = new StringBuilder();
        if (lead) sb.append('\u2026');
        sb.append(new String(cps, a, b - a));
        if (trail) sb.append('\u2026');

        int offset = lead ? 1 : 0;
        List<Highlight> highlights = new ArrayList<>();
        for (Highlight h : merged) {
            int lo = Math.max(h.start(), a);
            int hi = Math.min(h.end(), b);
            if (lo < hi) {
                highlights.add(new Highlight(offset + lo - a, offset + hi - a));
                if (highlights.size() >= MAX_HIGHLIGHTS) break;
            }
        }
        return new Snippet(sb.toString(), List.copyOf(highlights), lead || trail);
    }

    /** Finds case/full-width-insensitive occurrences of the query terms and maps them to original cps. */
    private static List<Highlight> matches(int[] original, List<String> terms) {
        if (terms == null || terms.isEmpty() || original.length == 0) return List.of();
        List<Integer> normList = new ArrayList<>(original.length + 8);
        List<Integer> mapList = new ArrayList<>(original.length + 8);
        for (int i = 0; i < original.length; i++) {
            String s = new String(Character.toChars(original[i]));
            String norm = Normalizer.normalize(s, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT);
            int j = 0;
            while (j < norm.length()) {
                int cp = norm.codePointAt(j);
                j += Character.charCount(cp);
                normList.add(cp);
                mapList.add(i);
            }
        }
        int[] norm = normList.stream().mapToInt(Integer::intValue).toArray();
        int[] map = mapList.stream().mapToInt(Integer::intValue).toArray();

        TreeSet<Long> spans = new TreeSet<>();
        for (String term : terms) {
            if (term == null || term.isEmpty()) continue;
            int[] tc = term.codePoints().toArray();
            if (tc.length == 0 || tc.length > norm.length) continue;
            boolean allHan = true;
            for (int c : tc) {
                if (!TextAnalyzer.isHan(c)) {
                    allHan = false;
                    break;
                }
            }
            for (int p = 0; p + tc.length <= norm.length; p++) {
                if (!regionEquals(norm, p, tc)) continue;
                if (!allHan && !wordBoundary(norm, p, tc.length)) continue;
                int os = map[p];
                int oe = map[p + tc.length - 1] + 1;
                spans.add(((long) os << 32) | (oe & 0xffffffffL));
            }
        }
        if (spans.isEmpty()) return List.of();
        List<Highlight> out = new ArrayList<>(spans.size());
        for (long key : spans) {
            out.add(new Highlight((int) (key >>> 32), (int) key));
        }
        return out;
    }

    private static boolean regionEquals(int[] text, int pos, int[] term) {
        for (int k = 0; k < term.length; k++) {
            if (text[pos + k] != term[k]) return false;
        }
        return true;
    }

    private static boolean wordBoundary(int[] norm, int pos, int len) {
        if (pos > 0 && Character.isLetterOrDigit(norm[pos - 1])) return false;
        int after = pos + len;
        return after >= norm.length || !Character.isLetterOrDigit(norm[after]);
    }

    /** Merge overlapping or adjacent intervals; result is sorted and non-overlapping. */
    private static List<Highlight> merge(List<Highlight> sorted) {
        List<Highlight> out = new ArrayList<>();
        for (Highlight h : sorted) {
            if (h.start() >= h.end()) continue;
            if (!out.isEmpty()) {
                Highlight last = out.get(out.size() - 1);
                if (h.start() <= last.end()) {
                    if (h.end() > last.end()) out.set(out.size() - 1, new Highlight(last.start(), h.end()));
                    continue;
                }
            }
            out.add(h);
        }
        return out;
    }

    /**
     * Picks the window of {@code content} code points covering the largest number of matched
     * characters; ties keep the earliest start. Only candidate starts around matches and both
     * document edges are evaluated, so cost stays linear in the number of matches.
     */
    private static int chooseWindowStart(int[] cps, List<Highlight> merged, int content) {
        int maxStart = cps.length - content;
        if (maxStart <= 0) return 0;
        TreeSet<Integer> candidates = new TreeSet<>();
        candidates.add(0);
        candidates.add(maxStart);
        for (Highlight h : merged) {
            int len = h.end() - h.start();
            candidates.add(clamp(h.start() - content / 4, 0, maxStart));
            candidates.add(clamp(h.end() - content + content / 4, 0, maxStart));
            candidates.add(clamp(h.start(), 0, maxStart));
            candidates.add(clamp(h.start() - (content - len) / 2, 0, maxStart));
            candidates.add(clamp(h.end() - content, 0, maxStart));
        }
        int bestStart = 0;
        int bestOverlap = -1;
        for (int s : candidates) {
            int e = s + content;
            int overlap = 0;
            for (Highlight h : merged) {
                int lo = Math.max(h.start(), s);
                int hi = Math.min(h.end(), e);
                if (lo < hi) overlap += hi - lo;
            }
            if (overlap > bestOverlap) {
                bestOverlap = overlap;
                bestStart = s;
            }
        }
        return bestStart;
    }

    private static int clamp(int v, int min, int max) {
        return Math.max(min, Math.min(max, v));
    }

    private static int[] trim(int[] cps, int a, int b) {
        while (a < b && isSpace(cps[a])) a++;
        while (b > a && isSpace(cps[b - 1])) b--;
        return new int[]{a, b};
    }

    private static boolean isSpace(int cp) {
        return Character.isWhitespace(cp) || Character.isSpaceChar(cp);
    }

    private static List<Highlight> cap(List<Highlight> merged, int max) {
        if (merged.size() <= max) return List.copyOf(merged);
        return List.copyOf(merged.subList(0, max));
    }
}
