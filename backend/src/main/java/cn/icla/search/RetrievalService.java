package cn.icla.search;

import cn.icla.common.Text;
import cn.icla.config.IclaProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;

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
 * RetrievalPort implementation consumed by the QA worker (G group).
 *
 * <p>The caller owns snapshot validity and authorisation; this service only ranks chunks that
 * belong to the supplied snapshot version ids and are still safe to expose (material PUBLISHED and
 * not deleted, version PUBLISHED or SUPERSEDED and not deleted, chunk on the version's current
 * index build and embedding space). A present-day effective-version pointer is not required, so
 * snapshots that reference a superseded (question-time) version keep working.</p>
 *
 * <p>Evidence selection: lock each query's top-1 (in query order) if it survived the global content
 * dedupe and fits the budget, then fill by accumulated RRF score / chunkId; final evidence is sorted
 * by accumulated score and chunkId. Budgets: {@code maxEvidence} chunks and {@code maxEvidenceChars}
 * Unicode code points in total.</p>
 */
@Service
public class RetrievalService implements RetrievalPort {
    private static final Logger log = LoggerFactory.getLogger(RetrievalService.class);

    private final ChunkRepository repository;
    private final HybridRanker ranker;
    private final IclaProperties props;

    public RetrievalService(ChunkRepository repository, HybridRanker ranker, IclaProperties props) {
        this.repository = repository;
        this.ranker = ranker;
        this.props = props;
    }

    @Override
    public RetrievalOutcome retrieveForQa(List<String> allowedVersionIds, List<String> queries) {
        List<String> allowed = cleanIds(allowedVersionIds);
        List<String> qs = cleanQueries(queries);

        // Port contract: never throw for an empty allowed set.
        if (allowed.isEmpty()) {
            return new RetrievalOutcome(List.of(), List.of(), false, List.of());
        }

        boolean vector = props.retrieval.vectorEnabled;
        boolean keyword = props.retrieval.keywordEnabled;

        // QA policy (design 5.8.3): both routes required by default; keyword-only degradation is
        // allowed only when explicitly enabled, and the vector-only reverse is never allowed.
        if (!vector && !keyword) throw SearchUnavailableException.serviceUnavailable();
        if (!vector && keyword) {
            if (!props.retrieval.qaKeywordOnlyDegradationEnabled) {
                throw SearchUnavailableException.serviceUnavailable();
            }
        } else if (vector && !keyword) {
            throw SearchUnavailableException.serviceUnavailable();
        }
        List<String> degradedModes = vector ? List.of() : List.of("VECTOR_UNAVAILABLE");
        boolean degraded = !degradedModes.isEmpty();

        if (qs.isEmpty()) {
            return new RetrievalOutcome(List.of(), List.of(), degraded, degradedModes);
        }

        try {
            // Re-verify index consistency for eligible snapshot versions: chunk rows exist but
            // none matches the version's current build/space -> systematic inconsistency.
            for (ChunkRepository.VersionStats st : repository.versionStats(allowed)) {
                if (!st.qaEligible()) continue;
                if (st.total() > 0 && st.consistent() == 0) {
                    throw SearchUnavailableException.indexInconsistent();
                }
            }

            List<ChunkRecord> chunks = repository.loadQaChunks(allowed);
            HybridRanker.HybridResult result = ranker.rank(chunks, qs,
                    props.retrieval.denseTopK, props.retrieval.keywordTopK, vector, keyword);

            Selection selection = selectEvidence(result);
            List<RetrievedChunk> evidence = new ArrayList<>(selection.chosen.size());
            for (HybridRanker.Fused f : selection.chosen) {
                ChunkRecord c = f.chunk();
                evidence.add(new RetrievedChunk(
                        c.chunkId(), c.versionId(), c.materialId(), c.materialTitle(), c.versionNo(),
                        c.fileType(), c.kbId(), c.kbName(), c.chunkNo(),
                        c.text() == null ? "" : c.text(),
                        ChunkLocators.locator(c), ChunkLocators.label(c), f.score()
                ));
            }
            List<Map<String, Object>> candidates = buildCandidates(result, selection.selectedIds);
            log.debug("QA retrieval evidence={} candidates={} degradedModes={}",
                    evidence.size(), candidates.size(), degradedModes);
            return new RetrievalOutcome(List.copyOf(evidence), candidates, degraded, degradedModes);
        } catch (SearchUnavailableException e) {
            throw e;
        } catch (DataAccessException e) {
            log.error("QA retrieval dependency failure type={}", e.getClass().getSimpleName());
            throw new SearchUnavailableException(SearchUnavailableException.RETRIEVAL_SERVICE_UNAVAILABLE,
                    "检索服务暂时不可用，请稍后重试。", e);
        }
    }

    private record Selection(List<HybridRanker.Fused> chosen, Set<String> selectedIds) {}

    private Selection selectEvidence(HybridRanker.HybridResult result) {
        List<HybridRanker.Fused> pool = result.pool();
        Map<String, HybridRanker.Fused> poolById = new HashMap<>();
        for (HybridRanker.Fused f : pool) poolById.put(f.chunk().chunkId(), f);

        int maxEvidence = Math.max(0, props.retrieval.maxEvidence);
        int maxChars = Math.max(0, props.retrieval.maxEvidenceChars);

        LinkedHashMap<String, HybridRanker.Fused> selected = new LinkedHashMap<>();
        Set<String> selectedIds = new HashSet<>();
        int chars = 0;

        // 1) lock each query's top-1 in query order (only if it survived global content dedupe).
        for (HybridRanker.QueryResult qr : result.perQuery()) {
            if (qr.ranked().isEmpty()) continue;
            HybridRanker.Candidate top = qr.ranked().get(0);
            HybridRanker.Fused f = poolById.get(top.chunk().chunkId());
            if (f == null) continue;
            if (selectedIds.contains(f.chunk().chunkId())) continue;
            if (selected.size() >= maxEvidence) continue;
            int len = cpLen(f.chunk());
            if (chars + len > maxChars) continue;
            selected.put(f.chunk().chunkId(), f);
            selectedIds.add(f.chunk().chunkId());
            chars += len;
        }

        // 2) fill the remaining budget in global accumulated-score order (skip items that do not fit).
        for (HybridRanker.Fused f : pool) {
            if (selected.size() >= maxEvidence) break;
            if (selectedIds.contains(f.chunk().chunkId())) continue;
            int len = cpLen(f.chunk());
            if (chars + len > maxChars) continue;
            selected.put(f.chunk().chunkId(), f);
            selectedIds.add(f.chunk().chunkId());
            chars += len;
        }

        List<HybridRanker.Fused> chosen = new ArrayList<>(selected.values());
        chosen.sort(Comparator.comparingDouble(HybridRanker.Fused::score).reversed()
                .thenComparing(f -> f.chunk().chunkId()));
        return new Selection(List.copyOf(chosen), selectedIds);
    }

    private static int cpLen(ChunkRecord c) {
        return Text.cpLength(c.text() == null ? "" : c.text());
    }

    private static List<Map<String, Object>> buildCandidates(HybridRanker.HybridResult result, Set<String> selectedIds) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (HybridRanker.QueryResult qr : result.perQuery()) {
            for (HybridRanker.Candidate cand : qr.candidates()) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("chunkId", cand.chunk().chunkId());
                m.put("versionId", cand.chunk().versionId());
                m.put("materialId", cand.chunk().materialId());
                m.put("query", qr.query());
                m.put("rrf", cand.rrf());
                Map<String, Object> ranks = new LinkedHashMap<>();
                if (cand.denseRank() != null) ranks.put("dense", cand.denseRank());
                if (cand.keywordRank() != null) ranks.put("keyword", cand.keywordRank());
                m.put("ranks", ranks);
                m.put("selected", selectedIds.contains(cand.chunk().chunkId()));
                out.add(m);
            }
        }
        return out;
    }

    private static List<String> cleanIds(List<String> ids) {
        if (ids == null || ids.isEmpty()) return List.of();
        LinkedHashSet<String> out = new LinkedHashSet<>();
        for (String id : ids) {
            if (id == null) continue;
            String t = id.trim();
            if (!t.isEmpty()) out.add(t);
        }
        return new ArrayList<>(out);
    }

    private static List<String> cleanQueries(List<String> queries) {
        if (queries == null || queries.isEmpty()) return List.of();
        LinkedHashSet<String> out = new LinkedHashSet<>();
        for (String q : queries) {
            if (q == null) continue;
            String t = SearchRequestParser.stripWhitespace(q);
            if (!t.isEmpty()) out.add(t);
        }
        return new ArrayList<>(out);
    }
}
