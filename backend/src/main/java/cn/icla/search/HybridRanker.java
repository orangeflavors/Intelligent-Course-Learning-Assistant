package cn.icla.search;

import cn.icla.config.IclaProperties;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Pure in-memory hybrid ranking over an already-authorised, already-re-verified chunk set.
 *
 * <ul>
 *   <li>Keyword route: Okapi BM25 (k1=1.2, b=0.75), positive scores only, topK then relative
 *       floor against the route's highest score.</li>
 *   <li>Dense route: 1024-dim deterministic hashing embedding, window-max cosine, threshold
 *       {@code denseMinSimilarity}, topK.</li>
 *   <li>Fusion: RRF {@code sum(1/(rrfK + rank))} over both routes, equal weights; rank starts at
 *       1 in each route after threshold/topK.</li>
 *   <li>Dedupe: normalised content fingerprint, keeping the highest RRF (ties: smaller chunkId).
 *       Per query first, then globally after accumulating per-query RRF across queries.</li>
 *   <li>Ordering: RRF/accumulated score descending, chunkId ascending.</li>
 * </ul>
 *
 * <p>No database access and no logging of text; the caller owns availability/degradation flags
 * and page-level truncation.</p>
 */
@Component
public class HybridRanker {
    public static final double BM25_K1 = 1.2;
    public static final double BM25_B = 0.75;

    /** A route-union candidate for one query (before content dedupe). Ranks are 1-based. */
    public record Candidate(ChunkRecord chunk, double rrf, Integer denseRank, Integer keywordRank) {}

    /** Per-query result: {@code candidates} (route union, before dedupe) and {@code ranked} (after). */
    public record QueryResult(String query, List<Candidate> candidates, List<Candidate> ranked) {}

    /** A globally fused, content-deduplicated candidate with its accumulated RRF score. */
    public record Fused(ChunkRecord chunk, double score) {}

    public record HybridResult(List<QueryResult> perQuery, List<Fused> pool) {}

    private static final Comparator<Scored> SCORED_ORDER = Comparator
            .comparingDouble(Scored::score).reversed()
            .thenComparing(s -> s.doc.chunk.chunkId(), Comparator.nullsLast(Comparator.naturalOrder()));

    private static final Comparator<Candidate> CANDIDATE_ORDER = Comparator
            .comparingDouble(Candidate::rrf).reversed()
            .thenComparing(c -> c.chunk().chunkId(), Comparator.nullsLast(Comparator.naturalOrder()));

    private static final Comparator<Fused> FUSED_ORDER = Comparator
            .comparingDouble(Fused::score).reversed()
            .thenComparing(f -> f.chunk().chunkId(), Comparator.nullsLast(Comparator.naturalOrder()));

    private final TextAnalyzer analyzer;
    private final EmbeddingService embeddings;
    private final IclaProperties props;

    public HybridRanker(TextAnalyzer analyzer, EmbeddingService embeddings, IclaProperties props) {
        this.analyzer = analyzer;
        this.embeddings = embeddings;
        this.props = props;
    }

    public HybridResult rank(List<ChunkRecord> chunks, List<String> queries, int denseTopK, int keywordTopK,
                             boolean vectorAvailable, boolean keywordAvailable) {
        List<String> qs = queries == null ? List.of() : queries;
        if (qs.isEmpty() || chunks == null || chunks.isEmpty()) return new HybridResult(List.of(), List.of());

        List<Doc> docs = new ArrayList<>();
        Map<String, Doc> docById = new HashMap<>();
        for (ChunkRecord c : chunks) {
            if (c == null || c.chunkId() == null) continue;
            String text = c.text() == null ? "" : c.text();
            if (text.isEmpty()) continue;
            List<String> tokens = analyzer.indexTerms(c.effectiveSearchText());
            Map<String, Integer> tf = new LinkedHashMap<>();
            for (String t : tokens) tf.merge(t, 1, Integer::sum);
            List<float[]> windows = vectorAvailable ? embeddings.windowVectors(text) : List.of();
            if (tf.isEmpty() && windows.isEmpty()) continue;
            Doc d = new Doc(c, analyzer.contentFingerprint(text), tf, tokens.size(), windows);
            docs.add(d);
            docById.put(c.chunkId(), d);
        }
        int n = docs.size();
        if (n == 0) return new HybridResult(emptyPerQuery(qs), List.of());

        Map<String, Integer> df = new HashMap<>();
        long totalLength = 0;
        for (Doc d : docs) {
            totalLength += d.length;
            for (String t : d.tf.keySet()) df.merge(t, 1, Integer::sum);
        }
        double avgdl = (double) totalLength / n;

        double rrfK = Math.max(0.0, props.retrieval.rrfK);
        double denseMin = props.retrieval.denseMinSimilarity;
        double keywordFloor = props.retrieval.keywordRelativeFloor;

        List<QueryResult> perQuery = new ArrayList<>(qs.size());
        Map<String, Accumulator> accumulated = new LinkedHashMap<>();

        for (String query : qs) {
            List<String> terms = analyzer.queryTerms(query);

            List<Scored> keywordScored = keywordScores(docs, n, df, avgdl, terms, keywordAvailable, keywordTopK, keywordFloor);
            List<Scored> denseScored = denseScores(docs, query, vectorAvailable, denseTopK, denseMin);

            Map<String, CandidateBuilder> union = new LinkedHashMap<>();
            for (int i = 0; i < keywordScored.size(); i++) {
                Scored s = keywordScored.get(i);
                union.computeIfAbsent(s.doc.chunk.chunkId(), k -> new CandidateBuilder(s.doc)).keywordRank = i + 1;
            }
            for (int i = 0; i < denseScored.size(); i++) {
                Scored s = denseScored.get(i);
                union.computeIfAbsent(s.doc.chunk.chunkId(), k -> new CandidateBuilder(s.doc)).denseRank = i + 1;
            }

            List<Candidate> candidates = new ArrayList<>(union.size());
            for (CandidateBuilder b : union.values()) {
                double rrf = 0.0;
                if (b.denseRank != null) rrf += 1.0 / (rrfK + b.denseRank);
                if (b.keywordRank != null) rrf += 1.0 / (rrfK + b.keywordRank);
                candidates.add(new Candidate(b.doc.chunk, rrf, b.denseRank, b.keywordRank));
            }
            candidates.sort(CANDIDATE_ORDER);

            Set<String> seenFingerprints = new HashSet<>();
            List<Candidate> ranked = new ArrayList<>(candidates.size());
            for (Candidate c : candidates) {
                Doc d = docById.get(c.chunk().chunkId());
                String fp = d == null ? c.chunk().chunkId() : d.fingerprint;
                if (seenFingerprints.add(fp)) ranked.add(c);
            }

            for (Candidate c : ranked) {
                Doc d = docById.get(c.chunk().chunkId());
                String fp = d == null ? c.chunk().chunkId() : d.fingerprint;
                Accumulator acc = accumulated.computeIfAbsent(c.chunk().chunkId(),
                        k -> new Accumulator(c.chunk(), fp));
                acc.score += c.rrf();
            }
            perQuery.add(new QueryResult(query, List.copyOf(candidates), List.copyOf(ranked)));
        }

        List<Fused> sorted = new ArrayList<>(accumulated.size());
        for (Accumulator a : accumulated.values()) sorted.add(new Fused(a.chunk, a.score));
        sorted.sort(FUSED_ORDER);

        LinkedHashMap<String, Fused> deduped = new LinkedHashMap<>();
        for (Fused f : sorted) {
            Accumulator a = accumulated.get(f.chunk().chunkId());
            String fp = a == null ? f.chunk().chunkId() : a.fingerprint;
            deduped.putIfAbsent(fp, f);
        }
        return new HybridResult(List.copyOf(perQuery), List.copyOf(deduped.values()));
    }

    private List<Scored> keywordScores(List<Doc> docs, int n, Map<String, Integer> df, double avgdl,
                                       List<String> terms, boolean keywordAvailable, int keywordTopK,
                                       double keywordFloor) {
        if (!keywordAvailable || keywordTopK <= 0 || terms.isEmpty() || avgdl <= 0.0) return List.of();
        Set<String> uniqueTerms = new LinkedHashSet<>(terms);
        List<Scored> scored = new ArrayList<>();
        for (Doc d : docs) {
            double score = 0.0;
            for (String term : uniqueTerms) {
                Integer tf = d.tf.get(term);
                if (tf == null || tf <= 0) continue;
                int termDf = df.getOrDefault(term, 0);
                if (termDf <= 0) continue;
                double idf = Math.log(1.0 + (n - termDf + 0.5) / (termDf + 0.5));
                double denom = tf + BM25_K1 * (1.0 - BM25_B + BM25_B * d.length / avgdl);
                score += idf * (tf * (BM25_K1 + 1.0)) / denom;
            }
            if (score > 0.0 && Double.isFinite(score)) scored.add(new Scored(d, score));
        }
        scored.sort(SCORED_ORDER);
        if (scored.size() > keywordTopK) scored = new ArrayList<>(scored.subList(0, keywordTopK));
        if (scored.isEmpty()) return scored;
        double max = scored.get(0).score;
        double floor = max * keywordFloor;
        List<Scored> kept = new ArrayList<>(scored.size());
        for (Scored s : scored) {
            if (s.score > 0.0 && s.score >= floor) kept.add(s);
        }
        return kept;
    }

    private List<Scored> denseScores(List<Doc> docs, String query, boolean vectorAvailable, int denseTopK,
                                     double denseMin) {
        if (!vectorAvailable || denseTopK <= 0) return List.of();
        float[] queryVector = embeddings.embedQuery(query);
        List<Scored> scored = new ArrayList<>();
        for (Doc d : docs) {
            if (d.windows.isEmpty()) continue;
            double best = -1.0;
            for (float[] w : d.windows) {
                double c = embeddings.cosine(queryVector, w);
                if (c > best) best = c;
            }
            if (best >= denseMin && Double.isFinite(best)) scored.add(new Scored(d, best));
        }
        scored.sort(SCORED_ORDER);
        if (scored.size() > denseTopK) scored = new ArrayList<>(scored.subList(0, denseTopK));
        return scored;
    }

    private static List<QueryResult> emptyPerQuery(List<String> queries) {
        List<QueryResult> out = new ArrayList<>(queries.size());
        for (String q : queries) out.add(new QueryResult(q, List.of(), List.of()));
        return out;
    }

    private static final class Doc {
        final ChunkRecord chunk;
        final String fingerprint;
        final Map<String, Integer> tf;
        final int length;
        final List<float[]> windows;

        Doc(ChunkRecord chunk, String fingerprint, Map<String, Integer> tf, int length, List<float[]> windows) {
            this.chunk = chunk;
            this.fingerprint = fingerprint;
            this.tf = tf;
            this.length = length;
            this.windows = windows;
        }
    }

    private static final class Scored {
        final Doc doc;
        final double score;

        Scored(Doc doc, double score) {
            this.doc = doc;
            this.score = score;
        }

        double score() {
            return score;
        }
    }

    private static final class CandidateBuilder {
        final Doc doc;
        Integer denseRank;
        Integer keywordRank;

        CandidateBuilder(Doc doc) {
            this.doc = doc;
        }
    }

    private static final class Accumulator {
        final ChunkRecord chunk;
        final String fingerprint;
        double score;

        Accumulator(ChunkRecord chunk, String fingerprint) {
            this.chunk = chunk;
            this.fingerprint = fingerprint;
        }
    }
}
