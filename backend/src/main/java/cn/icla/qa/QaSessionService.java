package cn.icla.qa;

import cn.icla.audit.AuditService;
import cn.icla.common.ApiException;
import cn.icla.common.AuthContext;
import cn.icla.common.Db;
import cn.icla.common.Ids;
import cn.icla.common.Json;
import cn.icla.common.RequestContext;
import cn.icla.common.Times;
import cn.icla.common.Validate;
import cn.icla.config.IclaProperties;
import cn.icla.security.RateLimiter;
import cn.icla.service.AccessService;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

/**
 * Session / turn operations: G1–G7 and G11. State transitions that touch attempts are performed
 * under the same session -> attempt lock order as the worker, stop and delete paths.
 */
@Service
public class QaSessionService {
    private final Db db;
    private final TransactionTemplate tx;
    private final AccessService accessService;
    private final QaAccess access;
    private final QaState state;
    private final QaViews views;
    private final QaEvents events;
    private final QaWorker worker;
    private final QaCursor cursor;
    private final RateLimiter rateLimiter;
    private final AuditService audit;
    private final IclaProperties props;

    public QaSessionService(Db db, TransactionTemplate tx, AccessService accessService, QaAccess access,
                            QaState state, QaViews views, QaEvents events, QaWorker worker, QaCursor cursor,
                            RateLimiter rateLimiter, AuditService audit, IclaProperties props) {
        this.db = db;
        this.tx = tx;
        this.accessService = accessService;
        this.access = access;
        this.state = state;
        this.views = views;
        this.events = events;
        this.worker = worker;
        this.cursor = cursor;
        this.rateLimiter = rateLimiter;
        this.audit = audit;
        this.props = props;
    }

    // ================================================================== G1 create

    public Map<String, Object> createSession(String courseId, Map<String, Object> body) {
        accessService.requireMember(courseId);
        AuthContext.AuthUser actor = AuthContext.require();
        List<String> ids = validateKnowledgeBaseIds(body);

        Map<String, Object> probe = new LinkedHashMap<>();
        probe.put("course_id", courseId);
        probe.put("knowledge_base_ids", Json.write(ids));
        QaState.Scope scope = state.scope(probe);
        if ("INVALID".equals(scope.status())) {
            Map<String, Object> details = new LinkedHashMap<>();
            details.put("invalidKnowledgeBaseIds", scope.invalidKnowledgeBaseIds());
            throw ApiException.conflict("QA_SCOPE_INVALID", "所选知识库不属于本课程或已被删除。", details);
        }
        if ("EMPTY".equals(scope.status())) {
            throw ApiException.conflict("QA_SCOPE_EMPTY", "所选范围内没有已发布的资料，请选择其他知识库。");
        }

        String id = Ids.newId();
        String now = Times.now();
        String kbJson = Json.write(ids);
        tx.execute(status -> {
            db.insert("INSERT INTO qa_session (id, user_id, course_id, title, title_source, knowledge_base_ids, turn_count, "
                            + "active_attempt_id, status, deleted_at, row_version, created_at, updated_at) "
                            + "VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?)",
                    id, actor.userId(), courseId, "新会话", "AUTO", kbJson, 0, null, "ACTIVE", null, 1, now, now);
            return null;
        });
        Map<String, Object> session = db.one("SELECT * FROM qa_session WHERE id = ?", id);
        return views.sessionView(session);
    }

    private List<String> validateKnowledgeBaseIds(Map<String, Object> body) {
        if (body == null || !body.containsKey("knowledgeBaseIds") || body.get("knowledgeBaseIds") == null) {
            throw Validate.fail("knowledgeBaseIds", "REQUIRED", "knowledgeBaseIds 为必填项。");
        }
        Object raw = body.get("knowledgeBaseIds");
        if (!(raw instanceof List<?> list)) {
            throw Validate.fail("knowledgeBaseIds", "INVALID", "knowledgeBaseIds 必须为 UUID 数组。");
        }
        if (list.isEmpty()) {
            throw ApiException.conflict("QA_SCOPE_EMPTY", "会话范围为空，请至少选择一个包含已发布资料的知识库。");
        }
        LinkedHashSet<String> dedupe = new LinkedHashSet<>();
        for (Object o : list) {
            if (!(o instanceof String s)) {
                throw Validate.fail("knowledgeBaseIds", "INVALID", "knowledgeBaseIds 必须为合法的 UUID 数组。");
            }
            String uuid = Ids.uuidOrNull(s);
            if (uuid == null) {
                throw Validate.fail("knowledgeBaseIds", "INVALID", "knowledgeBaseIds 必须为合法的 UUID 数组。");
            }
            dedupe.add(uuid);
        }
        if (dedupe.size() > 20) {
            throw Validate.fail("knowledgeBaseIds", "INVALID", "知识库数量不能超过 20 个。");
        }
        return new ArrayList<>(dedupe);
    }

    // ================================================================== G2 list

    public Map<String, Object> listSessions(String courseId, Map<String, String> params) {
        accessService.requireMember(courseId);
        String userId = AuthContext.require().userId();
        int limit = Validate.queryInt(params, "limit", 1, 50, 20);
        QaCursor.Position pos = null;
        String rawCursor = params == null ? null : params.get("cursor");
        if (rawCursor != null && !rawCursor.isBlank()) pos = cursor.decode(rawCursor);

        List<Object> args = new ArrayList<>();
        StringBuilder sql = new StringBuilder("SELECT * FROM qa_session WHERE user_id = ? AND course_id = ? AND status = 'ACTIVE'");
        args.add(userId);
        args.add(courseId);
        if (pos != null) {
            sql.append(" AND (updated_at < ? OR (updated_at = ? AND id < ?))");
            args.add(pos.updatedAt());
            args.add(pos.updatedAt());
            args.add(pos.id());
        }
        sql.append(" ORDER BY updated_at DESC, id DESC LIMIT ?");
        args.add(limit + 1);
        List<Map<String, Object>> rows = db.list(sql.toString(), args.toArray());
        boolean hasMore = rows.size() > limit;
        if (hasMore) rows = new ArrayList<>(rows.subList(0, limit));
        List<Map<String, Object>> items = new ArrayList<>();
        for (Map<String, Object> row : rows) items.add(views.sessionListItem(row));
        String nextCursor = null;
        if (hasMore && !rows.isEmpty()) {
            Map<String, Object> last = rows.get(rows.size() - 1);
            nextCursor = cursor.encode(QaConstants.str(last, "updated_at"), QaConstants.str(last, "id"));
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("items", items);
        out.put("nextCursor", nextCursor);
        return out;
    }

    // ================================================================== G3 get

    public Map<String, Object> getSession(String sessionId) {
        QaAccess.SessionCtx ctx = access.requireSession(sessionId);
        return views.sessionView(ctx.session());
    }

    // ================================================================== G4 turns

    public Map<String, Object> listTurns(String sessionId, Map<String, String> params) {
        QaAccess.SessionCtx ctx = access.requireSession(sessionId);
        int limit = Validate.queryInt(params, "limit", 1, 50, 20);
        int beforeTurnNo = 0;
        String rawBefore = params == null ? null : params.get("beforeTurnNo");
        if (rawBefore != null && !rawBefore.isBlank()) {
            beforeTurnNo = Validate.queryInt(params, "beforeTurnNo", 1, Integer.MAX_VALUE, 0);
        }
        List<Object> args = new ArrayList<>();
        StringBuilder sql = new StringBuilder("SELECT * FROM qa_turn WHERE session_id = ?");
        args.add(QaConstants.str(ctx.session(), "id"));
        if (beforeTurnNo > 0) {
            sql.append(" AND turn_no < ?");
            args.add(beforeTurnNo);
        }
        sql.append(" ORDER BY turn_no DESC LIMIT ?");
        args.add(limit + 1);
        List<Map<String, Object>> rows = db.list(sql.toString(), args.toArray());
        boolean hasMore = rows.size() > limit;
        if (hasMore) rows = new ArrayList<>(rows.subList(0, limit));
        List<Map<String, Object>> items = new ArrayList<>();
        for (Map<String, Object> row : rows) items.add(views.turnItem(row));
        Integer nextBefore = null;
        if (hasMore && !rows.isEmpty()) nextBefore = QaConstants.integer(rows.get(rows.size() - 1), "turn_no", 0);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("items", items);
        out.put("nextBeforeTurnNo", nextBefore);
        return out;
    }

    // ================================================================== G5 rename

    public Map<String, Object> updateTitle(String sessionId, Map<String, Object> body) {
        access.requireSession(sessionId);
        String title = validateTitle(body);
        Map<String, Object> updated = tx.execute(status -> {
            Map<String, Object> s = db.one("SELECT * FROM qa_session WHERE id = ? FOR UPDATE", sessionId);
            access.validateSession(s, "QA_SESSION_NOT_FOUND");
            String now = Times.now();
            db.update("UPDATE qa_session SET title = ?, title_source = 'USER', updated_at = ?, row_version = row_version + 1 WHERE id = ?",
                    title, now, sessionId);
            return db.one("SELECT * FROM qa_session WHERE id = ?", sessionId);
        });
        return views.sessionView(updated);
    }

    private String validateTitle(Map<String, Object> body) {
        if (body == null || body.get("title") == null) throw Validate.fail("title", "REQUIRED", "title 为必填项。");
        Object raw = body.get("title");
        if (!(raw instanceof String s)) throw Validate.fail("title", "INVALID", "title 必须为字符串。");
        String t = s.strip();
        if (t.isEmpty()) throw Validate.fail("title", "REQUIRED", "title 不能为空。");
        for (int i = 0; i < t.length(); ) {
            int cp = t.codePointAt(i);
            i += Character.charCount(cp);
            if (Character.isISOControl(cp) || cp == '\uFEFF' || cp == '\u200B') {
                throw Validate.fail("title", "NOT_ALLOWED", "title 不能包含控制字符。");
            }
        }
        int len = t.codePointCount(0, t.length());
        if (len > 60) throw Validate.fail("title", "TOO_LONG", "title 不能超过 60 个字符。");
        return t;
    }

    // ================================================================== G6 delete

    public void deleteSession(String sessionId, String confirmHeader) {
        if (confirmHeader == null || !confirmHeader.equals(sessionId)) {
            throw ApiException.badRequest("CONFIRMATION_REQUIRED", "缺少或无效的 X-Confirm-Resource 确认头。");
        }
        access.requireSession(sessionId);
        String rid = RequestContext.requireRequestId();
        String actorId = AuthContext.require().userId();
        tx.execute(status -> {
            Map<String, Object> s = db.one("SELECT * FROM qa_session WHERE id = ? FOR UPDATE", sessionId);
            QaAccess.SessionCtx ctx = access.validateSession(s, "QA_SESSION_NOT_FOUND");
            String now = Times.now();

            String activeId = QaConstants.str(s, "active_attempt_id");
            if (activeId != null) {
                Map<String, Object> a = db.one("SELECT * FROM qa_attempt WHERE id = ? FOR UPDATE", activeId);
                if (a != null && QaConstants.isActiveStatus(QaConstants.str(a, "status"))) {
                    // Delete: stop the attempt silently; no attempt.* terminal event is written and
                    // the open SSE connections observe the session deletion and close.
                    db.update("UPDATE qa_attempt SET status = 'STOPPED', stop_reason = 'ACCESS_REVOKED', "
                                    + "answer_markdown = NULL, draft_markdown = NULL, completed_at = ?, updated_at = ?, "
                                    + "row_version = row_version + 1 WHERE id = ? AND status IN ('ACCEPTED','RETRIEVING','GENERATING')",
                            now, now, activeId);
                }
            }
            db.update("UPDATE qa_session SET status = 'DELETED', deleted_at = ?, active_attempt_id = NULL, updated_at = ?, "
                    + "row_version = row_version + 1 WHERE id = ?", now, now, sessionId);
            db.insert("INSERT INTO purge_job (id, target_type, target_id, state, attempt_count, next_run_at, request_id, created_at) "
                            + "VALUES (?,?,?,?,?,?,?,?)",
                    Ids.newId(), "SESSION", sessionId, "PENDING", 1, now, rid, now);

            Map<String, Object> metadata = new LinkedHashMap<>();
            metadata.put("sessionId", sessionId);
            metadata.put("ownerUserId", actorId);
            metadata.put("requestId", rid);
            audit.success("QA_SESSION_DELETED", "PLATFORM", "QA_SESSION", sessionId, QaConstants.str(ctx.course(), "id"), metadata);
            return null;
        });
    }

    // ================================================================== G7 ask

    public Map<String, Object> ask(String sessionId, Map<String, Object> body) {
        QaAccess.SessionCtx pre = access.requireSession(sessionId);
        String question = validateQuestion(body);
        rateLimiter.acquire("QA_GENERATE", pre.actor().userId(), 10, 60);
        String requestId = RequestContext.requireRequestId();

        AskOutcome outcome = tx.execute(status -> askInTx(sessionId, question, requestId));
        if (outcome == null) throw ApiException.internal();
        worker.dispatch(outcome.attemptId());
        return outcome.accepted();
    }

    private record AskOutcome(Map<String, Object> accepted, String attemptId) {}

    private AskOutcome askInTx(String sessionId, String question, String requestId) {
        Map<String, Object> s = db.one("SELECT * FROM qa_session WHERE id = ? FOR UPDATE", sessionId);
        QaAccess.SessionCtx ctx = access.validateSession(s, "QA_SESSION_NOT_FOUND");
        String actorId = ctx.actor().userId();

        Map<String, Object> active = db.one("SELECT a.* FROM qa_attempt a JOIN qa_turn t ON t.id = a.turn_id "
                + "WHERE t.session_id = ? AND a.status IN ('ACCEPTED','RETRIEVING','GENERATING') "
                + "ORDER BY a.accepted_at DESC LIMIT 1", sessionId);
        if (active != null) throw qaBusy(active);

        QaState.Scope scope = state.scope(s);
        if ("INVALID".equals(scope.status())) {
            Map<String, Object> details = new LinkedHashMap<>();
            details.put("invalidKnowledgeBaseIds", scope.invalidKnowledgeBaseIds());
            throw ApiException.conflict("QA_SCOPE_INVALID", "会话固定的知识库范围已失效，请新建会话。", details);
        }
        if ("EMPTY".equals(scope.status())) {
            throw ApiException.conflict("QA_SCOPE_EMPTY", "会话范围内暂无已发布资料，请稍后重试或新建会话。");
        }

        List<String> kbIds = state.knowledgeBaseIds(s);
        List<Map<String, Object>> snapshotRows = captureRows(ctx.course() == null ? QaConstants.str(s, "course_id")
                : QaConstants.str(ctx.course(), "id"), kbIds);
        if (snapshotRows.isEmpty()) {
            throw ApiException.conflict("QA_SCOPE_EMPTY", "会话范围内暂无已发布资料，请稍后重试或新建会话。");
        }

        String now = Times.now();
        String turnId = Ids.newId();
        String snapshotId = Ids.newId();
        String attemptId = Ids.newId();
        int turnCount = QaConstants.integer(s, "turn_count", 0);
        int turnNo = turnCount + 1;
        String courseId = QaConstants.str(s, "course_id");

        db.insert("INSERT INTO qa_turn (id, session_id, turn_no, question, snapshot_id, current_attempt_id, attempt_count, "
                        + "created_at, updated_at) VALUES (?,?,?,?,?,?,?,?,?)",
                turnId, sessionId, turnNo, question, snapshotId, null, 0, now, now);

        StringBuilder hashInput = new StringBuilder();
        for (Map<String, Object> row : snapshotRows) {
            hashInput.append(QaConstants.str(row, "version_id")).append('|')
                    .append(QaConstants.str(row, "material_id")).append('|')
                    .append(QaConstants.str(row, "content_hash")).append('|')
                    .append(QaConstants.str(row, "embedding_space_id")).append('|')
                    .append(QaConstants.str(row, "index_build_id")).append('|')
                    .append(QaConstants.integer(row, "version_no", 0)).append('\n');
        }
        String snapshotHash = Json.sha256Hex(hashInput.toString());
        db.insert("INSERT INTO qa_snapshot (id, turn_id, course_id, knowledge_base_ids, snapshot_hash, captured_at) "
                + "VALUES (?,?,?,?,?,?)", snapshotId, turnId, courseId, QaConstants.str(s, "knowledge_base_ids"), snapshotHash, now);
        for (Map<String, Object> row : snapshotRows) {
            db.insert("INSERT INTO qa_snapshot_version (snapshot_id, version_id, material_id, kb_id, material_title, version_no, "
                            + "file_type, content_hash, embedding_space_id, index_build_id) VALUES (?,?,?,?,?,?,?,?,?,?)",
                    snapshotId, QaConstants.str(row, "version_id"), QaConstants.str(row, "material_id"),
                    QaConstants.str(row, "kb_id"), QaConstants.str(row, "material_title"),
                    QaConstants.integer(row, "version_no", 1), QaConstants.str(row, "file_type"),
                    QaConstants.str(row, "content_hash"), QaConstants.str(row, "embedding_space_id"),
                    QaConstants.str(row, "index_build_id"));
        }

        db.insert("INSERT INTO qa_attempt (id, turn_id, attempt_no, snapshot_id, request_id, retry_of_attempt_id, status, stage, "
                        + "accepted_at, created_at, updated_at, run_epoch, row_version) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?)",
                attemptId, turnId, 1, snapshotId, requestId, null, "ACCEPTED", "QUEUED", now, now, now, 0, 1);

        Map<String, Object> acceptedExtra = new LinkedHashMap<>();
        acceptedExtra.put("turnId", turnId);
        acceptedExtra.put("sessionId", sessionId);
        acceptedExtra.put("status", "ACCEPTED");
        events.append(attemptId, "attempt.accepted", acceptedExtra);

        db.update("UPDATE qa_turn SET current_attempt_id = ?, attempt_count = 1, updated_at = ? WHERE id = ?",
                attemptId, now, turnId);

        String title = QaConstants.str(s, "title");
        String titleSource = QaConstants.str(s, "title_source");
        if ("AUTO".equals(titleSource) && turnCount == 0) {
            title = QaConstants.newTitle(question);
        }
        db.update("UPDATE qa_session SET title = ?, title_source = ?, turn_count = ?, active_attempt_id = ?, updated_at = ?, "
                        + "row_version = row_version + 1 WHERE id = ?",
                title, titleSource, turnCount + 1, attemptId, now, sessionId);

        Map<String, Object> turnRow = db.one("SELECT * FROM qa_turn WHERE id = ?", turnId);
        Map<String, Object> attemptRow = db.one("SELECT * FROM qa_attempt WHERE id = ?", attemptId);
        return new AskOutcome(views.accepted(attemptRow, turnRow), attemptId);
    }

    private List<Map<String, Object>> captureRows(String courseId, List<String> kbIds) {
        if (kbIds == null || kbIds.isEmpty()) return List.of();
        StringBuilder in = new StringBuilder();
        List<Object> args = new ArrayList<>();
        args.add(courseId);
        args.addAll(kbIds);
        for (int i = 0; i < kbIds.size(); i++) {
            if (i > 0) in.append(',');
            in.append('?');
        }
        String sql = "SELECT m.id AS material_id, m.title AS material_title, m.kb_id, v.id AS version_id, v.version_no, "
                + "v.file_type, v.sha256 AS content_hash, v.index_build_id, v.embedding_space_id "
                + "FROM material m JOIN material_version v ON v.id = m.effective_version_id "
                + "WHERE m.course_id = ? AND m.kb_id IN (" + in + ") AND m.status = 'PUBLISHED' AND m.deleted_at IS NULL "
                + "AND v.status = 'PUBLISHED' AND v.deleted_at IS NULL "
                + "AND v.embedding_space_id IS NOT NULL AND v.index_build_id IS NOT NULL "
                + "ORDER BY m.id ASC, v.id ASC";
        return db.list(sql, args.toArray());
    }

    private String validateQuestion(Map<String, Object> body) {
        Object raw = body == null ? null : body.get("question");
        if (raw == null) throw Validate.fail("question", "REQUIRED", "question 为必填项。");
        if (!(raw instanceof String s)) throw Validate.fail("question", "INVALID", "question 必须为字符串。");
        return Validate.textValue(s.strip(), "question", 1, 1000, true, true);
    }

    // ================================================================== G11 retry

    public Map<String, Object> retry(String turnId, Map<String, Object> body) {
        QaAccess.TurnCtx pre = access.requireTurnForRetry(turnId);
        String previousAttemptId = Validate.uuid(body == null ? null : body.get("previousAttemptId"), "previousAttemptId");
        rateLimiter.acquire("QA_GENERATE", pre.actor().userId(), 10, 60);
        String requestId = RequestContext.requireRequestId();

        RetryOutcome outcome = tx.execute(status -> retryInTx(turnId, previousAttemptId, requestId));
        if (outcome == null) throw ApiException.internal();
        worker.dispatch(outcome.attemptId());
        return outcome.accepted();
    }

    private record RetryOutcome(Map<String, Object> accepted, String attemptId) {}

    private RetryOutcome retryInTx(String turnId, String previousAttemptId, String requestId) {
        QaAccess.TurnCtx pre = access.requireTurnForRetry(turnId);
        Map<String, Object> s = db.one("SELECT * FROM qa_session WHERE id = ? FOR UPDATE", QaConstants.str(pre.session(), "id"));
        QaAccess.SessionCtx ctx = access.validateSession(s, "RESOURCE_NOT_FOUND");
        Map<String, Object> t = db.one("SELECT * FROM qa_turn WHERE id = ? FOR UPDATE", turnId);
        if (t == null) throw QaAccess.notFound("RESOURCE_NOT_FOUND");
        String sessionId = QaConstants.str(s, "id");
        String courseId = QaConstants.str(s, "course_id");

        Map<String, Object> active = db.one("SELECT a.* FROM qa_attempt a JOIN qa_turn t ON t.id = a.turn_id "
                + "WHERE t.session_id = ? AND a.status IN ('ACCEPTED','RETRIEVING','GENERATING') "
                + "ORDER BY a.accepted_at DESC LIMIT 1", sessionId);
        if (active != null) throw qaBusy(active);

        if (!previousAttemptId.equals(QaConstants.str(t, "current_attempt_id"))) {
            throw ApiException.conflict("ATTEMPT_STATE_CONFLICT", "只能重试该轮次当前最新的尝试。");
        }
        Map<String, Object> prev = db.one("SELECT * FROM qa_attempt WHERE id = ? FOR UPDATE", previousAttemptId);
        if (prev == null || !turnId.equals(QaConstants.str(prev, "turn_id"))) {
            throw ApiException.conflict("ATTEMPT_STATE_CONFLICT", "只能重试该轮次当前最新的尝试。");
        }
        String prevStatus = QaConstants.str(prev, "status");
        if (!QaConstants.FAILED.equals(prevStatus) && !QaConstants.STOPPED.equals(prevStatus)) {
            throw ApiException.conflict("QA_NOT_RETRYABLE", "当前回答状态不可重试；已完成的回答请重新提问。");
        }
        String snapshotId = QaConstants.str(prev, "snapshot_id");
        QaState.SnapshotHealth health = state.snapshotHealth(snapshotId, courseId);
        if (!health.valid() || state.visibility(prev).hidden()) {
            throw ApiException.conflict("RETRY_SNAPSHOT_INVALID", "原作答快照已失效，无法重试；请重新提问。");
        }

        String now = Times.now();
        String attemptId = Ids.newId();
        int attemptNo = QaConstants.integer(prev, "attempt_no", 1) + 1;
        db.insert("INSERT INTO qa_attempt (id, turn_id, attempt_no, snapshot_id, request_id, retry_of_attempt_id, status, stage, "
                        + "accepted_at, created_at, updated_at, run_epoch, row_version) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?)",
                attemptId, turnId, attemptNo, snapshotId, requestId, previousAttemptId, "ACCEPTED", "QUEUED",
                now, now, now, 0, 1);

        Map<String, Object> acceptedExtra = new LinkedHashMap<>();
        acceptedExtra.put("turnId", turnId);
        acceptedExtra.put("sessionId", sessionId);
        acceptedExtra.put("status", "ACCEPTED");
        events.append(attemptId, "attempt.accepted", acceptedExtra);

        db.update("UPDATE qa_turn SET current_attempt_id = ?, attempt_count = attempt_count + 1, updated_at = ? WHERE id = ?",
                attemptId, now, turnId);
        db.update("UPDATE qa_session SET active_attempt_id = ?, updated_at = ?, row_version = row_version + 1 WHERE id = ?",
                attemptId, now, sessionId);

        Map<String, Object> turnRow = db.one("SELECT * FROM qa_turn WHERE id = ?", turnId);
        Map<String, Object> attemptRow = db.one("SELECT * FROM qa_attempt WHERE id = ?", attemptId);
        return new RetryOutcome(views.accepted(attemptRow, turnRow), attemptId);
    }

    // ================================================================== helpers

    private ApiException qaBusy(Map<String, Object> active) {
        Map<String, Object> details = new LinkedHashMap<>();
        String activeId = QaConstants.str(active, "id");
        details.put("activeTurnId", QaConstants.str(active, "turn_id"));
        details.put("activeAttemptId", activeId);
        details.put("streamUrl", QaConstants.streamUrl(activeId));
        return new ApiException(HttpStatus.CONFLICT, "QA_BUSY",
                "当前会话已有正在生成的回答，请等待完成或先停止。", details, true, 1);
    }
}
