package cn.icla.parser;

/** Final searchable chunk produced by the chunker; persisted as one version_chunk row. */
public record ParsedChunk(String id, int chunkNo, String text, String searchText, Locator locator, String locatorLabel,
                          int charStart, int charEnd, String contentHash, int tokenCount,
                          String indexBuildId, String embeddingSpaceId) {
}
