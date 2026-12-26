package cn.icla.search;

import cn.icla.common.Json;
import org.springframework.stereotype.Component;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Deterministic, local, explainable Chinese/English tokenizer used by both retrieval routes.
 *
 * <p>Pipeline: Unicode NFKC + lower-case; Han runs are split at stop words (longest match first)
 * and encoded as adjacent character bigrams (a one-character segment falls back to the single
 * character); Latin/digit runs are treated as words. English words and Han tokens shorter than
 * two code points are handled as specified by the API contract (English words need at least two
 * characters). A deliberately small alias table adds query-side synonyms for recall; the original
 * query is never rewritten for the response echo or logging.</p>
 */
@Component
public class TextAnalyzer {
    /** One embedding feature: a token plus its deterministic weight (bigram 1.0, trigram 0.5, unigram 0.25). */
    public record Feature(String token, double weight) {}

    private static final List<String> HAN_STOPWORDS;

    /** Multi-character stop words first (longest-match); then single-character function words. */
    private static final String[] HAN_STOPWORD_SOURCE = {
            "为什么", "是什么", "有什么", "有哪些", "怎么样", "什么是", "什么叫",
            "怎么", "如何", "怎样", "为何", "何为", "多少", "哪些", "哪个", "哪里", "哪种", "区别", "以及",
            "一个", "一种", "一些", "一下", "可以", "需要", "请问", "应该", "能够", "进行",
            "关于", "对于", "由于", "因为", "所以", "如果", "那么", "虽然", "但是",
            "并且", "而且", "或者", "还是", "就是", "没有", "不是", "是否", "能否",
            "我们", "你们", "他们", "它们", "咱们", "自己", "这个", "那个", "这些", "那些",
            "这里", "那里", "这样", "那样", "告诉",
            "的", "了", "是", "在", "和", "与", "及", "请", "吗", "呢", "吧", "啊", "呀", "么",
            "这", "那", "个", "我", "你", "他", "她", "它", "们", "啥", "哪", "咋", "嘛", "哦", "嗯", "啦"
    };

    /** Stop-word code points grouped by their first code point (longest first within a group). */
    private static final Map<Integer, List<int[]>> HAN_STOPWORD_CPS_BY_FIRST;

    private static final Set<String> EN_STOPWORDS = Set.of(
            "a", "an", "the", "and", "or", "but", "if", "then", "else", "of", "to", "in", "on", "at",
            "by", "for", "from", "with", "as", "is", "are", "was", "were", "be", "been", "being",
            "am", "do", "does", "did", "done", "have", "has", "had", "will", "would", "shall",
            "should", "can", "could", "may", "might", "must", "not", "no", "nor", "so", "than",
            "too", "very", "this", "that", "these", "those", "it", "its", "he", "she", "they",
            "them", "we", "you", "i", "me", "my", "your", "our", "their", "his", "her", "what",
            "which", "who", "whom", "whose", "when", "where", "why", "how", "about", "into",
            "over", "under", "between", "among", "through", "during", "before", "after", "above",
            "below", "up", "down", "out", "off", "again", "further", "once", "here", "there",
            "all", "any", "both", "each", "few", "more", "most", "other", "some", "such", "only",
            "own", "same", "just", "also", "please", "explain", "describe", "define", "definition",
            "difference", "differences", "mean", "meaning", "tell", "show", "give", "list",
            "compare", "comparison"
    );

    /**
     * Small, curated alias table. Every alias group is symmetric and only used to expand the query
     * side; indexed chunks are never rewritten. Keys are matched as substrings of the NFKC+lower
     * case query.
     */
    private static final Map<String, List<String>> ALIASES;

    static {
        List<String> sorted = new ArrayList<>(List.of(HAN_STOPWORD_SOURCE));
        sorted.sort((a, b) -> {
            int c = Integer.compare(b.codePointCount(0, b.length()), a.codePointCount(0, a.length()));
            return c != 0 ? c : a.compareTo(b);
        });
        HAN_STOPWORDS = List.copyOf(sorted);
        Map<Integer, List<int[]>> byFirst = new LinkedHashMap<>();
        for (String s : sorted) {
            int[] cps = s.codePoints().toArray();
            byFirst.computeIfAbsent(cps[0], k -> new ArrayList<>()).add(cps);
        }
        Map<Integer, List<int[]>> frozen = new LinkedHashMap<>();
        for (Map.Entry<Integer, List<int[]>> e : byFirst.entrySet()) {
            frozen.put(e.getKey(), List.copyOf(e.getValue()));
        }
        HAN_STOPWORD_CPS_BY_FIRST = Collections.unmodifiableMap(frozen);

        Map<String, List<String>> a = new LinkedHashMap<>();
        a.put("快速排序", List.of("快排", "quicksort"));
        a.put("快排", List.of("快速排序", "quicksort"));
        a.put("quicksort", List.of("快速排序", "快排"));
        a.put("三次握手", List.of("三路握手"));
        a.put("三路握手", List.of("三次握手"));
        a.put("哈希表", List.of("散列表", "hash table", "hashtable"));
        a.put("散列表", List.of("哈希表", "hash table", "hashtable"));
        a.put("hash table", List.of("哈希表", "散列表"));
        a.put("hashtable", List.of("哈希表", "散列表"));
        a.put("过程考核", List.of("平时成绩"));
        a.put("平时成绩", List.of("过程考核"));
        a.put("死锁", List.of("deadlock"));
        a.put("deadlock", List.of("死锁"));
        ALIASES = Collections.unmodifiableMap(a);
    }

    /** NFKC + lower-case. Null is treated as an empty string. */
    public String normalize(String s) {
        if (s == null || s.isEmpty()) return "";
        return Normalizer.normalize(s, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT);
    }

    /**
     * Base tokens for keyword indexing / BM25: Han bigrams after stop-word removal (single Han
     * character fallback), Latin/digit words of at least two characters, English stop words removed.
     * Occurrences are preserved so the caller can build term frequencies.
     */
    public List<String> indexTerms(String text) {
        String norm = normalize(text);
        if (norm.isEmpty()) return List.of();
        List<String> out = new ArrayList<>();
        int n = norm.length();
        int i = 0;
        while (i < n) {
            int cp = norm.codePointAt(i);
            if (isHan(cp)) {
                int j = i;
                while (j < n) {
                    int c = norm.codePointAt(j);
                    if (!isHan(c)) break;
                    j += Character.charCount(c);
                }
                addHanIndexTerms(norm.substring(i, j), out);
                i = j;
            } else if (isWordChar(cp)) {
                int j = i;
                while (j < n) {
                    int c = norm.codePointAt(j);
                    if (!isWordChar(c)) break;
                    j += Character.charCount(c);
                }
                String word = norm.substring(i, j);
                if (keepWord(word)) out.add(word);
                i = j;
            } else {
                i += Character.charCount(cp);
            }
        }
        return out;
    }

    /**
     * Query terms = base terms + alias expansions, de-duplicated while preserving order.
     * Used by BM25, dense query features and snippet highlighting. The response echoes the
     * caller's trimmed query unchanged; this expansion never leaks into the response.
     */
    public List<String> queryTerms(String query) {
        LinkedHashSet<String> out = new LinkedHashSet<>(indexTerms(query));
        String norm = normalize(query);
        if (!norm.isEmpty()) {
            for (Map.Entry<String, List<String>> e : ALIASES.entrySet()) {
                if (norm.contains(e.getKey())) {
                    for (String target : e.getValue()) out.addAll(indexTerms(target));
                }
            }
        }
        return List.copyOf(out);
    }

    /** Weighted features for embedding a chunk/window (NFKC + lower-case, stop words removed). */
    public List<Feature> documentEmbeddingFeatures(String text) {
        return embeddingFeatures(text);
    }

    /** Query-side weighted features including alias expansions. */
    public List<Feature> queryEmbeddingFeatures(String query) {
        List<Feature> out = new ArrayList<>(embeddingFeatures(query));
        String norm = normalize(query);
        if (!norm.isEmpty()) {
            for (Map.Entry<String, List<String>> e : ALIASES.entrySet()) {
                if (norm.contains(e.getKey())) {
                    for (String target : e.getValue()) out.addAll(embeddingFeatures(target));
                }
            }
        }
        return out;
    }

    /**
     * Normalised content fingerprint: NFKC, zero-width characters removed, whitespace collapsed and
     * trimmed, then SHA-256 over UTF-8. Used only for dedupe, never exposed or stored.
     */
    public String contentFingerprint(String text) {
        String norm = text == null ? "" : Normalizer.normalize(text, Normalizer.Form.NFKC);
        StringBuilder sb = new StringBuilder(norm.length());
        boolean started = false;
        boolean pendingSpace = false;
        int i = 0;
        while (i < norm.length()) {
            int cp = norm.codePointAt(i);
            i += Character.charCount(cp);
            if (cp == 0x200B || cp == 0x200C || cp == 0x200D || cp == 0x200E || cp == 0x200F
                    || cp == 0x2060 || cp == 0xFEFF) {
                continue;
            }
            if (Character.isWhitespace(cp) || Character.isSpaceChar(cp)) {
                if (started) pendingSpace = true;
                continue;
            }
            if (pendingSpace) {
                sb.append(' ');
                pendingSpace = false;
            }
            sb.appendCodePoint(cp);
            started = true;
        }
        return Json.sha256Hex(sb.toString());
    }

    static boolean isHan(int cp) {
        return Character.UnicodeScript.of(cp) == Character.UnicodeScript.HAN;
    }

    private static boolean isWordChar(int cp) {
        return !isHan(cp) && Character.isLetterOrDigit(cp);
    }

    private static boolean keepWord(String word) {
        return word.codePointCount(0, word.length()) >= 2 && !EN_STOPWORDS.contains(word);
    }

    private static void addHanIndexTerms(String run, List<String> out) {
        int[] cps = run.codePoints().toArray();
        for (int[] seg : hanSegments(cps)) {
            int from = seg[0];
            int to = seg[1];
            int len = to - from;
            if (len <= 0) continue;
            if (len == 1) {
                out.add(new String(cps, from, 1));
            } else {
                for (int k = from; k + 1 < to; k++) out.add(new String(cps, k, 2));
            }
        }
    }

    private List<Feature> embeddingFeatures(String text) {
        String norm = normalize(text);
        if (norm.isEmpty()) return List.of();
        List<Feature> out = new ArrayList<>();
        int n = norm.length();
        int i = 0;
        while (i < n) {
            int cp = norm.codePointAt(i);
            if (isHan(cp)) {
                int j = i;
                while (j < n) {
                    int c = norm.codePointAt(j);
                    if (!isHan(c)) break;
                    j += Character.charCount(c);
                }
                int[] cps = norm.substring(i, j).codePoints().toArray();
                for (int[] seg : hanSegments(cps)) {
                    int from = seg[0];
                    int to = seg[1];
                    int len = to - from;
                    if (len <= 0) continue;
                    if (len == 1) {
                        out.add(new Feature(new String(cps, from, 1), 1.0));
                        continue;
                    }
                    for (int k = from; k + 1 < to; k++) out.add(new Feature(new String(cps, k, 2), 1.0));
                    for (int k = from; k + 2 < to; k++) out.add(new Feature(new String(cps, k, 3), 0.5));
                    for (int k = from; k < to; k++) out.add(new Feature(new String(cps, k, 1), 0.25));
                }
                i = j;
            } else if (isWordChar(cp)) {
                int j = i;
                while (j < n) {
                    int c = norm.codePointAt(j);
                    if (!isWordChar(c)) break;
                    j += Character.charCount(c);
                }
                String word = norm.substring(i, j);
                if (keepWord(word)) out.add(new Feature(word, 1.0));
                i = j;
            } else {
                i += Character.charCount(cp);
            }
        }
        return out;
    }

    /**
     * Splits a Han run into segments after removing stop words (longest match first). Each segment
     * is returned as a {@code [from, to)} code-point range into {@code cps}.
     */
    private static List<int[]> hanSegments(int[] cps) {
        List<int[]> out = new ArrayList<>();
        int segStart = 0;
        int i = 0;
        while (i < cps.length) {
            int matched = 0;
            List<int[]> candidates = HAN_STOPWORD_CPS_BY_FIRST.get(cps[i]);
            if (candidates != null) {
                for (int[] word : candidates) {
                    if (i + word.length <= cps.length && matchesAt(cps, i, word)) {
                        matched = word.length;
                        break;
                    }
                }
            }
            if (matched > 0) {
                if (i > segStart) out.add(new int[]{segStart, i});
                i += matched;
                segStart = i;
            } else {
                i++;
            }
        }
        if (cps.length > segStart) out.add(new int[]{segStart, cps.length});
        return out;
    }

    private static boolean matchesAt(int[] cps, int pos, int[] word) {
        for (int k = 0; k < word.length; k++) {
            if (cps[pos + k] != word[k]) return false;
        }
        return true;
    }
}
