package cn.icla.search;

import cn.icla.common.Db;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Read-only SQL access for the retrieval module. Every chunk read re-joins its version, material
 * and knowledge base and enforces the current-build / current-effective rules in SQL, so the
 * allow-list is always re-verified against the MySQL (H2 in local mode) source of truth.
 */
@Component
public class ChunkRepository {
    private static final String CHUNK_SELECT = """
            SELECT vc.id AS chunk_id, vc.version_id, vc.chunk_no, vc.text, vc.search_text,
                   vc.locator_type, vc.page_start, vc.page_end, vc.paragraph_start, vc.paragraph_end,
                   vc.slide_start, vc.slide_end, vc.line_start, vc.line_end, vc.heading_path,
                   vc.char_start, vc.char_end, vc.content_hash, vc.index_build_id, vc.embedding_space_id,
                   vc.token_count, vc.locator_label,
                   m.id AS material_id, m.title AS material_title, v.version_no, v.file_type,
                   m.kb_id, kb.name AS kb_name, v.published_at,
                   v.status AS version_status, m.status AS material_status
            """;

    private static final String CHUNK_FROM = """
            FROM version_chunk vc
            JOIN material_version v ON v.id = vc.version_id
            JOIN material m ON m.id = v.material_id
            JOIN knowledge_base kb ON kb.id = m.kb_id AND kb.course_id = m.course_id AND kb.deleted_at IS NULL
            """;

    private final Db db;

    public ChunkRepository(Db db) {
        this.db = db;
    }

    /** Current effective material + version candidates of a course (before chunk consistency is checked). */
    public record PublishedMaterial(
            String materialId,
            String kbId,
            String materialTitle,
            String fileType,
            int versionNo,
            String versionId,
            String indexBuildId,
            String embeddingSpaceId,
            int chunkCount,
            String publishedAt
    ) {}

    /** Chunk counts and lifecycle flags for a set of versions, used for consistency checks. */
    public record VersionStats(
            String versionId,
            String versionStatus,
            String versionDeletedAt,
            String materialStatus,
            String materialDeletedAt,
            int total,
            int consistent
    ) {
        /** Material still PUBLISHED and not deleted, version still PUBLISHED or SUPERSEDED. */
        public boolean qaEligible() {
            return materialDeletedAt == null && "PUBLISHED".equals(materialStatus)
                    && versionDeletedAt == null
                    && ("PUBLISHED".equals(versionStatus) || "SUPERSEDED".equals(versionStatus));
        }
    }

    /** id -> name of non-deleted knowledge bases of a course, in a stable order. */
    public Map<String, String> nonDeletedKnowledgeBases(String courseId) {
        List<Map<String, Object>> rows = db.list(
                "SELECT id, name FROM knowledge_base WHERE course_id = ? AND deleted_at IS NULL ORDER BY created_at, id",
                courseId);
        Map<String, String> out = new LinkedHashMap<>();
        for (Map<String, Object> row : rows) out.put(Db.str(row, "id"), Db.str(row, "name"));
        return out;
    }

    /** Materials whose current effective version is PUBLISHED and not deleted. */
    public List<PublishedMaterial> publishedEffectiveMaterials(String courseId) {
        List<Map<String, Object>> rows = db.list("""
                SELECT m.id AS material_id, m.kb_id, m.title AS material_title, v.file_type, v.version_no,
                       v.id AS version_id, v.index_build_id, v.embedding_space_id, v.chunk_count, v.published_at
                FROM material m
                JOIN material_version v ON v.id = m.effective_version_id AND v.material_id = m.id
                JOIN knowledge_base kb ON kb.id = m.kb_id AND kb.course_id = m.course_id AND kb.deleted_at IS NULL
                WHERE m.course_id = ? AND m.status = 'PUBLISHED' AND m.deleted_at IS NULL
                  AND v.status = 'PUBLISHED' AND v.deleted_at IS NULL
                ORDER BY m.id
                """, courseId);
        List<PublishedMaterial> out = new ArrayList<>(rows.size());
        for (Map<String, Object> r : rows) {
            out.add(new PublishedMaterial(
                    Db.str(r, "material_id"),
                    Db.str(r, "kb_id"),
                    Db.str(r, "material_title"),
                    Db.str(r, "file_type"),
                    Db.integer(r, "version_no", 0),
                    Db.str(r, "version_id"),
                    Db.str(r, "index_build_id"),
                    Db.str(r, "embedding_space_id"),
                    Db.integer(r, "chunk_count", 0),
                    Db.str(r, "published_at")
            ));
        }
        return out;
    }

    /**
     * For each requested version: total chunk rows and how many match the version's current
     * index_build_id AND embedding_space_id. Missing versions produce no row.
     */
    public List<VersionStats> versionStats(List<String> versionIds) {
        List<String> ids = cleanIds(versionIds);
        if (ids.isEmpty()) return List.of();
        String sql = "SELECT v.id AS version_id, v.status AS version_status, v.deleted_at AS version_deleted_at, "
                + "m.status AS material_status, m.deleted_at AS material_deleted_at, "
                + "COUNT(vc.id) AS total, "
                + "COALESCE(SUM(CASE WHEN vc.index_build_id = v.index_build_id "
                + "AND vc.embedding_space_id = v.embedding_space_id THEN 1 ELSE 0 END), 0) AS consistent "
                + "FROM material_version v JOIN material m ON m.id = v.material_id "
                + "LEFT JOIN version_chunk vc ON vc.version_id = v.id "
                + "WHERE v.id IN (" + placeholders(ids.size()) + ") "
                + "GROUP BY v.id, v.status, v.deleted_at, m.status, m.deleted_at";
        List<Map<String, Object>> rows = db.list(sql, ids.toArray());
        List<VersionStats> out = new ArrayList<>(rows.size());
        for (Map<String, Object> r : rows) {
            out.add(new VersionStats(
                    Db.str(r, "version_id"),
                    Db.str(r, "version_status"),
                    Db.str(r, "version_deleted_at"),
                    Db.str(r, "material_status"),
                    Db.str(r, "material_deleted_at"),
                    Db.integer(r, "total", 0),
                    Db.integer(r, "consistent", 0)
            ));
        }
        return out;
    }

    /**
     * F1 chunk load with full re-verification joins: course, material PUBLISHED/not deleted,
     * effective_version_id = version, version PUBLISHED/not deleted, chunk on current build and
     * embedding space. Optional filters narrow the already-validated allow-list.
     */
    public List<ChunkRecord> loadCourseChunks(String courseId, List<String> versionIds,
                                              Set<String> kbIds, Set<String> materialIds, Set<String> fileTypes) {
        List<String> ids = cleanIds(versionIds);
        if (ids.isEmpty()) return List.of();
        StringBuilder sql = new StringBuilder(CHUNK_SELECT).append(CHUNK_FROM);
        sql.append("WHERE vc.version_id IN (").append(placeholders(ids.size())).append(") ");
        List<Object> args = new ArrayList<>(ids);
        sql.append("AND m.course_id = ? ");
        args.add(courseId);
        sql.append("AND m.status = 'PUBLISHED' AND m.deleted_at IS NULL AND m.effective_version_id = v.id ");
        sql.append("AND v.status = 'PUBLISHED' AND v.deleted_at IS NULL ");
        sql.append("AND vc.index_build_id = v.index_build_id AND vc.embedding_space_id = v.embedding_space_id ");
        appendIn(sql, args, "m.kb_id", kbIds);
        appendIn(sql, args, "m.id", materialIds);
        appendIn(sql, args, "v.file_type", fileTypes);
        sql.append("ORDER BY vc.version_id, vc.chunk_no");
        return mapChunks(db.list(sql.toString(), args.toArray()));
    }

    /**
     * QA chunk load restricted to the supplied snapshot version ids. Historical (SUPERSEDED)
     * versions stay eligible because snapshots retain the question-time version; WITHDRAWN /
     * DELETED materials and deleted versions are excluded.
     */
    public List<ChunkRecord> loadQaChunks(List<String> versionIds) {
        List<String> ids = cleanIds(versionIds);
        if (ids.isEmpty()) return List.of();
        String sql = CHUNK_SELECT + CHUNK_FROM
                + "WHERE vc.version_id IN (" + placeholders(ids.size()) + ") "
                + "AND m.status = 'PUBLISHED' AND m.deleted_at IS NULL "
                + "AND v.status IN ('PUBLISHED', 'SUPERSEDED') AND v.deleted_at IS NULL "
                + "AND vc.index_build_id = v.index_build_id AND vc.embedding_space_id = v.embedding_space_id "
                + "ORDER BY vc.version_id, vc.chunk_no";
        return mapChunks(db.list(sql, ids.toArray()));
    }

    /** F2 main lookup: only the current effective version of a PUBLISHED material in this course. */
    public ChunkRecord findCurrentSource(String courseId, String chunkId) {
        String sql = CHUNK_SELECT + CHUNK_FROM
                + "WHERE vc.id = ? AND m.course_id = ? "
                + "AND m.status = 'PUBLISHED' AND m.deleted_at IS NULL AND m.effective_version_id = v.id "
                + "AND v.status = 'PUBLISHED' AND v.deleted_at IS NULL "
                + "AND vc.index_build_id = v.index_build_id AND vc.embedding_space_id = v.embedding_space_id";
        return oneChunk(db.list(sql, chunkId, courseId));
    }

    /**
     * F2 neighbour lookup (chunkNo-1 / +1): same version, current build and space, and the source
     * itself must still be the current effective version of a PUBLISHED, non-deleted material.
     */
    public ChunkRecord loadNeighbor(String courseId, String versionId, int chunkNo) {
        if (chunkNo < 1) return null;
        String sql = CHUNK_SELECT + CHUNK_FROM
                + "WHERE vc.version_id = ? AND vc.chunk_no = ? AND m.course_id = ? "
                + "AND m.status = 'PUBLISHED' AND m.deleted_at IS NULL AND m.effective_version_id = v.id "
                + "AND v.status = 'PUBLISHED' AND v.deleted_at IS NULL "
                + "AND vc.index_build_id = v.index_build_id AND vc.embedding_space_id = v.embedding_space_id";
        return oneChunk(db.list(sql, versionId, chunkNo, courseId));
    }

    private static List<ChunkRecord> mapChunks(List<Map<String, Object>> rows) {
        List<ChunkRecord> out = new ArrayList<>(rows.size());
        for (Map<String, Object> row : rows) out.add(ChunkRecord.fromRow(row));
        return out;
    }

    private static ChunkRecord oneChunk(List<Map<String, Object>> rows) {
        return rows.isEmpty() ? null : ChunkRecord.fromRow(rows.get(0));
    }

    private static void appendIn(StringBuilder sql, List<Object> args, String column, Set<String> values) {
        if (values == null || values.isEmpty()) return;
        List<String> sorted = new ArrayList<>(new LinkedHashSet<>(values));
        Collections.sort(sorted);
        sql.append("AND ").append(column).append(" IN (").append(placeholders(sorted.size())).append(") ");
        args.addAll(sorted);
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

    private static String placeholders(int n) {
        return String.join(",", Collections.nCopies(n, "?"));
    }
}
