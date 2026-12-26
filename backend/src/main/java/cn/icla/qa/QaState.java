package cn.icla.qa;

import cn.icla.common.Db;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Read-time state computation that must stay consistent across every QA entry point:
 * fixed-scope status, dynamic visibility/redaction, snapshot validity and retryability.
 * All methods only read; callers do their own authorization first.
 */
@Component
public class QaState {
    private final Db db;

    public QaState(Db db) {
        this.db = db;
    }

    public record Scope(String status, List<Map<String, Object>> knowledgeBases, List<String> invalidKnowledgeBaseIds) {}

    public record Visibility(boolean hidden, String hiddenReason) {
        public static Visibility visible() {
            return new Visibility(false, null);
        }

        public static Visibility hidden(String reason) {
            return new Visibility(true, reason);
        }
    }

    public record SnapshotHealth(String hiddenReason, boolean integrityOk) {
        public boolean valid() {
            return hiddenReason == null && integrityOk;
        }
    }

    // ------------------------------------------------------------------ scope

    public List<String> knowledgeBaseIds(Map<String, Object> session) {
        return QaConstants.stringList(QaConstants.str(session, "knowledge_base_ids"));
    }

    public Scope scope(Map<String, Object> session) {
        List<String> ids = knowledgeBaseIds(session);
        String courseId = QaConstants.str(session, "course_id");
        List<Map<String, Object>> knowledgeBases = new ArrayList<>();
        List<String> invalid = new ArrayList<>();
        for (String id : ids) {
            Map<String, Object> kb = db.one("SELECT id, course_id, name, deleted_at FROM knowledge_base WHERE id = ?", id);
            if (kb == null || !courseId.equals(QaConstants.str(kb, "course_id"))
                    || QaConstants.str(kb, "deleted_at") != null) {
                invalid.add(id);
            } else {
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("id", id);
                item.put("name", QaConstants.str(kb, "name"));
                knowledgeBases.add(item);
            }
        }
        if (!invalid.isEmpty()) return new Scope("INVALID", knowledgeBases, invalid);
        if (ids.isEmpty()) return new Scope("EMPTY", knowledgeBases, invalid);
        long published = countPublishedMaterials(courseId, ids);
        return new Scope(published > 0 ? "VALID" : "EMPTY", knowledgeBases, invalid);
    }

    public long countPublishedMaterials(String courseId, List<String> kbIds) {
        if (kbIds == null || kbIds.isEmpty()) return 0L;
        StringBuilder in = new StringBuilder();
        List<Object> args = new ArrayList<>();
        args.add(courseId);
        args.addAll(kbIds);
        for (int i = 0; i < kbIds.size(); i++) {
            if (i > 0) in.append(',');
            in.append('?');
        }
        String sql = "SELECT COUNT(*) FROM material m JOIN material_version v ON v.id = m.effective_version_id "
                + "WHERE m.course_id = ? AND m.kb_id IN (" + in + ") AND m.status = 'PUBLISHED' AND m.deleted_at IS NULL "
                + "AND v.status = 'PUBLISHED' AND v.deleted_at IS NULL";
        return db.count(sql, args.toArray());
    }

    // ------------------------------------------------------------------ snapshot

    public List<String> snapshotMaterialIds(String snapshotId) {
        List<String> out = new ArrayList<>();
        if (snapshotId == null) return out;
        for (Map<String, Object> row : db.list(
                "SELECT DISTINCT material_id FROM qa_snapshot_version WHERE snapshot_id = ? ORDER BY material_id", snapshotId)) {
            String id = QaConstants.str(row, "material_id");
            if (id != null) out.add(id);
        }
        return out;
    }

    /**
     * Snapshot health: material withdrawal/deletion (hiddenReason) and structural integrity of
     * version + chunks + build/embedding space. Retry requires {@code valid()}.
     */
    public SnapshotHealth snapshotHealth(String snapshotId, String courseId) {
        if (snapshotId == null) return new SnapshotHealth(null, false);
        Map<String, Object> snapshot = db.one("SELECT * FROM qa_snapshot WHERE id = ?", snapshotId);
        if (snapshot == null) return new SnapshotHealth(null, false);
        if (courseId != null && !courseId.equals(QaConstants.str(snapshot, "course_id"))) {
            return new SnapshotHealth(null, false);
        }
        List<Map<String, Object>> items = db.list(
                "SELECT * FROM qa_snapshot_version WHERE snapshot_id = ? ORDER BY material_id, version_id", snapshotId);
        if (items.isEmpty()) return new SnapshotHealth(null, false);
        String hidden = null;
        boolean integrity = true;
        for (Map<String, Object> item : items) {
            String materialId = QaConstants.str(item, "material_id");
            String versionId = QaConstants.str(item, "version_id");
            Map<String, Object> material = db.one("SELECT * FROM material WHERE id = ?", materialId);
            if (material == null || QaConstants.str(material, "deleted_at") != null
                    || "DELETED".equals(QaConstants.str(material, "status"))) {
                hidden = QaConstants.SOURCE_DELETED;
            } else if ("WITHDRAWN".equals(QaConstants.str(material, "status"))
                    || !"PUBLISHED".equals(QaConstants.str(material, "status"))) {
                if (hidden == null) hidden = QaConstants.SOURCE_WITHDRAWN;
            }
            if (material != null && courseId != null && !courseId.equals(QaConstants.str(material, "course_id"))) {
                integrity = false;
            }
            Map<String, Object> version = db.one("SELECT * FROM material_version WHERE id = ?", versionId);
            if (version == null || QaConstants.str(version, "deleted_at") != null
                    || !materialId.equals(QaConstants.str(version, "material_id"))) {
                integrity = false;
                continue;
            }
            String vs = QaConstants.str(version, "status");
            if (!"PUBLISHED".equals(vs) && !"SUPERSEDED".equals(vs)) integrity = false;
            long chunks = db.count(
                    "SELECT COUNT(*) FROM version_chunk WHERE version_id = ? AND index_build_id = ? AND embedding_space_id = ?",
                    versionId, QaConstants.str(item, "index_build_id"), QaConstants.str(item, "embedding_space_id"));
            if (chunks <= 0) integrity = false;
        }
        return new SnapshotHealth(hidden, integrity);
    }

    // ------------------------------------------------------------------ dynamic visibility

    /**
     * Dynamic visibility of an attempt. The dependency set is the union of cited material ids
     * and snapshot material ids: a completed answer that cites A but was built from a snapshot
     * containing B is hidden as soon as either source is withdrawn/deleted. This is deliberately
     * conservative and consistent with the worker's snapshot-wide checkpoint.
     */
    public Visibility visibility(Map<String, Object> attempt) {
        if (attempt == null) return Visibility.visible();
        Set<String> materialIds = new LinkedHashSet<>();
        String attemptId = QaConstants.str(attempt, "id");
        if (attemptId != null) {
            for (Map<String, Object> row : db.list(
                    "SELECT DISTINCT material_id FROM qa_citation WHERE attempt_id = ?", attemptId)) {
                String id = QaConstants.str(row, "material_id");
                if (id != null) materialIds.add(id);
            }
        }
        materialIds.addAll(snapshotMaterialIds(QaConstants.str(attempt, "snapshot_id")));

        boolean anyDeleted = false;
        boolean anyWithdrawn = false;
        for (String materialId : materialIds) {
            Map<String, Object> material = db.one("SELECT id, status, deleted_at FROM material WHERE id = ?", materialId);
            if (material == null || QaConstants.str(material, "deleted_at") != null
                    || "DELETED".equals(QaConstants.str(material, "status"))) {
                anyDeleted = true;
            } else if (!"PUBLISHED".equals(QaConstants.str(material, "status"))) {
                anyWithdrawn = true;
            }
        }
        if (anyDeleted) return Visibility.hidden(QaConstants.SOURCE_DELETED);
        if (anyWithdrawn) return Visibility.hidden(QaConstants.SOURCE_WITHDRAWN);

        String stopReason = QaConstants.str(attempt, "stop_reason");
        if (materialIds.isEmpty() && QaConstants.SOURCE_DELETED.equals(stopReason)) {
            return Visibility.hidden(QaConstants.SOURCE_DELETED);
        }
        if (materialIds.isEmpty() && QaConstants.SOURCE_WITHDRAWN.equals(stopReason)) {
            return Visibility.hidden(QaConstants.SOURCE_WITHDRAWN);
        }

        String redactedAt = QaConstants.str(attempt, "redacted_at");
        if (redactedAt != null) {
            String reason = QaConstants.str(attempt, "redaction_reason");
            if (reason != null && reason.toUpperCase().contains("WITHDRAW")) {
                return Visibility.hidden(QaConstants.SOURCE_WITHDRAWN);
            }
            return Visibility.hidden(QaConstants.SOURCE_DELETED);
        }
        return Visibility.visible();
    }

    // ------------------------------------------------------------------ retryability

    /**
     * Dynamic G11 preconditions for one attempt: FAILED/STOPPED, currently latest attempt of its
     * turn, no active attempt in the session, visible, and the snapshot is still valid.
     */
    public boolean retryable(Map<String, Object> attempt) {
        if (attempt == null) return false;
        String status = QaConstants.str(attempt, "status");
        if (!QaConstants.FAILED.equals(status) && !QaConstants.STOPPED.equals(status)) return false;
        if (visibility(attempt).hidden()) return false;
        Map<String, Object> turn = db.one("SELECT * FROM qa_turn WHERE id = ?", QaConstants.str(attempt, "turn_id"));
        if (turn == null || !QaConstants.str(attempt, "id").equals(QaConstants.str(turn, "current_attempt_id"))) return false;
        String sessionId = QaConstants.str(turn, "session_id");
        Map<String, Object> session = db.one("SELECT * FROM qa_session WHERE id = ?", sessionId);
        if (session == null || !"ACTIVE".equals(QaConstants.str(session, "status"))) return false;
        long active = db.count("SELECT COUNT(*) FROM qa_attempt a JOIN qa_turn t ON t.id = a.turn_id "
                + "WHERE t.session_id = ? AND a.status IN ('ACCEPTED','RETRIEVING','GENERATING')", sessionId);
        if (active > 0) return false;
        SnapshotHealth health = snapshotHealth(QaConstants.str(attempt, "snapshot_id"),
                QaConstants.str(session, "course_id"));
        return health.valid();
    }
}
