package cn.icla.qa;

import cn.icla.common.ApiException;
import cn.icla.common.Db;
import cn.icla.common.Times;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Attempt detail (G8), stop (G10) and citation detail (G12).
 */
@Service
public class QaAttemptService {
    private final Db db;
    private final TransactionTemplate tx;
    private final QaAccess access;
    private final QaState state;
    private final QaViews views;
    private final QaEvents events;

    public QaAttemptService(Db db, TransactionTemplate tx, QaAccess access, QaState state, QaViews views, QaEvents events) {
        this.db = db;
        this.tx = tx;
        this.access = access;
        this.state = state;
        this.views = views;
        this.events = events;
    }

    // ================================================================== G8 attempt detail

    public Map<String, Object> attempt(String attemptId) {
        QaAccess.AttemptCtx ctx = access.requireAttempt(attemptId);
        return views.attemptDetail(ctx.attempt());
    }

    // ================================================================== G10 stop

    public Map<String, Object> stop(String attemptId) {
        QaAccess.AttemptCtx pre = access.requireAttempt(attemptId);
        String sessionId = QaConstants.str(pre.session(), "id");

        Map<String, Object> result = tx.execute(status -> {
            Map<String, Object> s = db.one("SELECT * FROM qa_session WHERE id = ? FOR UPDATE", sessionId);
            access.validateSession(s, "QA_ATTEMPT_NOT_FOUND");
            Map<String, Object> a = db.one("SELECT * FROM qa_attempt WHERE id = ? FOR UPDATE", attemptId);
            if (a == null) throw QaAccess.notFound("QA_ATTEMPT_NOT_FOUND");

            if (!QaConstants.isActiveStatus(QaConstants.str(a, "status"))) {
                // Terminal states are immutable: natural idempotence, no extra event.
                return views.attemptDetail(a);
            }
            String now = Times.now();
            QaState.Visibility vis = state.visibility(a);
            String stopReason;
            boolean userStopped = false;
            if (vis.hidden()) {
                stopReason = vis.hiddenReason();
            } else {
                stopReason = QaConstants.USER_STOPPED;
                userStopped = true;
            }
            if (userStopped) {
                String draft = QaConstants.str(a, "draft_markdown");
                if (draft == null) draft = "";
                db.update("UPDATE qa_attempt SET status = 'STOPPED', stop_reason = ?, draft_markdown = ?, answer_markdown = NULL, "
                                + "completed_at = ?, updated_at = ?, row_version = row_version + 1 "
                                + "WHERE id = ? AND status IN ('ACCEPTED','RETRIEVING','GENERATING')",
                        stopReason, draft, now, now, attemptId);
            } else {
                db.update("UPDATE qa_attempt SET status = 'STOPPED', stop_reason = ?, draft_markdown = NULL, answer_markdown = NULL, "
                                + "completed_at = ?, updated_at = ?, row_version = row_version + 1 "
                                + "WHERE id = ? AND status IN ('ACCEPTED','RETRIEVING','GENERATING')",
                        stopReason, now, now, attemptId);
            }
            if (attemptId.equals(QaConstants.str(s, "active_attempt_id"))) {
                db.update("UPDATE qa_session SET active_attempt_id = NULL, updated_at = ?, row_version = row_version + 1 WHERE id = ?",
                        now, sessionId);
            } else {
                db.update("UPDATE qa_session SET updated_at = ?, row_version = row_version + 1 WHERE id = ?", now, sessionId);
            }
            Map<String, Object> fresh = db.one("SELECT * FROM qa_attempt WHERE id = ?", attemptId);
            Map<String, Object> detail = views.attemptDetail(fresh);
            Map<String, Object> extra = new LinkedHashMap<>();
            extra.put("attempt", detail);
            events.append(attemptId, "attempt.stopped", extra);
            return detail;
        });
        return result;
    }

    // ================================================================== G12 citation detail

    public Map<String, Object> citation(String citationId) {
        QaAccess.CitationCtx ctx = access.requireCitation(citationId);
        QaState.Visibility vis = state.visibility(ctx.attempt());
        if (vis.hidden()) {
            if (QaConstants.SOURCE_WITHDRAWN.equals(vis.hiddenReason())) {
                throw ApiException.gone("CITATION_SOURCE_WITHDRAWN", "引用来源已撤回，当前不可查看。");
            }
            throw ApiException.gone("CITATION_SOURCE_DELETED", "引用来源已删除，当前不可查看。");
        }
        return views.citationDetail(ctx.citation());
    }
}
