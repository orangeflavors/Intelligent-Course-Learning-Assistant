package cn.icla.qa;

import cn.icla.common.Db;
import cn.icla.common.Json;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Read-model builders for every QA response object. All content and visibility decisions are
 * made at read time; nothing here leaks a draft/answer/citation for HIDDEN attempts.
 */
@Component
public class QaViews {
    private final Db db;
    private final QaState state;

    public QaViews(Db db, QaState state) {
        this.db = db;
        this.state = state;
    }

    // ------------------------------------------------------------------ session

    public Map<String, Object> sessionView(Map<String, Object> session) {
        QaState.Scope scope = state.scope(session);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", QaConstants.str(session, "id"));
        out.put("courseId", QaConstants.str(session, "course_id"));
        out.put("title", QaConstants.str(session, "title"));
        out.put("titleSource", QaConstants.str(session, "title_source"));
        out.put("knowledgeBaseIds", state.knowledgeBaseIds(session));
        out.put("knowledgeBases", scope.knowledgeBases());
        out.put("scopeStatus", scope.status());
        out.put("turnCount", QaConstants.integer(session, "turn_count", 0));
        out.put("activeAttempt", activeAttemptRef(session));
        out.put("createdAt", QaConstants.str(session, "created_at"));
        out.put("updatedAt", QaConstants.str(session, "updated_at"));
        return out;
    }

    public Map<String, Object> sessionListItem(Map<String, Object> session) {
        Map<String, Object> out = new LinkedHashMap<>(sessionView(session));
        Map<String, Object> turn = db.one("SELECT * FROM qa_turn WHERE session_id = ? ORDER BY turn_no DESC LIMIT 1",
                QaConstants.str(session, "id"));
        if (turn == null) {
            out.put("lastTurn", null);
            return out;
        }
        Map<String, Object> latest = db.one("SELECT * FROM qa_attempt WHERE turn_id = ? ORDER BY attempt_no DESC LIMIT 1",
                QaConstants.str(turn, "id"));
        Map<String, Object> lastTurn = new LinkedHashMap<>();
        lastTurn.put("turnId", QaConstants.str(turn, "id"));
        lastTurn.put("turnNo", QaConstants.integer(turn, "turn_no", 0));
        lastTurn.put("question", QaConstants.str(turn, "question"));
        lastTurn.put("latestAttempt", latest == null ? null : attemptSummary(latest));
        out.put("lastTurn", lastTurn);
        return out;
    }

    private Map<String, Object> activeAttemptRef(Map<String, Object> session) {
        String activeId = QaConstants.str(session, "active_attempt_id");
        if (activeId == null) return null;
        Map<String, Object> attempt = db.one("SELECT * FROM qa_attempt WHERE id = ?", activeId);
        if (attempt == null || !QaConstants.isActiveStatus(QaConstants.str(attempt, "status"))) return null;
        return attemptRef(attempt);
    }

    public Map<String, Object> attemptRef(Map<String, Object> attempt) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("attemptId", QaConstants.str(attempt, "id"));
        out.put("turnId", QaConstants.str(attempt, "turn_id"));
        out.put("attemptNo", QaConstants.integer(attempt, "attempt_no", 0));
        out.put("status", QaConstants.str(attempt, "status"));
        out.put("stage", QaConstants.str(attempt, "stage"));
        out.put("acceptedAt", QaConstants.str(attempt, "accepted_at"));
        out.put("streamUrl", QaConstants.streamUrl(QaConstants.str(attempt, "id")));
        return out;
    }

    // ------------------------------------------------------------------ attempt summary

    public Map<String, Object> attemptSummary(Map<String, Object> attempt) {
        QaState.Visibility vis = state.visibility(attempt);
        boolean hidden = vis.hidden();
        String status = QaConstants.str(attempt, "status");
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", QaConstants.str(attempt, "id"));
        out.put("attemptNo", QaConstants.integer(attempt, "attempt_no", 0));
        out.put("status", status);
        out.put("stage", QaConstants.str(attempt, "stage"));
        if ("COMPLETED".equals(status) && !hidden) out.put("resultType", QaConstants.str(attempt, "result_type"));
        if ("STOPPED".equals(status) && !hidden) out.put("stopReason", QaConstants.str(attempt, "stop_reason"));
        if ("FAILED".equals(status) && !hidden) out.put("failureCode", QaConstants.str(attempt, "failure_code"));
        out.put("retryable", state.retryable(attempt));
        out.put("visibility", hidden ? QaConstants.HIDDEN : QaConstants.VISIBLE);
        if (hidden) out.put("hiddenReason", vis.hiddenReason());
        out.put("acceptedAt", QaConstants.str(attempt, "accepted_at"));
        out.put("completedAt", QaConstants.str(attempt, "completed_at"));
        out.put("updatedAt", QaConstants.str(attempt, "updated_at"));
        return out;
    }

    // ------------------------------------------------------------------ turn item

    public Map<String, Object> turnItem(Map<String, Object> turn) {
        String turnId = QaConstants.str(turn, "id");
        List<Map<String, Object>> rows = db.list(
                "SELECT * FROM qa_attempt WHERE turn_id = ? ORDER BY attempt_no ASC", turnId);
        List<Map<String, Object>> attempts = new ArrayList<>();
        for (Map<String, Object> row : rows) attempts.add(attemptSummary(row));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", turnId);
        out.put("sessionId", QaConstants.str(turn, "session_id"));
        out.put("turnNo", QaConstants.integer(turn, "turn_no", 0));
        out.put("question", QaConstants.str(turn, "question"));
        out.put("attemptsCount", attempts.size());
        out.put("latestAttempt", attempts.isEmpty() ? null : attempts.get(attempts.size() - 1));
        out.put("attempts", attempts);
        out.put("createdAt", QaConstants.str(turn, "created_at"));
        out.put("updatedAt", QaConstants.str(turn, "updated_at"));
        return out;
    }

    // ------------------------------------------------------------------ attempt detail

    public Map<String, Object> attemptDetail(String attemptId) {
        Map<String, Object> attempt = db.one("SELECT * FROM qa_attempt WHERE id = ?", attemptId);
        return attempt == null ? null : attemptDetail(attempt);
    }

    public Map<String, Object> attemptDetail(Map<String, Object> attempt) {
        String attemptId = QaConstants.str(attempt, "id");
        Map<String, Object> turn = db.one("SELECT session_id FROM qa_turn WHERE id = ?", QaConstants.str(attempt, "turn_id"));
        String sessionId = turn == null ? null : QaConstants.str(turn, "session_id");
        String status = QaConstants.str(attempt, "status");
        QaState.Visibility vis = state.visibility(attempt);
        boolean hidden = vis.hidden();
        boolean retryable = state.retryable(attempt);

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", attemptId);
        out.put("sessionId", sessionId);
        out.put("turnId", QaConstants.str(attempt, "turn_id"));
        out.put("attemptNo", QaConstants.integer(attempt, "attempt_no", 0));
        out.put("requestId", QaConstants.str(attempt, "request_id"));
        out.put("status", status);
        out.put("stage", QaConstants.str(attempt, "stage"));
        out.put("acceptedAt", QaConstants.str(attempt, "accepted_at"));
        out.put("startedAt", QaConstants.str(attempt, "started_at"));
        out.put("firstTokenAt", QaConstants.str(attempt, "first_token_at"));
        out.put("completedAt", QaConstants.str(attempt, "completed_at"));
        out.put("updatedAt", QaConstants.str(attempt, "updated_at"));
        out.put("visibility", hidden ? QaConstants.HIDDEN : QaConstants.VISIBLE);
        out.put("hiddenReason", hidden ? vis.hiddenReason() : null);
        out.put("resultType", null);
        out.put("stopReason", null);
        out.put("failure", null);
        out.put("retryable", retryable);
        out.put("retryOfAttemptId", QaConstants.str(attempt, "retry_of_attempt_id"));
        out.put("answer", null);
        out.put("draft", null);

        if (hidden) return out;

        if ("COMPLETED".equals(status)) {
            out.put("resultType", QaConstants.str(attempt, "result_type"));
            List<Map<String, Object>> citations = citationSummaries(attemptId);
            boolean historical = citations.stream().anyMatch(c -> "HISTORICAL".equals(c.get("versionRelation")));
            Map<String, Object> answer = new LinkedHashMap<>();
            answer.put("markdown", QaConstants.str(attempt, "answer_markdown"));
            answer.put("citations", citations);
            answer.put("missingPoints", QaConstants.stringList(QaConstants.str(attempt, "missing_points_json")));
            answer.put("clarification", QaConstants.str(attempt, "clarification"));
            answer.put("versionNotice", historical ? "QUESTION_TIME_VERSION" : null);
            out.put("answer", answer);
        } else if ("FAILED".equals(status)) {
            String code = QaConstants.str(attempt, "failure_code");
            Map<String, Object> failure = new LinkedHashMap<>();
            failure.put("code", code);
            failure.put("message", QaConstants.failureMessage(code));
            failure.put("retryable", retryable);
            out.put("failure", failure);
        } else if ("STOPPED".equals(status)) {
            String stopReason = QaConstants.str(attempt, "stop_reason");
            out.put("stopReason", stopReason);
            if ("USER_STOPPED".equals(stopReason)) {
                String draft = QaConstants.str(attempt, "draft_markdown");
                if (draft != null) {
                    Map<String, Object> d = new LinkedHashMap<>();
                    d.put("markdown", draft);
                    d.put("notice", "UNVERIFIED_DRAFT");
                    out.put("draft", d);
                }
            }
        }
        return out;
    }

    // ------------------------------------------------------------------ citations

    public List<Map<String, Object>> citationSummaries(String attemptId) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> c : db.list("SELECT * FROM qa_citation WHERE attempt_id = ? ORDER BY ref_no ASC", attemptId)) {
            Map<String, Object> summary = new LinkedHashMap<>();
            summary.put("citationId", QaConstants.str(c, "id"));
            summary.put("refNo", QaConstants.integer(c, "ref_no", 0));
            summary.put("title", QaConstants.str(c, "material_title_snapshot"));
            summary.put("versionNo", QaConstants.integer(c, "version_no_snapshot", 0));
            summary.put("locatorLabel", QaConstants.str(c, "locator_label"));
            summary.put("versionRelation", versionRelation(c));
            out.add(summary);
        }
        return out;
    }

    private String versionRelation(Map<String, Object> citation) {
        Map<String, Object> material = db.one("SELECT id, status, effective_version_id, deleted_at FROM material WHERE id = ?",
                QaConstants.str(citation, "material_id"));
        if (material == null || QaConstants.str(material, "deleted_at") != null
                || !"PUBLISHED".equals(QaConstants.str(material, "status"))) {
            return "HISTORICAL";
        }
        return QaConstants.str(citation, "version_id").equals(QaConstants.str(material, "effective_version_id"))
                ? "CURRENT" : "HISTORICAL";
    }

    public Map<String, Object> citationDetail(Map<String, Object> citation) {
        String versionId = QaConstants.str(citation, "version_id");
        String materialId = QaConstants.str(citation, "material_id");
        String attemptId = QaConstants.str(citation, "attempt_id");
        Map<String, Object> material = db.one("SELECT * FROM material WHERE id = ?", materialId);
        Map<String, Object> citedVersion = db.one("SELECT * FROM material_version WHERE id = ?", versionId);
        boolean current = material != null && QaConstants.str(material, "deleted_at") == null
                && "PUBLISHED".equals(QaConstants.str(material, "status"))
                && versionId.equals(QaConstants.str(material, "effective_version_id"));

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("citationId", QaConstants.str(citation, "id"));
        out.put("refNo", QaConstants.integer(citation, "ref_no", 0));
        out.put("attemptId", attemptId);
        out.put("availability", "AVAILABLE");

        Map<String, Object> mat = new LinkedHashMap<>();
        mat.put("id", materialId);
        mat.put("title", QaConstants.str(citation, "material_title_snapshot"));
        mat.put("fileType", QaConstants.str(citation, "file_type_snapshot"));
        if (material != null) {
            String kbId = QaConstants.str(material, "kb_id");
            mat.put("kbId", kbId);
            Map<String, Object> kb = kbId == null ? null
                    : db.one("SELECT name FROM knowledge_base WHERE id = ? AND deleted_at IS NULL", kbId);
            mat.put("kbName", kb == null ? null : QaConstants.str(kb, "name"));
        }
        out.put("material", mat);

        Map<String, Object> version = new LinkedHashMap<>();
        version.put("id", versionId);
        version.put("versionNo", QaConstants.integer(citation, "version_no_snapshot", 0));
        version.put("relation", current ? "CURRENT" : "HISTORICAL");
        Integer currentVersionNo = null;
        if (!current && material != null) {
            Map<String, Object> currentVersion = db.one("SELECT version_no FROM material_version WHERE id = ?",
                    QaConstants.str(material, "effective_version_id"));
            if (currentVersion != null) {
                currentVersionNo = QaConstants.integer(currentVersion, "version_no", 0);
                version.put("currentVersionNo", currentVersionNo);
            }
        }
        if (citedVersion != null && QaConstants.str(citedVersion, "published_at") != null) {
            version.put("publishedAt", QaConstants.str(citedVersion, "published_at"));
        }
        out.put("version", version);

        out.put("locator", Json.readMap(QaConstants.str(citation, "locator_json")));
        out.put("locatorLabel", QaConstants.str(citation, "locator_label"));

        Map<String, Object> quote = new LinkedHashMap<>();
        quote.put("text", QaConstants.str(citation, "quote_text"));
        quote.put("truncated", QaConstants.integer(citation, "quote_truncated", 0) != 0);
        out.put("quote", quote);

        Map<String, Object> context = new LinkedHashMap<>();
        context.put("before", null);
        context.put("after", null);
        Map<String, Object> chunk = db.one("SELECT * FROM version_chunk WHERE id = ?", QaConstants.str(citation, "chunk_id"));
        if (chunk != null) {
            int no = QaConstants.integer(chunk, "chunk_no", 0);
            String build = QaConstants.str(chunk, "index_build_id");
            Map<String, Object> before = db.one("SELECT text FROM version_chunk WHERE version_id = ? AND index_build_id = ? AND chunk_no = ?",
                    versionId, build, no - 1);
            Map<String, Object> after = db.one("SELECT text FROM version_chunk WHERE version_id = ? AND index_build_id = ? AND chunk_no = ?",
                    versionId, build, no + 1);
            if (before != null) context.put("before", QaConstants.str(before, "text"));
            if (after != null) context.put("after", QaConstants.str(after, "text"));
        }
        out.put("context", context);

        String notice;
        if (current) {
            notice = "当前为文本定位视图；请以课程正式发布信息为准。";
        } else if (currentVersionNo != null) {
            notice = "该引用来自历史版本，当前生效版本为 v" + currentVersionNo + "；请以当前生效版本为准。当前为文本定位视图。";
        } else {
            notice = "该引用来自历史版本，当前暂无生效版本；请以课程正式发布信息为准。当前为文本定位视图。";
        }
        out.put("notice", notice);
        return out;
    }

    // ------------------------------------------------------------------ accepted

    public Map<String, Object> accepted(Map<String, Object> attempt, Map<String, Object> turn) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("sessionId", QaConstants.str(turn, "session_id"));
        out.put("turnId", QaConstants.str(turn, "id"));
        out.put("turnNo", QaConstants.integer(turn, "turn_no", 0));
        out.put("attemptId", QaConstants.str(attempt, "id"));
        out.put("attemptNo", QaConstants.integer(attempt, "attempt_no", 0));
        out.put("requestId", QaConstants.str(attempt, "request_id"));
        out.put("status", "ACCEPTED");
        out.put("stage", "QUEUED");
        out.put("acceptedAt", QaConstants.str(attempt, "accepted_at"));
        out.put("streamUrl", QaConstants.streamUrl(QaConstants.str(attempt, "id")));
        out.put("retryOfAttemptId", QaConstants.str(attempt, "retry_of_attempt_id"));
        return out;
    }
}
