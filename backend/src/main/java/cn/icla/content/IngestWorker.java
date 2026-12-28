package cn.icla.content;

import cn.icla.audit.AuditService;
import cn.icla.common.ApiException;
import cn.icla.common.Db;
import cn.icla.common.Ids;
import cn.icla.common.Json;
import cn.icla.common.RequestContext;
import cn.icla.common.Times;
import cn.icla.config.IclaProperties;
import cn.icla.parser.DocumentParser;
import cn.icla.parser.ExtractedDocument;
import cn.icla.parser.FileKind;
import cn.icla.parser.Locator;
import cn.icla.parser.ParseWarning;
import cn.icla.parser.ParsedChunk;
import cn.icla.parser.ParserException;
import cn.icla.parser.TextChunker;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;

/**
 * Asynchronous ingest worker: QUEUED -> RUNNING/PARSING -> EMBEDDING -> INDEXING -> SUCCEEDED/DONE.
 * Chunks are written only in the final fence transaction, which also flips the version to
 * PENDING_PUBLISH and binds index_build_id + embedding_space_id to the exact same build/space
 * stored on every chunk row. Cancellations/retries invalidate the task by status/run_epoch/lease
 * token, so a late worker can never overwrite a terminal state.
 */
@Component
public class IngestWorker {
    private static final Logger log = LoggerFactory.getLogger(IngestWorker.class);
    private static final Set<String> IN_FLIGHT = ConcurrentHashMap.newKeySet();
    private static final String LEASE_OWNER = "ingest-worker";

    private final Db db;
    private final AuditService auditService;
    private final IclaProperties props;
    private final FileStorage fileStorage;
    private final TransactionTemplate tx;
    private final ExecutorService executor;

    public IngestWorker(Db db, AuditService auditService, IclaProperties props, FileStorage fileStorage,
                        @Qualifier("contentTransactionTemplate") TransactionTemplate tx,
                        @Qualifier("ingestExecutor") ExecutorService executor) {
        this.db = db;
        this.auditService = auditService;
        this.props = props;
        this.fileStorage = fileStorage;
        this.tx = tx;
        this.executor = executor;
    }

    private record Claim(String taskId, String versionId, String materialId, String courseId, String buildId,
                         int epoch, String leaseToken, int attemptNo) {}

    // ------------------------------------------------------------------ lifecycle / queue

    @EventListener(ApplicationReadyEvent.class)
    public void onStartup() {
        try {
            requeueOrphanedRunning();
            pollQueued();
        } catch (Exception e) {
            log.warn("ingest startup recovery failed: {}", e.getClass().getSimpleName());
        }
    }

    @Scheduled(initialDelay = 5000, fixedDelay = 4000)
    public void pollQueued() {
        try {
            List<Map<String, Object>> queued = db.list(
                    "SELECT id FROM ingest_task WHERE status = 'QUEUED' ORDER BY queued_at ASC, id ASC LIMIT 20");
            for (Map<String, Object> row : queued) submit(Db.str(row, "id"));
        } catch (Exception e) {
            log.warn("ingest queue poll failed: {}", e.getClass().getSimpleName());
        }
    }

    /** Wake the worker for a specific newly-created task (after transaction commit). */
    public void wake(String taskId) {
        if (taskId == null || taskId.isBlank()) return;
        submit(taskId);
    }

    private void submit(String taskId) {
        if (taskId == null || !IN_FLIGHT.add(taskId)) return;
        try {
            executor.submit(() -> {
                try {
                    processTask(taskId);
                } catch (Exception e) {
                    log.warn("ingest task processing error taskId={} type={}", taskId, e.getClass().getSimpleName());
                } finally {
                    IN_FLIGHT.remove(taskId);
                }
            });
        } catch (RejectedExecutionException e) {
            IN_FLIGHT.remove(taskId);
        }
    }

    /** On a clean startup any RUNNING task belongs to a dead process: put it back to PENDING/QUEUED. */
    private void requeueOrphanedRunning() {
        List<Map<String, Object>> running = db.list("SELECT id FROM ingest_task WHERE status = 'RUNNING'");
        for (Map<String, Object> row : running) {
            String taskId = Db.str(row, "id");
            try {
                Map<String, Object> task0 = db.one("SELECT * FROM ingest_task WHERE id = ?", taskId);
                if (task0 == null) continue;
                String versionId = Db.str(task0, "version_id");
                Map<String, Object> v0 = db.one("SELECT * FROM material_version WHERE id = ?", versionId);
                Map<String, Object> m0 = v0 == null ? null
                        : db.one("SELECT * FROM material WHERE id = ?", Db.str(v0, "material_id"));
                if (m0 == null) continue;
                String materialId = Db.str(m0, "id");
                String courseId = Db.str(m0, "course_id");
                tx.executeWithoutResult(st -> {
                    db.one("SELECT * FROM course WHERE id = ? FOR UPDATE", courseId);
                    Map<String, Object> material = db.one("SELECT * FROM material WHERE id = ? FOR UPDATE", materialId);
                    Map<String, Object> version = db.one("SELECT * FROM material_version WHERE id = ? FOR UPDATE", versionId);
                    Map<String, Object> task = db.one("SELECT * FROM ingest_task WHERE id = ? FOR UPDATE", taskId);
                    if (task == null || !"RUNNING".equals(task.get("status"))) return;
                    String now = Times.now();
                    boolean recoverable = version != null && version.get("deleted_at") == null
                            && "PROCESSING".equals(version.get("status"))
                            && material != null && material.get("deleted_at") == null
                            && !"WITHDRAWN".equals(material.get("status"))
                            && !"DELETED".equals(material.get("status"));
                    if (recoverable) {
                        db.update("UPDATE ingest_task SET status = 'QUEUED', stage = 'QUEUED', progress = 0, "
                                + "lease_owner = NULL, lease_token = NULL, lease_expires_at = NULL, heartbeat_at = NULL, "
                                + "started_at = NULL, updated_at = ? WHERE id = ?", now, taskId);
                        db.update("UPDATE material_version SET status = 'PENDING', processing_started_at = NULL, "
                                + "updated_at = ?, row_version = row_version + 1 WHERE id = ?", now, versionId);
                        db.update("DELETE FROM version_chunk WHERE version_id = ?", versionId);
                    } else {
                        db.update("UPDATE ingest_task SET status = 'CANCELLED', finished_at = ?, updated_at = ?, "
                                + "lease_owner = NULL, lease_token = NULL, lease_expires_at = NULL WHERE id = ?",
                                now, now, taskId);
                        if (version != null && "PROCESSING".equals(version.get("status"))
                                && version.get("deleted_at") == null) {
                            db.update("UPDATE material_version SET status = 'CANCELLED', cancelled_at = ?, updated_at = ?, "
                                    + "row_version = row_version + 1 WHERE id = ?", now, now, versionId);
                        }
                    }
                });
            } catch (Exception e) {
                log.warn("ingest startup recovery failed taskId={} type={}", taskId, e.getClass().getSimpleName());
            }
        }
    }

    // ------------------------------------------------------------------ processing

    private void processTask(String taskId) {
        Map<String, Object> task = db.one("SELECT * FROM ingest_task WHERE id = ?", taskId);
        if (task == null) return;
        String versionId = Db.str(task, "version_id");
        Map<String, Object> version = db.one("SELECT * FROM material_version WHERE id = ?", versionId);
        if (version == null) return;
        String materialId = Db.str(version, "material_id");
        Map<String, Object> material = db.one("SELECT * FROM material WHERE id = ?", materialId);
        if (material == null) return;
        String requestId = Db.str(task, "request_id");
        RequestContext.set(new RequestContext.Data(requestId == null ? Ids.newId() : requestId,
                "POST", "/internal/ingest", "worker", null));
        try {
            if (!"QUEUED".equals(task.get("status"))) return;
            Claim claim;
            try {
                claim = claim(taskId);
            } catch (RuntimeException e) {
                log.warn("ingest claim failed taskId={} type={}", taskId, e.getClass().getSimpleName());
                return;
            }
            if (claim == null) return;

            byte[] bytes;
            try {
                bytes = fileStorage.read(Db.str(version, "storage_key"));
            } catch (IOException | RuntimeException e) {
                fail(taskId, claim, "STORAGE_FAILED", "PARSING", true);
                return;
            }
            if (bytes == null || bytes.length == 0) {
                fail(taskId, claim, "STORAGE_FAILED", "PARSING", true);
                return;
            }

            String stage = "PARSING";
            try {
                FileKind kind;
                try {
                    kind = FileKind.valueOf(Db.str(version, "file_type"));
                } catch (IllegalArgumentException e) {
                    throw ParserException.parseFailed("unknown file type");
                }
                long maxUncompressed = Math.max(64L * 1024 * 1024, props.upload.maxBytes * 4);
                ExtractedDocument document = DocumentParser.parse(kind, bytes, props.upload.maxChars, maxUncompressed);
                if (document.extractedCharCount() > props.upload.maxChars) {
                    throw ParserException.parseFailed("content too large");
                }
                if (!transition(claim, "EMBEDDING", 60)) return;
                stage = "EMBEDDING";
                List<ParsedChunk> chunks = TextChunker.chunk(document, props.upload.targetChunkChars,
                        props.upload.maxChunkChars, claim.buildId(), ContentConstants.EMBEDDING_SPACE_ID);
                if (chunks.isEmpty()) throw ParserException.notExtractable();
                if (chunks.size() > props.upload.maxChunks) throw ParserException.parseFailed("too many chunks");
                if (!transition(claim, "INDEXING", 85)) return;
                stage = "INDEXING";

                List<Map<String, Object>> warningMaps = new ArrayList<>(document.warnings().size());
                for (ParseWarning w : document.warnings()) warningMaps.add(w.toMap());
                String warningsJson = warningMaps.isEmpty() ? "[]" : Json.write(warningMaps);
                String warningDigest = Json.sha256Hex(warningsJson);

                finishSuccess(claim, document, chunks, warningsJson, warningDigest);
            } catch (ParserException pe) {
                fail(taskId, claim, pe.code(), stage, pe.retryable());
            } catch (ApiException ae) {
                // Package-level structural problems discovered during async parsing are content failures.
                fail(taskId, claim, "DOCUMENT_PARSE_FAILED", stage, false);
            } catch (RuntimeException e) {
                log.warn("ingest task failed unexpectedly taskId={} stage={} type={}", taskId, stage,
                        e.getClass().getSimpleName());
                fail(taskId, claim, "INTERNAL_ERROR", stage, true);
            }
        } finally {
            RequestContext.clear();
        }
    }

    private Claim claim(String taskId) {
        return tx.execute(st -> {
            Map<String, Object> task0 = db.one("SELECT * FROM ingest_task WHERE id = ?", taskId);
            if (task0 == null || !"QUEUED".equals(task0.get("status"))) return null;
            String versionId = Db.str(task0, "version_id");
            Map<String, Object> v0 = db.one("SELECT * FROM material_version WHERE id = ?", versionId);
            if (v0 == null) return null;
            String materialId = Db.str(v0, "material_id");
            Map<String, Object> m0 = db.one("SELECT * FROM material WHERE id = ?", materialId);
            if (m0 == null) return null;
            String courseId = Db.str(m0, "course_id");

            db.one("SELECT * FROM course WHERE id = ? FOR UPDATE", courseId);
            Map<String, Object> material = db.one("SELECT * FROM material WHERE id = ? FOR UPDATE", materialId);
            Map<String, Object> version = db.one("SELECT * FROM material_version WHERE id = ? FOR UPDATE", versionId);
            Map<String, Object> task = db.one("SELECT * FROM ingest_task WHERE id = ? FOR UPDATE", taskId);
            boolean claimable = task != null && "QUEUED".equals(task.get("status"))
                    && version != null && "PENDING".equals(version.get("status"))
                    && version.get("deleted_at") == null && material != null
                    && material.get("deleted_at") == null
                    && !"WITHDRAWN".equals(material.get("status"))
                    && !"DELETED".equals(material.get("status"));
            if (!claimable) return null;
            String now = Times.now();
            String leaseToken = Ids.newId();
            int epoch = Db.integer(task, "run_epoch", 0) + 1;
            String leaseExpires = Times.format(Instant.now().plus(Duration.ofMinutes(15)));
            int n = db.update("UPDATE ingest_task SET status = 'RUNNING', stage = 'PARSING', progress = 20, "
                            + "run_epoch = ?, lease_owner = ?, lease_token = ?, lease_expires_at = ?, heartbeat_at = ?, "
                            + "started_at = ?, updated_at = ? WHERE id = ? AND status = 'QUEUED' AND run_epoch = ?",
                    epoch, LEASE_OWNER, leaseToken, leaseExpires, now, now, now, taskId,
                    Db.integer(task, "run_epoch", 0));
            if (n != 1) return null;
            int nv = db.update("UPDATE material_version SET status = 'PROCESSING', processing_started_at = ?, "
                            + "failure_code = NULL, failure_stage = NULL, retryable = 0, updated_at = ?, "
                            + "row_version = row_version + 1 WHERE id = ? AND status = 'PENDING'",
                    now, now, versionId);
            if (nv != 1) throw new IllegalStateException("version state changed while claiming task");
            return new Claim(taskId, versionId, materialId, courseId, Db.str(task, "build_id"), epoch, leaseToken,
                    Db.integer(task, "attempt_no", 1));
        });
    }

    private boolean transition(Claim claim, String stage, int progress) {
        String now = Times.now();
        String leaseExpires = Times.format(Instant.now().plus(Duration.ofMinutes(15)));
        int n = db.update("UPDATE ingest_task SET stage = ?, progress = ?, heartbeat_at = ?, lease_expires_at = ?, "
                        + "updated_at = ? WHERE id = ? AND status = 'RUNNING' AND run_epoch = ? AND lease_token = ?",
                stage, progress, now, leaseExpires, now, claim.taskId(), claim.epoch(), claim.leaseToken());
        return n == 1;
    }

    private void finishSuccess(Claim claim, ExtractedDocument document, List<ParsedChunk> chunks,
                               String warningsJson, String warningDigest) {
        Boolean done = tx.execute(st -> {
            Map<String, Object> course = db.one("SELECT * FROM course WHERE id = ? FOR UPDATE", claim.courseId());
            Map<String, Object> material = db.one("SELECT * FROM material WHERE id = ? FOR UPDATE", claim.materialId());
            Map<String, Object> version = db.one("SELECT * FROM material_version WHERE id = ? FOR UPDATE", claim.versionId());
            Map<String, Object> task = db.one("SELECT * FROM ingest_task WHERE id = ? FOR UPDATE", claim.taskId());
            if (task == null || !"RUNNING".equals(task.get("status"))
                    || Db.integer(task, "run_epoch", -1) != claim.epoch()
                    || !claim.leaseToken().equals(task.get("lease_token"))) {
                return false;
            }
            boolean valid = course != null && "ACTIVE".equals(course.get("status"))
                    && material != null && material.get("deleted_at") == null
                    && !"WITHDRAWN".equals(material.get("status")) && !"DELETED".equals(material.get("status"))
                    && version != null && version.get("deleted_at") == null
                    && "PROCESSING".equals(version.get("status"));
            String now = Times.now();
            if (!valid) {
                // State changed without our task being cancelled (e.g. course was disabled): abort safely.
                db.update("UPDATE ingest_task SET status = 'CANCELLED', finished_at = ?, updated_at = ?, "
                                + "lease_owner = NULL, lease_token = NULL, lease_expires_at = NULL "
                                + "WHERE id = ? AND status = 'RUNNING' AND run_epoch = ? AND lease_token = ?",
                        now, now, claim.taskId(), claim.epoch(), claim.leaseToken());
                if (version != null && version.get("deleted_at") == null
                        && "PROCESSING".equals(version.get("status"))) {
                    db.update("UPDATE material_version SET status = 'CANCELLED', cancelled_at = ?, updated_at = ?, "
                                    + "row_version = row_version + 1 WHERE id = ? AND status = 'PROCESSING'",
                            now, now, claim.versionId());
                }
                db.update("DELETE FROM version_chunk WHERE version_id = ?", claim.versionId());
                return false;
            }

            db.update("DELETE FROM version_chunk WHERE version_id = ?", claim.versionId());
            for (ParsedChunk chunk : chunks) insertChunk(chunk, claim.versionId(), now);

            int nv = db.update("UPDATE material_version SET status = 'PENDING_PUBLISH', index_build_id = ?, "
                            + "embedding_space_id = ?, chunk_count = ?, warning_count = ?, warnings_json = ?, "
                            + "warning_digest = ?, extracted_char_count = ?, page_count = COALESCE(?, page_count), "
                            + "slide_count = COALESCE(?, slide_count), failure_code = NULL, failure_stage = NULL, "
                            + "retryable = 0, processed_at = ?, updated_at = ?, row_version = row_version + 1 "
                            + "WHERE id = ? AND status = 'PROCESSING'",
                    claim.buildId(), ContentConstants.EMBEDDING_SPACE_ID, chunks.size(), document.warnings().size(),
                    warningsJson, warningDigest, document.extractedCharCount(), document.pageCount(),
                    document.slideCount(), now, now, claim.versionId());
            if (nv != 1) throw new IllegalStateException("version state changed during finish");
            int nt = db.update("UPDATE ingest_task SET status = 'SUCCEEDED', stage = 'DONE', progress = 100, "
                            + "error_code = NULL, error_detail = NULL, retryable = 0, lease_owner = NULL, "
                            + "lease_token = NULL, lease_expires_at = NULL, heartbeat_at = ?, finished_at = ?, "
                            + "updated_at = ? WHERE id = ? AND status = 'RUNNING' AND run_epoch = ? AND lease_token = ?",
                    now, now, now, claim.taskId(), claim.epoch(), claim.leaseToken());
            if (nt != 1) throw new IllegalStateException("task state changed during finish");
            db.update("UPDATE material SET updated_at = ?, row_version = row_version + 1 WHERE id = ?",
                    now, claim.materialId());

            Map<String, Object> meta = new LinkedHashMap<>();
            meta.put("materialId", claim.materialId());
            meta.put("versionId", claim.versionId());
            meta.put("versionNo", Db.integer(version, "version_no", 0));
            meta.put("attemptNo", claim.attemptNo());
            meta.put("chunkCount", chunks.size());
            meta.put("warningCount", document.warnings().size());
            auditTask("TASK_SUCCEEDED", "SUCCESS", null, claim, meta, task);
            return true;
        });
        if (!Boolean.TRUE.equals(done)) {
            log.info("ingest finish skipped (task no longer current) taskId={}", claim.taskId());
        }
    }

    private void fail(String taskId, Claim claim, String code, String stage, boolean retryable) {
        String message = ContentConstants.failureMessage(code);
        try {
            tx.executeWithoutResult(st -> {
                Map<String, Object> course = db.one("SELECT * FROM course WHERE id = ? FOR UPDATE", claim.courseId());
                Map<String, Object> material = db.one("SELECT * FROM material WHERE id = ? FOR UPDATE", claim.materialId());
                Map<String, Object> version = db.one("SELECT * FROM material_version WHERE id = ? FOR UPDATE", claim.versionId());
                Map<String, Object> task = db.one("SELECT * FROM ingest_task WHERE id = ? FOR UPDATE", claim.taskId());
                if (task == null || !"RUNNING".equals(task.get("status"))
                        || Db.integer(task, "run_epoch", -1) != claim.epoch()
                        || !claim.leaseToken().equals(task.get("lease_token"))) {
                    return;
                }
                String now = Times.now();
                if (version == null || version.get("deleted_at") != null
                        || !"PROCESSING".equals(version.get("status"))) {
                    db.update("UPDATE ingest_task SET status = 'CANCELLED', finished_at = ?, updated_at = ?, "
                                    + "lease_owner = NULL, lease_token = NULL, lease_expires_at = NULL WHERE id = ?",
                            now, now, taskId);
                    return;
                }
                db.update("DELETE FROM version_chunk WHERE version_id = ?", claim.versionId());
                db.update("UPDATE material_version SET status = 'FAILED', failure_code = ?, failure_stage = ?, "
                                + "retryable = ?, chunk_count = 0, warning_count = 0, warnings_json = '[]', "
                                + "warning_digest = '', extracted_char_count = 0, index_build_id = NULL, "
                                + "embedding_space_id = NULL, processed_at = ?, updated_at = ?, row_version = row_version + 1 "
                                + "WHERE id = ? AND status = 'PROCESSING'",
                        code, stage, retryable ? 1 : 0, now, now, claim.versionId());
                db.update("UPDATE ingest_task SET status = 'FAILED', stage = ?, error_code = ?, error_detail = ?, "
                                + "retryable = ?, lease_owner = NULL, lease_token = NULL, lease_expires_at = NULL, "
                                + "finished_at = ?, updated_at = ? WHERE id = ? AND status = 'RUNNING' "
                                + "AND run_epoch = ? AND lease_token = ?",
                        stage, code, message.length() > 500 ? message.substring(0, 500) : message,
                        retryable ? 1 : 0, now, now, taskId, claim.epoch(), claim.leaseToken());
                db.update("UPDATE material SET updated_at = ?, row_version = row_version + 1 WHERE id = ?",
                        now, claim.materialId());

                Map<String, Object> meta = new LinkedHashMap<>();
                meta.put("materialId", claim.materialId());
                meta.put("versionId", claim.versionId());
                meta.put("versionNo", Db.integer(version, "version_no", 0));
                meta.put("attemptNo", claim.attemptNo());
                meta.put("failureCode", code);
                meta.put("failureStage", stage);
                meta.put("retryable", retryable);
                auditTask("TASK_FAILED", "FAILED", code, claim, meta, task);
            });
        } catch (RuntimeException e) {
            log.warn("ingest failure recording failed taskId={} type={}", taskId, e.getClass().getSimpleName());
        }
    }

    private void insertChunk(ParsedChunk chunk, String versionId, String now) {
        Locator locator = chunk.locator();
        String headingPath = locator.headingPath().isEmpty() ? null : Json.write(locator.headingPath());
        db.insert("INSERT INTO version_chunk (id,version_id,chunk_no,text,search_text,locator_type,page_start,page_end,"
                        + "paragraph_start,paragraph_end,slide_start,slide_end,line_start,line_end,heading_path,"
                        + "char_start,char_end,content_hash,index_build_id,embedding_space_id,token_count,"
                        + "locator_label,created_at) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
                chunk.id(), versionId, chunk.chunkNo(), chunk.text(), chunk.searchText(), locator.type(),
                locator.pageStart(), locator.pageEnd(), locator.paragraphStart(), locator.paragraphEnd(),
                locator.slideStart(), locator.slideEnd(), locator.lineStart(), locator.lineEnd(), headingPath,
                chunk.charStart(), chunk.charEnd(), chunk.contentHash(), chunk.indexBuildId(),
                chunk.embeddingSpaceId(), chunk.tokenCount(), chunk.locatorLabel(), now);
    }

    private void auditTask(String action, String result, String errorCategory, Claim claim,
                           Map<String, Object> metadata, Map<String, Object> taskRow) {
        Integer durationMs = null;
        Instant started = Times.parse(Db.str(taskRow, "started_at"));
        if (started != null) {
            long ms = Math.max(0L, Duration.between(started, Instant.now()).toMillis());
            durationMs = ms > Integer.MAX_VALUE ? Integer.MAX_VALUE : (int) ms;
        }
        String actor = Db.str(taskRow, "created_by");
        auditService.log(action, "COURSE", "TASK", claim.taskId(), claim.courseId(), actor, "TEACHER",
                result, errorCategory, durationMs, metadata);
    }
}
