package cn.icla.search;

import java.util.List;
import java.util.Map;

/** F1 response contract (no total, no scores). */
public record SearchResponse(
        String query,
        int page,
        int pageSize,
        boolean hasMore,
        boolean degraded,
        List<String> degradedModes,
        String notice,
        List<Item> items
) {
    public record Item(
            String chunkId,
            String materialId,
            String materialTitle,
            String versionId,
            int versionNo,
            String fileType,
            String kbId,
            String kbName,
            Map<String, Object> locator,
            String locatorLabel,
            String snippet,
            List<SnippetBuilder.Highlight> highlights,
            boolean truncated
    ) {}
}
