package cn.icla.search;

import java.util.List;
import java.util.Map;

/**
 * Frozen interface between the retrieval module (F) and the QA worker (G).
 * F implements it; G consumes it. Search keeps authorization and snapshot validation in
 * its caller, while this port only ranks chunks restricted to the supplied version ids.
 */
public interface RetrievalPort {
    /**
     * Hybrid retrieval limited to the allowed version ids, for one or more queries.
     * Evidence is deduplicated, capped at <=8 chunks / <=6000 code points, and ordered by
     * accumulated RRF score and chunk id. Never throws for an empty allowed set.
     */
    RetrievalOutcome retrieveForQa(List<String> allowedVersionIds, List<String> queries);

    record RetrievedChunk(
            String chunkId,
            String versionId,
            String materialId,
            String materialTitle,
            int versionNo,
            String fileType,
            String kbId,
            String kbName,
            int chunkNo,
            String text,
            Map<String, Object> locator,
            String locatorLabel,
            double score
    ) {}

    record RetrievalOutcome(
            List<RetrievedChunk> evidence,
            List<Map<String, Object>> candidates,
            boolean degraded,
            List<String> degradedModes
    ) {}
}
