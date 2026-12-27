package cn.icla.search;

import java.util.List;
import java.util.Map;

/**
 * F2 source view contract (text-location view; no original file / download URL). The nested
 * {@code version} object intentionally exposes only the current effective version.
 */
public record SourceView(
        String chunkId,
        String materialId,
        String materialTitle,
        String fileType,
        String kbId,
        String kbName,
        Version version,
        Map<String, Object> locator,
        String locatorLabel,
        String content,
        int contentLength,
        Context context,
        String notice
) {
    public record Version(String id, int versionNo, String publishedAt) {}

    public record Context(List<ContextBlock> before, List<ContextBlock> after) {}

    public record ContextBlock(String text, Map<String, Object> locator, String locatorLabel) {}
}
