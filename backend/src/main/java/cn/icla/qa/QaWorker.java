package cn.icla.qa;

import cn.icla.ai.CitationValidator;
import cn.icla.ai.StudyEngine;
import cn.icla.ai.StudyModels;
import cn.icla.common.Db;
import cn.icla.common.Ids;
import cn.icla.common.Json;
import cn.icla.common.Times;
import cn.icla.config.IclaProperties;
import cn.icla.search.RetrievalPort;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import java.lang.reflect.Method;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * In-process QA worker, watchdog and startup recovery.
 *
 * <p>Every write locks the session row and then the attempt row ({@code FOR UPDATE}), re-checks
 * ownership/access/source/time, and only then appends events or state changes. G10 stop, G6
 * delete, the worker and the watchdog therefore serialise on the same locks: a single terminal
 * event wins and late deltas cannot be written after a terminal state. The DB event log is the
 * sole source for SSE replay; no in-memory stream state is required.</p>
 */
@Component
public class QaWorker {
    private static final Logger log = LoggerFactory.getLogger(QaWorker.class);

    private final Db db;
    private final TransactionTemplate tx;
    private final QaAccess access;
    private final QaState state;
    private final QaViews views;
    private final QaEvents events;
    private final RetrievalPort retrievalPort;
    private final StudyEngine engine;
    private final CitationValidator validator;
    private final IclaProperties props;
    private final ExecutorService executor;
    private final Set<String> inFlight = ConcurrentHashMap.newKeySet();

    public QaWorker(Db db, TransactionTemplate tx, QaAccess access, QaState state, QaViews views,
                    QaEvents events, RetrievalPort retrievalPort, StudyEngine engine,
                    CitationValidator validator, IclaProperties props) {
        this.db = db;
        this.tx = tx;
        this.access = access;
        this.state = state;
        this.views = views;
        this.events = events;
        this.retrievalPort = retrievalPort;
        this.engine = engine;
        this.validator = validator;
        this.props = props;
        AtomicInteger counter = new AtomicInteger();
        this.executor = Executors.newFixedThreadPool(4, r -> {
            Thread t = new Thread(r, "qa-worker-" + counter.incrementAndGet());
            t.setDaemon(true);
            return t;
        });
    }

    @PreDestroy
    public void shutdown() {
        executor.shutdownNow();
        try {
            executor.awaitTermination(2, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    public boolean isRunning(String attemptId) {
        return inFlight.contains(attemptId);
    }

    // ------------------------------------------------------------------ dispatch

    /** Called only after the accepting transaction has committed. */
    public void dispatch(String attemptId) {
        if (attemptId == null || !inFlight.add(attemptId)) return;
        try {
            executor.submit(() -> {
                try {
                    runAttempt(attemptId);
                } catch (Throwable t) {
                    log.warn("QA worker task crashed attemptId={} type={}", attemptId, t.getClass().getSimpleName());
                    try {
                        failWithCode(attemptId, "INTERNAL_ERROR", "RETRIEVING");
                    } catch (Throwable ignored) {
                        // Watchdog will reconcile an attempt that is still active.
                    }
                } finally {
                    inFlight.remove(attemptId);
                }
            });
        } catch (RejectedExecutionException e) {
            inFlight.remove(attemptId);
            log.warn("QA worker rejected task attemptId={}", attemptId);
        }
    }

    @EventListener(ApplicationReadyEvent.class)
    public void recoverOnStartup() {
        try {
            List<Map<String, Object>> active = db.list(
                    "SELECT * FROM qa_attempt WHERE status IN ('ACCEPTED','RETRIEVING','GENERATING') ORDER BY accepted_at ASC");
            for (Map<String, Object> a : active) {
                String id = QaConstants.str(a, "id");
                if ("ACCEPTED".equals(QaConstants.str(a, "status"))) {
                    dispatch(id);
                } else {
                    // An interrupted in-flight attempt cannot be safely resumed mid-stream: fail it
                    // with INTERNAL_ERROR (retryable) after the gate re-validates access/source/time.
                    failWithCode(id, "INTERNAL_ERROR", QaConstants.str(a, "stage"));
                }
            }
        } catch (Exception e) {
            log.warn("QA startup recovery failed: {}", e.getClass().getSimpleName());
        }
    }

    /** Every second: stop attempts whose access/source vanished or whose time budget expired. */
    @Scheduled(fixedDelay = 1000, initialDelay = 1500)
    public void watchdogSweep() {
        List<Map<String, Object>> rows;
        try {
            rows = db.list("SELECT * FROM qa_attempt WHERE status IN ('ACCEPTED','RETRIEVING','GENERATING') ORDER BY accepted_at ASC LIMIT 200");
        } catch (Exception e) {
            return;
        }
        for (Map<String, Object> row : rows) {
            String id = QaConstants.str(row, "id");
            try {
                boolean running = inFlight.contains(id);
                Instant accepted = Times.parse(QaConstants.str(row, "accepted_at"));
                boolean stale = accepted != null && accepted.plusSeconds(3).isBefore(Instant.now());
                if (!running && stale) {
                    if ("ACCEPTED".equals(QaConstants.str(row, "status"))) {
                        dispatch(id);
                        continue;
                    }
                    // The worker died while this attempt was still active -> INTERNAL_ERROR.
                    failWithCode(id, "INTERNAL_ERROR", QaConstants.str(row, "stage"));
                    continue;
                }
                watchdogCheck(id);
            } catch (Exception e) {
                log.debug("QA watchdog skipped attemptId={} type={}", id, e.getClass().getSimpleName());
            }
        }
    }

    private void watchdogCheck(String attemptId) {
        tx.execute(status -> {
            gate(attemptId);
            return null;
        });
    }

    // ------------------------------------------------------------------ gate & terminal helpers

    private static final class Gate {
        final Map<String, Object> attempt;
        final Map<String, Object> session;

        Gate(Map<String, Object> attempt, Map<String, Object> session) {
            this.attempt = attempt;
            this.session = session;
        }
    }

    private static IllegalStateException rollbackMarker(String message) {
        return new IllegalStateException(message);
    }

    /**
     * Must be called inside a transaction. Locks the session and then the attempt; returns null
     * when the worker must stop writing because the attempt is no longer active or a terminal
     * transition (access/source/timeout/integrity) has just been written.
     */
    private Gate gate(String attemptId) {
        Map<String, Object> pair = db.one(
                "SELECT t.session_id FROM qa_attempt a JOIN qa_turn t ON t.id = a.turn_id WHERE a.id = ?", attemptId);
        if (pair == null) return null;
        String sessionId = QaConstants.str(pair, "session_id");
        Map<String, Object> session = db.one("SELECT * FROM qa_session WHERE id = ? FOR UPDATE", sessionId);
        Map<String, Object> attempt = db.one("SELECT * FROM qa_attempt WHERE id = ? FOR UPDATE", attemptId);
        if (attempt == null) return null;
        if (!QaConstants.isActiveStatus(QaConstants.str(attempt, "status"))) return null;

        // Session deleted or missing: silent stop, no business terminal event (G6 / cleanup).
        if (session == null || !"ACTIVE".equals(QaConstants.str(session, "status"))) {
            silentStop(attempt);
            return null;
        }

        String userId = QaConstants.str(session, "user_id");
        String courseId = QaConstants.str(session, "course_id");
        Map<String, Object> user = db.one("SELECT id, status FROM app_user WHERE id = ?", userId);
        Map<String, Object> course = db.one("SELECT * FROM course WHERE id = ?", courseId);
        Map<String, Object> member = db.one(
                "SELECT id FROM course_member WHERE course_id = ? AND user_id = ? AND status = 'ACTIVE'", courseId, userId);
        boolean accessOk = user != null && "ACTIVE".equals(QaConstants.str(user, "status"))
                && course != null && "ACTIVE".equals(QaConstants.str(course, "status")) && member != null;
        if (!accessOk) {
            stopAttempt(attempt, session, QaConstants.ACCESS_REVOKED, true);
            return null;
        }

        QaState.Visibility vis = state.visibility(attempt);
        if (vis.hidden()) {
            stopAttempt(attempt, session, vis.hiddenReason(), false);
            return null;
        }
        QaState.SnapshotHealth health = state.snapshotHealth(QaConstants.str(attempt, "snapshot_id"), courseId);
        if (health.hiddenReason() != null) {
            stopAttempt(attempt, session, health.hiddenReason(), false);
            return null;
        }
        if (!health.integrityOk()) {
            failAttempt(attempt, session, "INDEX_INCONSISTENT", QaConstants.str(attempt, "stage"));
            return null;
        }
        if (budgetExceeded(attempt)) {
            failAttempt(attempt, session, "TIMEOUT", QaConstants.str(attempt, "stage"));
            return null;
        }
        return new Gate(attempt, session);
    }

    private void silentStop(Map<String, Object> attempt) {
        String now = Times.now();
        db.update("UPDATE qa_attempt SET status = 'STOPPED', stop_reason = 'ACCESS_REVOKED', answer_markdown = NULL, "
                        + "draft_markdown = NULL, completed_at = ?, updated_at = ?, row_version = row_version + 1 "
                        + "WHERE id = ? AND status IN ('ACCEPTED','RETRIEVING','GENERATING')",
                now, now, QaConstants.str(attempt, "id"));
    }

    private void clearActivePointer(Map<String, Object> session, String attemptId, String now) {
        String sessionId = QaConstants.str(session, "id");
        if (sessionId == null) return;
        if (attemptId.equals(QaConstants.str(session, "active_attempt_id"))) {
            db.update("UPDATE qa_session SET active_attempt_id = NULL, updated_at = ?, row_version = row_version + 1 WHERE id = ?",
                    now, sessionId);
        } else {
            db.update("UPDATE qa_session SET updated_at = ?, row_version = row_version + 1 WHERE id = ?", now, sessionId);
        }
    }

    private void stopAttempt(Map<String, Object> attempt, Map<String, Object> session, String reason, boolean accessRevoked) {
        String attemptId = QaConstants.str(attempt, "id");
        String now = Times.now();
        db.update("UPDATE qa_attempt SET status = 'STOPPED', stop_reason = ?, answer_markdown = NULL, draft_markdown = NULL, "
                        + "completed_at = ?, updated_at = ?, row_version = row_version + 1 "
                        + "WHERE id = ? AND status IN ('ACCEPTED','RETRIEVING','GENERATING')",
                reason, now, now, attemptId);
        clearActivePointer(session, attemptId, now);
        Map<String, Object> payloadAttempt;
        if (accessRevoked) {
            // Minimal, content-free terminal view (the client must clear its local state).
            payloadAttempt = new LinkedHashMap<>();
            payloadAttempt.put("id", attemptId);
            payloadAttempt.put("sessionId", QaConstants.str(session, "id"));
            payloadAttempt.put("turnId", QaConstants.str(attempt, "turn_id"));
            payloadAttempt.put("attemptNo", QaConstants.integer(attempt, "attempt_no", 0));
            payloadAttempt.put("status", "STOPPED");
            payloadAttempt.put("stopReason", QaConstants.ACCESS_REVOKED);
        } else {
            Map<String, Object> fresh = db.one("SELECT * FROM qa_attempt WHERE id = ?", attemptId);
            payloadAttempt = views.attemptDetail(fresh);
        }
        Map<String, Object> extra = new LinkedHashMap<>();
        extra.put("attempt", payloadAttempt);
        events.append(attemptId, "attempt.stopped", extra);
    }

    private void failAttempt(Map<String, Object> attempt, Map<String, Object> session, String code, String failureStage) {
        String attemptId = QaConstants.str(attempt, "id");
        String now = Times.now();
        String currentStage = QaConstants.str(attempt, "stage");
        String stage = currentStage == null ? "QUEUED" : currentStage;
        if ("VERIFYING".equals(failureStage)) stage = "VERIFYING";
        String fStage = failureStage == null || failureStage.isBlank() ? currentStage : failureStage;
        db.update("UPDATE qa_attempt SET status = 'FAILED', stage = ?, failure_code = ?, failure_stage = ?, "
                        + "answer_markdown = NULL, draft_markdown = NULL, stop_reason = NULL, result_type = NULL, "
                        + "completed_at = ?, updated_at = ?, row_version = row_version + 1 "
                        + "WHERE id = ? AND status IN ('ACCEPTED','RETRIEVING','GENERATING')",
                stage, code, fStage, now, now, attemptId);
        clearActivePointer(session, attemptId, now);
        Map<String, Object> fresh = db.one("SELECT * FROM qa_attempt WHERE id = ?", attemptId);
        Map<String, Object> extra = new LinkedHashMap<>();
        extra.put("attempt", views.attemptDetail(fresh));
        events.append(attemptId, "attempt.failed", extra);
    }

    private boolean budgetExceeded(Map<String, Object> attempt) {
        int budget = props.ai == null || props.ai.totalBudgetSeconds <= 0 ? 60 : props.ai.totalBudgetSeconds;
        Instant accepted = Times.parse(QaConstants.str(attempt, "accepted_at"));
        return accepted != null && Instant.now().isAfter(accepted.plusSeconds(budget));
    }

    // ------------------------------------------------------------------ steps

    private boolean startRetrieving(String attemptId) {
        Boolean ok = tx.execute(status -> {
            Gate g = gate(attemptId);
            if (g == null) return false;
            if (!"ACCEPTED".equals(QaConstants.str(g.attempt, "status"))) return false;
            String now = Times.now();
            db.update("UPDATE qa_attempt SET status = 'RETRIEVING', stage = 'RETRIEVING', started_at = ?, updated_at = ?, "
                    + "run_epoch = run_epoch + 1, row_version = row_version + 1 WHERE id = ?", now, now, attemptId);
            Map<String, Object> extra = new LinkedHashMap<>();
            extra.put("stage", "RETRIEVING");
            events.append(attemptId, "stage.changed", extra);
            return true;
        });
        return Boolean.TRUE.equals(ok);
    }

    private boolean beginGenerating(String attemptId) {
        Boolean ok = tx.execute(status -> {
            Gate g = gate(attemptId);
            if (g == null || !"RETRIEVING".equals(QaConstants.str(g.attempt, "status"))) return false;
            String now = Times.now();
            db.update("UPDATE qa_attempt SET status = 'GENERATING', stage = 'GENERATING', updated_at = ?, "
                    + "row_version = row_version + 1 WHERE id = ?", now, attemptId);
            Map<String, Object> extra = new LinkedHashMap<>();
            extra.put("stage", "GENERATING");
            events.append(attemptId, "stage.changed", extra);
            return true;
        });
        return Boolean.TRUE.equals(ok);
    }

    private boolean emitProvisional(String attemptId, List<Map<String, Object>> sources) {
        Boolean ok = tx.execute(status -> {
            Gate g = gate(attemptId);
            if (g == null || !"GENERATING".equals(QaConstants.str(g.attempt, "status"))) return false;
            Map<String, Object> extra = new LinkedHashMap<>();
            extra.put("sources", sources);
            events.append(attemptId, "sources.provisional", extra);
            return true;
        });
        return Boolean.TRUE.equals(ok);
    }

    private boolean writeDelta(String attemptId, String text) {
        Boolean ok = tx.execute(status -> {
            Gate g = gate(attemptId);
            if (g == null || !"GENERATING".equals(QaConstants.str(g.attempt, "status"))) return false;
            String now = Times.now();
            String draft = QaConstants.str(g.attempt, "draft_markdown");
            String newDraft = (draft == null ? "" : draft) + text;
            if (QaConstants.str(g.attempt, "first_token_at") == null) {
                db.update("UPDATE qa_attempt SET draft_markdown = ?, first_token_at = ?, updated_at = ?, "
                        + "row_version = row_version + 1 WHERE id = ?", newDraft, now, now, attemptId);
            } else {
                db.update("UPDATE qa_attempt SET draft_markdown = ?, updated_at = ?, row_version = row_version + 1 WHERE id = ?",
                        newDraft, now, attemptId);
            }
            Map<String, Object> extra = new LinkedHashMap<>();
            extra.put("text", text);
            events.append(attemptId, "answer.delta", extra);
            return true;
        });
        return Boolean.TRUE.equals(ok);
    }

    private boolean beginVerifying(String attemptId) {
        Boolean ok = tx.execute(status -> {
            Gate g = gate(attemptId);
            if (g == null || !"GENERATING".equals(QaConstants.str(g.attempt, "status"))) return false;
            String now = Times.now();
            db.update("UPDATE qa_attempt SET stage = 'VERIFYING', updated_at = ?, row_version = row_version + 1 WHERE id = ?",
                    now, attemptId);
            Map<String, Object> extra = new LinkedHashMap<>();
            extra.put("stage", "VERIFYING");
            events.append(attemptId, "stage.changed", extra);
            return true;
        });
        return Boolean.TRUE.equals(ok);
    }

    private boolean complete(String attemptId, StudyModels.EngineAnswer answer, RecordDraft record) {
        Boolean ok = tx.execute(status -> {
            Gate g = gate(attemptId);
            if (g == null || !"GENERATING".equals(QaConstants.str(g.attempt, "status"))) return false;
            String now = Times.now();
            db.update("UPDATE qa_attempt SET status = 'COMPLETED', stage = 'DONE', result_type = ?, answer_markdown = ?, "
                            + "draft_markdown = NULL, missing_points_json = ?, clarification = ?, stop_reason = NULL, "
                            + "failure_code = NULL, failure_stage = NULL, completed_at = ?, updated_at = ?, "
                            + "row_version = row_version + 1 WHERE id = ?",
                    answer.resultType().name(), answer.markdown(), Json.write(answer.missingPoints()),
                    answer.clarification(), now, now, attemptId);

            for (StudyModels.CitationDraft c : answer.citations()) {
                StudyModels.Evidence e = c.evidence();
                db.insert("INSERT INTO qa_citation (id, attempt_id, ref_no, chunk_id, version_id, material_id, "
                                + "material_title_snapshot, version_no_snapshot, file_type_snapshot, locator_json, locator_label, "
                                + "quote_text, quote_truncated, created_at) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
                        Ids.newId(), attemptId, c.refNo(), e.chunkId(), e.versionId(), e.materialId(), e.materialTitle(),
                        e.versionNo(), e.fileType(), Json.write(e.locator()), e.locatorLabel(), c.quoteText(),
                        c.truncated() ? 1 : 0, now);
            }
            insertRetrievalRecord(attemptId, answer, record, now);
            clearActivePointer(g.session, attemptId, now);
            Map<String, Object> fresh = db.one("SELECT * FROM qa_attempt WHERE id = ?", attemptId);
            Map<String, Object> extra = new LinkedHashMap<>();
            extra.put("attempt", views.attemptDetail(fresh));
            events.append(attemptId, "attempt.completed", extra);
            return true;
        });
        return Boolean.TRUE.equals(ok);
    }

    private boolean failWithCode(String attemptId, String code, String failureStage) {
        Boolean ok = tx.execute(status -> {
            Gate g = gate(attemptId);
            if (g == null) return false;
            failAttempt(g.attempt, g.session, code, failureStage);
            return true;
        });
        return Boolean.TRUE.equals(ok);
    }

    // ------------------------------------------------------------------ run

    private void runAttempt(String attemptId) {
        long t0 = System.currentTimeMillis();
        String stage = "RETRIEVING";
        try {
            if (!startRetrieving(attemptId)) return;
            Map<String, Object> attempt = db.one("SELECT * FROM qa_attempt WHERE id = ?", attemptId);
            if (attempt == null) return;
            Map<String, Object> turn = db.one("SELECT * FROM qa_turn WHERE id = ?", QaConstants.str(attempt, "turn_id"));
            Map<String, Object> session = turn == null ? null
                    : db.one("SELECT * FROM qa_session WHERE id = ?", QaConstants.str(turn, "session_id"));
            if (turn == null || session == null) {
                failWithCode(attemptId, "INTERNAL_ERROR", "RETRIEVING");
                return;
            }
            String question = QaConstants.str(turn, "question");
            String snapshotId = QaConstants.str(attempt, "snapshot_id");
            String courseId = QaConstants.str(session, "course_id");
            String sessionId = QaConstants.str(session, "id");
            int turnNo = QaConstants.integer(turn, "turn_no", 0);

            List<Map<String, Object>> snapItems = db.list(
                    "SELECT * FROM qa_snapshot_version WHERE snapshot_id = ? ORDER BY material_id, version_id", snapshotId);
            List<String> allowed = new ArrayList<>();
            Map<String, Map<String, Object>> snapByVersion = new LinkedHashMap<>();
            for (Map<String, Object> item : snapItems) {
                String vid = QaConstants.str(item, "version_id");
                if (vid != null) {
                    allowed.add(vid);
                    snapByVersion.put(vid, item);
                }
            }
            if (allowed.isEmpty()) {
                failWithCode(attemptId, "INDEX_INCONSISTENT", "RETRIEVING");
                return;
            }

            List<String> priorQuestions = recentVisibleQuestions(sessionId, turnNo);
            StudyModels.StudyPlan plan = engine.plan(question, priorQuestions, props.retrieval.maxSubqueries);

            if (budgetExceeded(attempt)) {
                failWithCode(attemptId, "TIMEOUT", "RETRIEVING");
                return;
            }
            long tRetrieval0 = System.currentTimeMillis();
            RetrievalPort.RetrievalOutcome outcome;
            try {
                outcome = retrievalPort.retrieveForQa(new ArrayList<>(allowed), new ArrayList<>(plan.queries()));
            } catch (RuntimeException e) {
                failWithCode(attemptId, retrievalFailureCode(e), "RETRIEVING");
                return;
            }
            long tRetrieval1 = System.currentTimeMillis();
            if (outcome == null) {
                failWithCode(attemptId, "RETRIEVAL_SERVICE_UNAVAILABLE", "RETRIEVING");
                return;
            }
            List<String> degraded = outcome.degradedModes() == null ? List.of() : outcome.degradedModes();
            if (outcome.degraded()) {
                boolean allowedDegrade = props.retrieval.qaKeywordOnlyDegradationEnabled
                        && !degraded.isEmpty() && degraded.stream().allMatch("VECTOR_UNAVAILABLE"::equals);
                if (!allowedDegrade) {
                    failWithCode(attemptId, "RETRIEVAL_SERVICE_UNAVAILABLE", "RETRIEVING");
                    return;
                }
            }

            List<RetrievalPort.RetrievedChunk> chunks = outcome.evidence() == null ? List.of() : outcome.evidence();
            List<StudyModels.Evidence> evidence = new ArrayList<>();
            Set<String> seenChunks = new HashSet<>();
            for (RetrievalPort.RetrievedChunk chunk : chunks) {
                StudyModels.Evidence e = enrich(chunk, snapByVersion, courseId);
                if (e == null) {
                    failWithCode(attemptId, "INDEX_INCONSISTENT", "RETRIEVING");
                    return;
                }
                if (seenChunks.add(e.chunkId())) evidence.add(e);
            }

            long tAnalysis0 = System.currentTimeMillis();
            StudyModels.EngineAnswer answer;
            try {
                answer = engine.answer(question, evidence, plan);
            } catch (RuntimeException e) {
                failWithCode(attemptId, "INTERNAL_ERROR", "RETRIEVING");
                return;
            }
            long tAnalysis1 = System.currentTimeMillis();
            StudyModels.ValidationResult validation = validator.validate(answer, evidence);
            if (validation == null || !validation.passed()) {
                log.warn("Citation validation failed attemptId={} errors={}",
                        attemptId, validation == null ? "null" : validation.errors());
                failWithCode(attemptId, "CITATION_VALIDATION_FAILED", "VERIFYING");
                return;
            }
            long tVerification1 = System.currentTimeMillis();

            RecordDraft record = new RecordDraft();
            record.plan = planMap(plan);
            record.candidates = outcome.candidates() == null ? List.of() : outcome.candidates();
            record.evidence = evidence;
            record.answer = answer;
            record.validation = validation.summary();
            record.degradedModes = degraded;
            record.timings.put("retrievalMs", tRetrieval1 - tRetrieval0);
            record.timings.put("analysisMs", tAnalysis1 - tAnalysis0);
            record.timings.put("verificationMs", tVerification1 - tAnalysis1);
            record.t0 = t0;

            if (!beginGenerating(attemptId)) return;
            stage = "GENERATING";

            if (!answer.citations().isEmpty()) {
                List<Map<String, Object>> sources = new ArrayList<>();
                for (StudyModels.CitationDraft c : answer.citations()) {
                    StudyModels.Evidence e = c.evidence();
                    Map<String, Object> s = new LinkedHashMap<>();
                    s.put("refNo", c.refNo());
                    s.put("title", e.materialTitle());
                    s.put("versionNo", e.versionNo());
                    s.put("locatorLabel", e.locatorLabel());
                    sources.add(s);
                }
                if (!emitProvisional(attemptId, sources)) return;
            }

            List<String> pieces = chunkMarkdown(answer.markdown(), streamChunkChars());
            int delay = props.ai == null ? 30 : Math.max(0, Math.min(50, props.ai.streamDelayMs));
            for (int i = 0; i < pieces.size(); i++) {
                if (!writeDelta(attemptId, pieces.get(i))) return;
                if (i < pieces.size() - 1 && delay > 0) {
                    try {
                        Thread.sleep(delay);
                    } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                        return;
                    }
                }
            }

            if (!beginVerifying(attemptId)) return;
            stage = "VERIFYING";
            long nowMs = System.currentTimeMillis();
            record.timings.put("generationMs", nowMs - tVerification1);
            record.timings.put("totalMs", nowMs - t0);
            complete(attemptId, answer, record);
        } catch (Throwable t) {
            log.warn("QA worker failed attemptId={} type={}", attemptId, t.getClass().getSimpleName());
            try {
                failWithCode(attemptId, "INTERNAL_ERROR", "RETRIEVING".equals(stage) ? "RETRIEVING" : stage);
            } catch (Throwable ignored) {
                // Watchdog reconciles.
            }
        }
    }

    private List<String> recentVisibleQuestions(String sessionId, int currentTurnNo) {
        List<String> out = new ArrayList<>();
        List<Map<String, Object>> turns = db.list(
                "SELECT * FROM qa_turn WHERE session_id = ? AND turn_no < ? ORDER BY turn_no DESC LIMIT 20",
                sessionId, currentTurnNo);
        for (Map<String, Object> t : turns) {
            String currentAttemptId = QaConstants.str(t, "current_attempt_id");
            if (currentAttemptId == null) continue;
            Map<String, Object> a = db.one("SELECT * FROM qa_attempt WHERE id = ?", currentAttemptId);
            if (a == null || !"COMPLETED".equals(QaConstants.str(a, "status"))) continue;
            if (state.visibility(a).hidden()) continue;
            out.add(QaConstants.str(t, "question"));
            if (out.size() >= 2) break;
        }
        return out;
    }

    private Map<String, Object> planMap(StudyModels.StudyPlan plan) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("mode", plan.mode());
        m.put("queries", plan.queries());
        m.put("historyUsed", plan.historyUsed());
        return m;
    }

    // ------------------------------------------------------------------ evidence integrity / enrichment

    private StudyModels.Evidence enrich(RetrievalPort.RetrievedChunk chunk,
                                        Map<String, Map<String, Object>> snapByVersion, String courseId) {
        if (chunk == null || chunk.chunkId() == null || chunk.versionId() == null) return null;
        Map<String, Object> item = snapByVersion.get(chunk.versionId());
        if (item == null) return null;
        Map<String, Object> row = db.one("SELECT * FROM version_chunk WHERE id = ?", chunk.chunkId());
        if (row == null) return null;
        if (!chunk.versionId().equals(QaConstants.str(row, "version_id"))) return null;
        if (!QaConstants.str(item, "index_build_id").equals(QaConstants.str(row, "index_build_id"))) return null;
        if (!QaConstants.str(item, "embedding_space_id").equals(QaConstants.str(row, "embedding_space_id"))) return null;
        if (!QaConstants.str(item, "material_id").equals(chunk.materialId())) return null;
        if (QaConstants.integer(item, "version_no", -1) != chunk.versionNo()) return null;
        if (chunk.text() == null || !chunk.text().equals(QaConstants.str(row, "text"))) return null;

        Map<String, Object> material = db.one("SELECT id, status, deleted_at, course_id FROM material WHERE id = ?",
                QaConstants.str(item, "material_id"));
        if (material == null || QaConstants.str(material, "deleted_at") != null
                || !"PUBLISHED".equals(QaConstants.str(material, "status"))
                || (courseId != null && !courseId.equals(QaConstants.str(material, "course_id")))) {
            return null;
        }
        String kbName = null;
        String kbId = QaConstants.str(item, "kb_id");
        if (kbId != null) {
            Map<String, Object> kb = db.one("SELECT name FROM knowledge_base WHERE id = ?", kbId);
            if (kb != null) kbName = QaConstants.str(kb, "name");
        }
        return new StudyModels.Evidence(
                QaConstants.str(row, "id"), chunk.versionId(),
                QaConstants.str(item, "material_id"), QaConstants.str(item, "material_title"),
                QaConstants.integer(item, "version_no", 1), QaConstants.str(item, "file_type"),
                kbId, kbName, QaConstants.integer(row, "chunk_no", 0), QaConstants.str(row, "text"),
                locatorFromRow(row), QaConstants.str(row, "locator_label"), chunk.score());
    }

    private static Map<String, Object> locatorFromRow(Map<String, Object> row) {
        Map<String, Object> loc = new LinkedHashMap<>();
        String type = QaConstants.str(row, "locator_type");
        if (type == null) return loc;
        loc.put("type", type);
        switch (type) {
            case "PDF" -> {
                putIfNotNull(loc, "pageStart", row.get("page_start"));
                putIfNotNull(loc, "pageEnd", row.get("page_end"));
            }
            case "DOCX" -> {
                putIfNotNull(loc, "paragraphStart", row.get("paragraph_start"));
                putIfNotNull(loc, "paragraphEnd", row.get("paragraph_end"));
                List<String> hp = QaConstants.stringList(QaConstants.str(row, "heading_path"));
                if (!hp.isEmpty()) loc.put("headingPath", hp);
            }
            case "PPTX" -> {
                putIfNotNull(loc, "slideStart", row.get("slide_start"));
                putIfNotNull(loc, "slideEnd", row.get("slide_end"));
                List<String> hp = QaConstants.stringList(QaConstants.str(row, "heading_path"));
                if (!hp.isEmpty()) loc.put("headingPath", hp);
            }
            case "TXT", "MARKDOWN" -> {
                putIfNotNull(loc, "lineStart", row.get("line_start"));
                putIfNotNull(loc, "lineEnd", row.get("line_end"));
                if ("MARKDOWN".equals(type)) {
                    List<String> hp = QaConstants.stringList(QaConstants.str(row, "heading_path"));
                    if (!hp.isEmpty()) loc.put("headingPath", hp);
                }
            }
            default -> {
            }
        }
        return loc;
    }

    private static void putIfNotNull(Map<String, Object> map, String key, Object value) {
        if (value != null) map.put(key, value);
    }

    private String retrievalFailureCode(RuntimeException e) {
        String reason = null;
        try {
            Method m = e.getClass().getMethod("reason");
            Object r = m.invoke(e);
            if (r != null) reason = r.toString();
        } catch (Throwable ignored) {
            // Port adapters may throw other runtime exceptions; classify as retrieval unavailable.
        }
        if (reason == null && e instanceof cn.icla.common.ApiException ae) reason = ae.code();
        return "INDEX_INCONSISTENT".equals(reason) ? "INDEX_INCONSISTENT" : "RETRIEVAL_SERVICE_UNAVAILABLE";
    }

    // ------------------------------------------------------------------ markdown chunking

    public int streamChunkChars() {
        int configured = props.ai == null ? 22 : props.ai.streamChunkChars;
        if (configured <= 0) configured = 22;
        return Math.max(8, Math.min(36, configured));
    }

    /**
     * Splits markdown into code-point chunks of about {@code size}; citation markers like [12]
     * are kept atomic so no delta ever contains a half marker. Concatenation is identical to the
     * input markdown (and therefore to the final answer).
     */
    public static List<String> chunkMarkdown(String markdown, int size) {
        List<String> out = new ArrayList<>();
        if (markdown == null || markdown.isEmpty()) return out;
        int target = Math.max(1, size);
        StringBuilder cur = new StringBuilder();
        int curCp = 0;
        int i = 0;
        int n = markdown.length();
        while (i < n) {
            if (markdown.charAt(i) == '[') {
                int j = i + 1;
                while (j < n && j - i <= 3 && Character.isDigit(markdown.charAt(j))) j++;
                if (j > i + 1 && j < n && markdown.charAt(j) == ']') {
                    String marker = markdown.substring(i, j + 1);
                    cur.append(marker);
                    curCp += marker.codePointCount(0, marker.length());
                    i = j + 1;
                    if (curCp >= target) {
                        out.add(cur.toString());
                        cur.setLength(0);
                        curCp = 0;
                    }
                    continue;
                }
            }
            int cp = markdown.codePointAt(i);
            int cc = Character.charCount(cp);
            cur.appendCodePoint(cp);
            curCp++;
            i += cc;
            if (curCp >= target) {
                out.add(cur.toString());
                cur.setLength(0);
                curCp = 0;
            }
        }
        if (cur.length() > 0) out.add(cur.toString());
        return out;
    }

    // ------------------------------------------------------------------ retrieval record

    private static final class RecordDraft {
        Map<String, Object> plan = new LinkedHashMap<>();
        List<Map<String, Object>> candidates = new ArrayList<>();
        List<StudyModels.Evidence> evidence = new ArrayList<>();
        StudyModels.EngineAnswer answer;
        Map<String, Object> validation = new LinkedHashMap<>();
        List<String> degradedModes = new ArrayList<>();
        Map<String, Object> timings = new LinkedHashMap<>();
        long t0 = System.currentTimeMillis();
    }

    private void insertRetrievalRecord(String attemptId, StudyModels.EngineAnswer answer, RecordDraft rec, String now) {
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("maxEvidence", props.retrieval.maxEvidence);
        params.put("maxEvidenceChars", props.retrieval.maxEvidenceChars);
        params.put("maxSubqueries", props.retrieval.maxSubqueries);
        params.put("streamChunkChars", streamChunkChars());
        params.put("streamDelayMs", props.ai == null ? 30 : props.ai.streamDelayMs);
        params.put("totalBudgetSeconds", props.ai == null ? 60 : props.ai.totalBudgetSeconds);
        params.put("promptVersion", props.ai == null ? "icla-p0-v1" : props.ai.promptVersion);

        List<Map<String, Object>> provided = new ArrayList<>();
        for (StudyModels.Evidence e : rec.evidence) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("chunkId", e.chunkId());
            m.put("versionId", e.versionId());
            m.put("materialId", e.materialId());
            m.put("materialTitle", e.materialTitle());
            m.put("versionNo", e.versionNo());
            m.put("fileType", e.fileType());
            m.put("kbId", e.kbId());
            m.put("chunkNo", e.chunkNo());
            m.put("locator", e.locator());
            m.put("locatorLabel", e.locatorLabel());
            m.put("score", e.score());
            m.put("text", e.text());
            provided.add(m);
        }
        List<Map<String, Object>> cited = new ArrayList<>();
        for (StudyModels.CitationDraft c : answer.citations()) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("refNo", c.refNo());
            m.put("chunkId", c.evidence().chunkId());
            m.put("versionId", c.evidence().versionId());
            m.put("materialId", c.evidence().materialId());
            m.put("materialTitle", c.evidence().materialTitle());
            m.put("versionNo", c.evidence().versionNo());
            m.put("locatorLabel", c.evidence().locatorLabel());
            m.put("quoteText", c.quoteText());
            cited.add(m);
        }

        db.insert("INSERT INTO qa_retrieval_record (id, attempt_id, plan_json, candidates_json, provided_evidence_json, "
                        + "cited_json, verification_json, degraded_modes, params_json, timings_json, prompt_version, model_id, "
                        + "verifier_model_id, embedding_space_id, created_at) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
                Ids.newId(), attemptId, Json.write(rec.plan), Json.write(rec.candidates), Json.write(provided),
                Json.write(cited), Json.write(rec.validation), String.join(",", rec.degradedModes), Json.write(params),
                Json.write(rec.timings), props.ai == null ? "icla-p0-v1" : props.ai.promptVersion,
                "local-extractive", "local-validator", "local-hash-1024", now);
    }
}
