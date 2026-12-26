package cn.icla.qa;

import cn.icla.common.ApiException;
import cn.icla.common.AuthContext;
import cn.icla.common.Db;
import cn.icla.common.Ids;
import org.springframework.stereotype.Component;

import java.util.Map;

/**
 * Ownership-first authorization for G3–G12. Deliberately does not reuse AccessService for
 * session/attempt/citation paths because the contract requires domain-specific 404 codes and
 * owner-first ordering (non-owner -> 404 even if the course is disabled).
 */
@Component
public class QaAccess {
    private final Db db;

    public QaAccess(Db db) {
        this.db = db;
    }

    public record SessionCtx(Map<String, Object> session, Map<String, Object> course, AuthContext.AuthUser actor) {}

    public record AttemptCtx(Map<String, Object> attempt, Map<String, Object> turn, Map<String, Object> session,
                             Map<String, Object> course, AuthContext.AuthUser actor) {}

    public record TurnCtx(Map<String, Object> turn, Map<String, Object> session, Map<String, Object> course,
                          AuthContext.AuthUser actor) {}

    public record CitationCtx(Map<String, Object> citation, Map<String, Object> attempt, Map<String, Object> turn,
                              Map<String, Object> session, Map<String, Object> course, AuthContext.AuthUser actor) {}

    /** DB-only access snapshot used by the worker, watchdog and the SSE loop (no ThreadLocal auth). */
    public record GuardState(Map<String, Object> attempt, Map<String, Object> turn, Map<String, Object> session,
                             Map<String, Object> course, boolean sessionActive, boolean ownerOk, boolean userActive,
                             boolean memberActive, boolean courseActive) {
        public boolean accessOk() {
            return sessionActive && ownerOk && userActive && memberActive && courseActive;
        }

        public boolean sessionDeleted() {
            return session != null && "DELETED".equals(QaConstants.str(session, "status"));
        }

        public boolean sessionMissing() {
            return session == null;
        }

        public boolean active() {
            return attempt != null && QaConstants.isActiveStatus(QaConstants.str(attempt, "status"));
        }
    }

    // ------------------------------------------------------------------ auth helper

    public AuthContext.AuthUser actor() {
        AuthContext.AuthUser actor = AuthContext.require();
        if (actor.isAdmin()) throw ApiException.forbidden();
        return actor;
    }

    public static ApiException notFound(String code) {
        return switch (code) {
            case "QA_SESSION_NOT_FOUND" -> ApiException.notFound(code, "会话不存在或不可访问。");
            case "QA_ATTEMPT_NOT_FOUND" -> ApiException.notFound(code, "回答尝试不存在或不可访问。");
            case "CITATION_NOT_FOUND" -> ApiException.notFound(code, "引用不存在或不可访问。");
            default -> ApiException.resourceNotFound();
        };
    }

    // ------------------------------------------------------------------ session

    public SessionCtx requireSession(String sessionId) {
        return validateSession(loadSession(sessionId), "QA_SESSION_NOT_FOUND");
    }

    /** Re-validates a session row already read/locked by the caller inside a transaction. */
    public SessionCtx validateSession(Map<String, Object> session, String notFoundCode) {
        AuthContext.AuthUser actor = actor();
        if (session == null || !"ACTIVE".equals(QaConstants.str(session, "status"))
                || !actor.userId().equals(QaConstants.str(session, "user_id"))) {
            throw notFound(notFoundCode);
        }
        String courseId = QaConstants.str(session, "course_id");
        Map<String, Object> course = db.one("SELECT * FROM course WHERE id = ?", courseId);
        if (course == null) throw notFound(notFoundCode);
        Map<String, Object> member = db.one(
                "SELECT id FROM course_member WHERE course_id = ? AND user_id = ? AND status = 'ACTIVE'",
                courseId, actor.userId());
        if (member == null) throw notFound(notFoundCode);
        if (!"ACTIVE".equals(QaConstants.str(course, "status"))) throw ApiException.courseDisabled();
        return new SessionCtx(session, course, actor);
    }

    private Map<String, Object> loadSession(String sessionId) {
        if (Ids.uuidOrNull(sessionId) == null) return null;
        return db.one("SELECT * FROM qa_session WHERE id = ?", sessionId);
    }

    // ------------------------------------------------------------------ attempt

    public AttemptCtx requireAttempt(String attemptId) {
        if (Ids.uuidOrNull(attemptId) == null) throw notFound("QA_ATTEMPT_NOT_FOUND");
        Map<String, Object> attempt = db.one("SELECT * FROM qa_attempt WHERE id = ?", attemptId);
        if (attempt == null) throw notFound("QA_ATTEMPT_NOT_FOUND");
        Map<String, Object> turn = db.one("SELECT * FROM qa_turn WHERE id = ?", QaConstants.str(attempt, "turn_id"));
        Map<String, Object> session = turn == null ? null
                : db.one("SELECT * FROM qa_session WHERE id = ?", QaConstants.str(turn, "session_id"));
        SessionCtx sc = validateSession(session, "QA_ATTEMPT_NOT_FOUND");
        return new AttemptCtx(attempt, turn, sc.session(), sc.course(), sc.actor());
    }

    // ------------------------------------------------------------------ turn (G11)

    public TurnCtx requireTurnForRetry(String turnId) {
        if (Ids.uuidOrNull(turnId) == null) throw notFound("RESOURCE_NOT_FOUND");
        Map<String, Object> turn = db.one("SELECT * FROM qa_turn WHERE id = ?", turnId);
        if (turn == null) throw notFound("RESOURCE_NOT_FOUND");
        Map<String, Object> session = db.one("SELECT * FROM qa_session WHERE id = ?", QaConstants.str(turn, "session_id"));
        SessionCtx sc = validateSession(session, "RESOURCE_NOT_FOUND");
        return new TurnCtx(turn, sc.session(), sc.course(), sc.actor());
    }

    // ------------------------------------------------------------------ citation (G12)

    public CitationCtx requireCitation(String citationId) {
        if (Ids.uuidOrNull(citationId) == null) throw notFound("CITATION_NOT_FOUND");
        Map<String, Object> citation = db.one("SELECT * FROM qa_citation WHERE id = ?", citationId);
        if (citation == null) throw notFound("CITATION_NOT_FOUND");
        Map<String, Object> attempt = db.one("SELECT * FROM qa_attempt WHERE id = ?", QaConstants.str(citation, "attempt_id"));
        Map<String, Object> turn = attempt == null ? null
                : db.one("SELECT * FROM qa_turn WHERE id = ?", QaConstants.str(attempt, "turn_id"));
        Map<String, Object> session = turn == null ? null
                : db.one("SELECT * FROM qa_session WHERE id = ?", QaConstants.str(turn, "session_id"));
        SessionCtx sc = validateSession(session, "CITATION_NOT_FOUND");
        return new CitationCtx(citation, attempt, turn, sc.session(), sc.course(), sc.actor());
    }

    // ------------------------------------------------------------------ DB-only inspection

    /**
     * No-throw inspection for worker/watchdog/SSE. {@code expectedUserId} is the stream owner;
     * null means only access state matters (worker).
     */
    public GuardState inspectAttempt(String attemptId, String expectedUserId) {
        if (attemptId == null || Ids.uuidOrNull(attemptId) == null) {
            return new GuardState(null, null, null, null, false, false, false, false, false);
        }
        Map<String, Object> attempt = db.one("SELECT * FROM qa_attempt WHERE id = ?", attemptId);
        if (attempt == null) {
            return new GuardState(null, null, null, null, false, false, false, false, false);
        }
        Map<String, Object> turn = db.one("SELECT * FROM qa_turn WHERE id = ?", QaConstants.str(attempt, "turn_id"));
        Map<String, Object> session = turn == null ? null
                : db.one("SELECT * FROM qa_session WHERE id = ?", QaConstants.str(turn, "session_id"));
        Map<String, Object> course = session == null ? null
                : db.one("SELECT * FROM course WHERE id = ?", QaConstants.str(session, "course_id"));
        String userId = session == null ? null : QaConstants.str(session, "user_id");
        Map<String, Object> user = userId == null ? null : db.one("SELECT id, status FROM app_user WHERE id = ?", userId);
        Map<String, Object> member = (session == null || userId == null) ? null
                : db.one("SELECT id FROM course_member WHERE course_id = ? AND user_id = ? AND status = 'ACTIVE'",
                QaConstants.str(session, "course_id"), userId);
        boolean sessionActive = session != null && "ACTIVE".equals(QaConstants.str(session, "status"));
        boolean ownerOk = expectedUserId == null || (userId != null && expectedUserId.equals(userId));
        boolean userActive = user != null && "ACTIVE".equals(QaConstants.str(user, "status"));
        boolean memberActive = member != null;
        boolean courseActive = course != null && "ACTIVE".equals(QaConstants.str(course, "status"));
        return new GuardState(attempt, turn, session, course, sessionActive, ownerOk, userActive, memberActive, courseActive);
    }
}
