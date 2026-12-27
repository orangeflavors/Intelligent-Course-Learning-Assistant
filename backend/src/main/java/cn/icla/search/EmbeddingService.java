package cn.icla.search;

import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Deterministic 1024-dimensional signed feature-hashing embedding. No network, model files or
 * randomness: the same text always maps to the same unit vector (or the zero vector when it has
 * no features). Token weights are bigram/word 1.0, trigram 0.5 and unigram 0.25 so that the
 * representation stays interpretable.
 *
 * <p>Long chunks are represented by a small set of overlapping sentence/window vectors (at most
 * 80 code points each) and scored by the maximum cosine against the query vector. A single whole
 * chunk vector would dilute a short query across several hundred unrelated n-grams; the window
 * max is still deterministic, 1024-dimensional and cosine-based, and keeps the local dense route
 * useful at the configured {@code denseMinSimilarity}.</p>
 */
@Component
public class EmbeddingService {
    public static final int DIMENSIONS = 1024;

    static final int WINDOW_CODE_POINTS = 80;
    static final int WINDOW_OVERLAP_CODE_POINTS = 20;

    private static final int MASK = DIMENSIONS - 1;
    private static final int HASH_CACHE_LIMIT = 65536;

    private final TextAnalyzer analyzer;

    /**
     * Bounded token -> 64-bit hash cache. Chunk features are recomputed on every request, and the
     * same Chinese n-grams recur heavily across windows/chunks; caching the FNV hash avoids most
     * of the String -> UTF-8 -> hash work while staying deterministic (the hash is a pure function
     * of the token, so a miss and a hit always yield the same value).
     */
    private final Map<String, Long> tokenHashes = Collections.synchronizedMap(
            new LinkedHashMap<>(1024, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, Long> eldest) {
                    return size() > HASH_CACHE_LIMIT;
                }
            });

    public EmbeddingService(TextAnalyzer analyzer) {
        this.analyzer = analyzer;
    }

    /** Embedding of a chunk/text (no alias expansion). */
    public float[] embedText(String text) {
        return embedFeatures(analyzer.documentEmbeddingFeatures(text));
    }

    /** Embedding of a query (includes the small alias expansion table). */
    public float[] embedQuery(String query) {
        return embedFeatures(analyzer.queryEmbeddingFeatures(query));
    }

    /** Signed feature hashing + L2 normalisation. Returns a zero vector for an empty feature list. */
    public float[] embedFeatures(List<TextAnalyzer.Feature> features) {
        double[] acc = new double[DIMENSIONS];
        if (features != null) {
            for (TextAnalyzer.Feature f : features) {
                if (f == null || f.token() == null || f.token().isEmpty()) continue;
                Long cached = tokenHashes.get(f.token());
                long h;
                if (cached != null) {
                    h = cached;
                } else {
                    h = hashToken(f.token());
                    tokenHashes.put(f.token(), h);
                }
                int idx = (int) (h & MASK);
                double sign = ((h >>> 63) & 1L) == 0L ? 1.0 : -1.0;
                acc[idx] += sign * f.weight();
            }
        }
        double normSq = 0.0;
        for (double v : acc) normSq += v * v;
        float[] out = new float[DIMENSIONS];
        if (normSq == 0.0) return out;
        double inv = 1.0 / Math.sqrt(normSq);
        for (int i = 0; i < DIMENSIONS; i++) out[i] = (float) (acc[i] * inv);
        return out;
    }

    /** Cosine similarity in [-1, 1]; zero vectors yield 0. */
    public double cosine(float[] a, float[] b) {
        if (a == null || b == null || a.length != DIMENSIONS || b.length != DIMENSIONS) return 0.0;
        double dot = 0.0;
        double na = 0.0;
        double nb = 0.0;
        for (int i = 0; i < DIMENSIONS; i++) {
            dot += (double) a[i] * b[i];
            na += (double) a[i] * a[i];
            nb += (double) b[i] * b[i];
        }
        if (na == 0.0 || nb == 0.0) return 0.0;
        double v = dot / (Math.sqrt(na) * Math.sqrt(nb));
        if (v > 1.0) return 1.0;
        if (v < -1.0) return -1.0;
        return v;
    }

    /** Window vectors of a chunk, computed once and reused across all sub-queries of a request. */
    public List<float[]> windowVectors(String chunkText) {
        List<String> windows = windows(chunkText);
        if (windows.isEmpty()) return List.of();
        List<float[]> out = new ArrayList<>(windows.size());
        for (String w : windows) out.add(embedText(w));
        return out;
    }

    /** Maximum cosine between the query vector and any window vector of the chunk; -1 for no windows. */
    public double maxWindowCosine(float[] queryVector, String chunkText) {
        if (queryVector == null || chunkText == null || chunkText.isEmpty()) return 0.0;
        List<float[]> vectors = windowVectors(chunkText);
        if (vectors.isEmpty()) return 0.0;
        double best = -1.0;
        for (float[] v : vectors) {
            double c = cosine(queryVector, v);
            if (c > best) best = c;
        }
        return best;
    }

    /**
     * Deterministic sentence/window split: cut after Chinese/ASCII sentence punctuation and line
     * breaks, group short sentences up to 80 code points, and slide an 80/20 overlapping window
     * over any single sentence longer than that.
     */
    public static List<String> windows(String text) {
        if (text == null || text.isBlank()) return List.of();
        int[] cps = text.codePoints().toArray();
        List<int[]> sentences = new ArrayList<>();
        int start = 0;
        for (int i = 0; i < cps.length; i++) {
            int cp = cps[i];
            if (cp == '。' || cp == '！' || cp == '？' || cp == '；' || cp == '!' || cp == '?' || cp == ';'
                    || cp == '\n' || cp == '\r') {
                addTrimmed(sentences, cps, start, i + 1);
                start = i + 1;
            }
        }
        addTrimmed(sentences, cps, start, cps.length);

        List<int[]> windows = new ArrayList<>();
        int curStart = -1;
        int curEnd = -1;
        for (int[] s : sentences) {
            int len = s[1] - s[0];
            if (len > WINDOW_CODE_POINTS) {
                if (curStart >= 0) {
                    windows.add(new int[]{curStart, curEnd});
                    curStart = -1;
                    curEnd = -1;
                }
                int step = WINDOW_CODE_POINTS - WINDOW_OVERLAP_CODE_POINTS;
                for (int p = s[0]; p < s[1]; p += step) {
                    int e = Math.min(s[1], p + WINDOW_CODE_POINTS);
                    windows.add(new int[]{p, e});
                    if (e >= s[1]) break;
                }
            } else if (curStart < 0) {
                curStart = s[0];
                curEnd = s[1];
            } else if (curEnd - curStart + len <= WINDOW_CODE_POINTS) {
                curEnd = s[1];
            } else {
                windows.add(new int[]{curStart, curEnd});
                curStart = s[0];
                curEnd = s[1];
            }
        }
        if (curStart >= 0) windows.add(new int[]{curStart, curEnd});
        if (windows.isEmpty()) addTrimmed(windows, cps, 0, cps.length);

        List<String> out = new ArrayList<>(windows.size());
        for (int[] w : windows) {
            if (w[1] > w[0]) out.add(new String(cps, w[0], w[1] - w[0]));
        }
        return out;
    }

    private static void addTrimmed(List<int[]> out, int[] cps, int from, int to) {
        int a = from;
        int b = to;
        while (a < b && isSpace(cps[a])) a++;
        while (b > a && isSpace(cps[b - 1])) b--;
        if (b > a) out.add(new int[]{a, b});
    }

    private static boolean isSpace(int cp) {
        return Character.isWhitespace(cp) || Character.isSpaceChar(cp);
    }

    /** Deterministic 64-bit FNV-1a + splitmix64 finaliser. */
    static long hashToken(String token) {
        byte[] bytes = token.getBytes(StandardCharsets.UTF_8);
        long h = 0xcbf29ce484222325L;
        for (byte b : bytes) {
            h ^= (b & 0xffL);
            h *= 0x100000001b3L;
        }
        h ^= (h >>> 33);
        h *= 0xff51afd7ed558ccdL;
        h ^= (h >>> 33);
        h *= 0xc4ceb9fe1a85ec53L;
        h ^= (h >>> 33);
        return h;
    }
}
