package cn.icla.content;

import cn.icla.common.Db;
import cn.icla.common.Times;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.time.Instant;
import java.util.List;
import java.util.Map;

/**
 * Small purge-job executor for the content module only (target types MATERIAL and
 * MATERIAL_VERSION). Deletion transactions already block access and remove chunks; this worker
 * verifies/retries files and chunk removal and records success/failure on the purge_job row.
 * QA-owned purge jobs (e.g. SESSION) are never touched.
 */
@Component
public class PurgeWorker {
    private static final Logger log = LoggerFactory.getLogger(PurgeWorker.class);
    private static final String TARGET_FILTER = "target_type IN ('MATERIAL','MATERIAL_VERSION')";

    private final Db db;
    private final FileStorage fileStorage;

    public PurgeWorker(Db db, FileStorage fileStorage) {
        this.db = db;
        this.fileStorage = fileStorage;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void recover() {
        try {
            db.update("UPDATE purge_job SET state = 'PENDING', lease_owner = NULL, lease_token = NULL, "
                    + "lease_expires_at = NULL WHERE state = 'RUNNING' AND " + TARGET_FILTER);
        } catch (Exception e) {
            log.warn("purge recovery failed: {}", e.getClass().getSimpleName());
        }
    }

    @Scheduled(initialDelay = 4000, fixedDelay = 2500)
    public void poll() {
        try {
            List<Map<String, Object>> jobs = db.list("SELECT * FROM purge_job WHERE state = 'PENDING' AND "
                    + TARGET_FILTER + " AND (next_run_at IS NULL OR next_run_at <= ?) "
                    + "ORDER BY created_at ASC, id ASC LIMIT 10", Times.now());
            for (Map<String, Object> job : jobs) process(job);
        } catch (Exception e) {
            log.warn("purge poll failed: {}", e.getClass().getSimpleName());
        }
    }

    private void process(Map<String, Object> job) {
        String jobId = Db.str(job, "id");
        String now = Times.now();
        int claimed = db.update("UPDATE purge_job SET state = 'RUNNING', lease_owner = 'purge-worker', "
                        + "lease_expires_at = ?, started_at = COALESCE(started_at, ?) WHERE id = ? AND state = 'PENDING'",
                Times.format(Instant.now().plusSeconds(120)), now, jobId);
        if (claimed != 1) return;
        try {
            String type = Db.str(job, "target_type");
            String targetId = Db.str(job, "target_id");
            if ("MATERIAL".equals(type)) {
                purgeMaterial(targetId);
            } else {
                purgeVersion(targetId);
            }
            db.update("UPDATE purge_job SET state = 'SUCCEEDED', attempt_count = attempt_count + 1, "
                            + "finished_at = ?, next_run_at = NULL, error_code = NULL, lease_owner = NULL, "
                            + "lease_token = NULL, lease_expires_at = NULL WHERE id = ? AND state = 'RUNNING'",
                    Times.now(), jobId);
        } catch (Exception e) {
            int attempts = Db.integer(job, "attempt_count", 0) + 1;
            String retryAt = Times.format(Instant.now().plusSeconds(20));
            db.update("UPDATE purge_job SET state = ?, attempt_count = ?, next_run_at = ?, error_code = 'CLEANUP_FAILED', "
                            + "lease_owner = NULL, lease_token = NULL, lease_expires_at = NULL "
                            + "WHERE id = ? AND state = 'RUNNING'",
                    attempts >= 5 ? "FAILED" : "PENDING", attempts, retryAt, jobId);
            log.warn("purge job failed jobId={} type={}", jobId, e.getClass().getSimpleName());
        }
    }

    private void purgeMaterial(String materialId) throws IOException {
        List<Map<String, Object>> versions = db.list(
                "SELECT id, storage_key FROM material_version WHERE material_id = ?", materialId);
        for (Map<String, Object> v : versions) {
            String key = Db.str(v, "storage_key");
            if (key != null) fileStorage.delete(key);
        }
        db.update("DELETE FROM version_chunk WHERE version_id IN "
                + "(SELECT id FROM material_version WHERE material_id = ?)", materialId);
        long remaining = db.count("SELECT COUNT(*) FROM version_chunk WHERE version_id IN "
                + "(SELECT id FROM material_version WHERE material_id = ?)", materialId);
        if (remaining > 0) throw new IOException("chunks remain after purge");
    }

    private void purgeVersion(String versionId) throws IOException {
        Map<String, Object> version = db.one("SELECT storage_key FROM material_version WHERE id = ?", versionId);
        if (version != null) {
            String key = Db.str(version, "storage_key");
            if (key != null) fileStorage.delete(key);
        }
        db.update("DELETE FROM version_chunk WHERE version_id = ?", versionId);
        long remaining = db.count("SELECT COUNT(*) FROM version_chunk WHERE version_id = ?", versionId);
        if (remaining > 0) throw new IOException("chunks remain after purge");
    }
}
