package cn.icla.search;

import cn.icla.common.Db;

import java.util.Map;

/**
 * Immutable view of a retrievable chunk joined with its current version, material and knowledge
 * base metadata. Built only from rows that passed the SQL allow-list / re-verification joins.
 */
public record ChunkRecord(
        String chunkId,
        String versionId,
        int chunkNo,
        String text,
        String searchText,
        String locatorType,
        Integer pageStart,
        Integer pageEnd,
        Integer paragraphStart,
        Integer paragraphEnd,
        Integer slideStart,
        Integer slideEnd,
        Integer lineStart,
        Integer lineEnd,
        String headingPath,
        int charStart,
        int charEnd,
        String contentHash,
        String indexBuildId,
        String embeddingSpaceId,
        int tokenCount,
        String locatorLabel,
        String materialId,
        String materialTitle,
        int versionNo,
        String fileType,
        String kbId,
        String kbName,
        String publishedAt,
        String versionStatus,
        String materialStatus
) {
    /** Keyword text: E's normalised search_text when present, otherwise the original text. */
    public String effectiveSearchText() {
        return searchText != null && !searchText.isBlank() ? searchText : (text == null ? "" : text);
    }

    public static ChunkRecord fromRow(Map<String, Object> r) {
        return new ChunkRecord(
                Db.str(r, "chunk_id"),
                Db.str(r, "version_id"),
                Db.integer(r, "chunk_no", 0),
                value(r, "text", ""),
                value(r, "search_text", ""),
                Db.str(r, "locator_type"),
                intOrNull(r, "page_start"),
                intOrNull(r, "page_end"),
                intOrNull(r, "paragraph_start"),
                intOrNull(r, "paragraph_end"),
                intOrNull(r, "slide_start"),
                intOrNull(r, "slide_end"),
                intOrNull(r, "line_start"),
                intOrNull(r, "line_end"),
                Db.str(r, "heading_path"),
                Db.integer(r, "char_start", 0),
                Db.integer(r, "char_end", 0),
                Db.str(r, "content_hash"),
                Db.str(r, "index_build_id"),
                Db.str(r, "embedding_space_id"),
                Db.integer(r, "token_count", 0),
                Db.str(r, "locator_label"),
                Db.str(r, "material_id"),
                Db.str(r, "material_title"),
                Db.integer(r, "version_no", 0),
                Db.str(r, "file_type"),
                Db.str(r, "kb_id"),
                Db.str(r, "kb_name"),
                Db.str(r, "published_at"),
                Db.str(r, "version_status"),
                Db.str(r, "material_status")
        );
    }

    private static String value(Map<String, Object> r, String key, String fallback) {
        String v = Db.str(r, key);
        return v == null ? fallback : v;
    }

    private static Integer intOrNull(Map<String, Object> r, String key) {
        Object v = r == null ? null : r.get(key);
        if (v == null) return null;
        if (v instanceof Number n) return n.intValue();
        if (v instanceof Boolean b) return b ? 1 : 0;
        try {
            return Integer.valueOf(String.valueOf(v).trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
