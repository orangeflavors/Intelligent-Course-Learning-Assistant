package cn.icla.admin;

import cn.icla.admin.AdminDtos.ComponentHealth;
import cn.icla.admin.AdminDtos.HealthResponse;
import cn.icla.admin.AdminDtos.QueueSummary;
import cn.icla.common.Db;
import cn.icla.common.Times;
import cn.icla.config.IclaProperties;
import cn.icla.service.AccessService;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * B11 health summary. Probes are deliberately shallow and never throw: the endpoint always
 * returns 200 with a summary so an admin can still read it when a dependency fails. Only
 * statuses, a measured database latency, safe built-in descriptions, queue depths and threshold
 * values leave this service - never URLs, keys, exception messages/stacks or content.
 *
 * <p>The local reference implementation runs Redis, vector index, embedding, chat, verifier and
 * parser in-process: those components report UP with a local-fallback message. The database is a
 * real {@code SELECT 1} probe with measured latency; queue counts come from
 * {@code ingest_task}, {@code qa_attempt} and {@code purge_job}.</p>
 */
@Service
public class AdminHealthService {
    private static final String UP = "UP";
    private static final String DEGRADED = "DEGRADED";
    private static final String DOWN = "DOWN";

    private final Db db;
    private final IclaProperties props;
    private final AccessService access;

    public AdminHealthService(Db db, IclaProperties props, AccessService access) {
        this.db = db;
        this.props = props;
        this.access = access;
    }

    public HealthResponse health() {
        access.requireAdmin();
        String checkedAt = Times.now();

        // ---- database: real SELECT 1 with measured latency; failures become status, not 500.
        long started = System.nanoTime();
        boolean dbUp;
        String dbMessage = null;
        try {
            Integer one = db.scalar("SELECT 1", Integer.class);
            dbUp = one != null && one == 1;
            if (!dbUp) dbMessage = "数据库连通性检查未通过";
        } catch (RuntimeException e) {
            dbUp = false;
            dbMessage = "数据库连通性检查未通过";
        }
        long dbLatencyMs = Math.max(0L, (System.nanoTime() - started) / 1_000_000L);

        long ingestQueued = 0L;
        long ingestRunning = 0L;
        long qaActive = 0L;
        long cleanupPending = 0L;
        long staleLeases = 0L;
        if (dbUp) {
            try {
                ingestQueued = db.count("SELECT COUNT(*) FROM ingest_task WHERE status = 'QUEUED'");
                ingestRunning = db.count("SELECT COUNT(*) FROM ingest_task WHERE status = 'RUNNING'");
                // Active attempts per 13.1: ACCEPTED / RETRIEVING / GENERATING.
                qaActive = db.count("SELECT COUNT(*) FROM qa_attempt WHERE status IN ('ACCEPTED','RETRIEVING','GENERATING')");
                // Outstanding cleanup work: anything not yet SUCCEEDED (PENDING/RUNNING/FAILED).
                cleanupPending = db.count("SELECT COUNT(*) FROM purge_job WHERE state <> 'SUCCEEDED'");
                staleLeases = db.count("SELECT COUNT(*) FROM ingest_task WHERE status = 'RUNNING' "
                        + "AND lease_expires_at IS NOT NULL AND lease_expires_at < ?", checkedAt);
            } catch (RuntimeException e) {
                dbUp = false;
                dbMessage = "数据库查询失败";
                ingestQueued = 0L;
                ingestRunning = 0L;
                qaActive = 0L;
                cleanupPending = 0L;
                staleLeases = 0L;
            }
        }

        List<ComponentHealth> components = new ArrayList<>(8);
        components.add(new ComponentHealth("database", dbUp ? UP : DOWN, dbLatencyMs, dbUp ? null : dbMessage));
        components.add(new ComponentHealth("redis", UP, null, "进程内回退"));

        // In-process vector index + keyword index: report configuration/degradation, never internals.
        boolean vectorEnabled = props.retrieval != null && props.retrieval.vectorEnabled;
        boolean keywordEnabled = props.retrieval != null && props.retrieval.keywordEnabled;
        if (vectorEnabled && keywordEnabled) {
            components.add(new ComponentHealth("vectorIndex", UP, null, "进程内向量索引与关键词索引可用"));
        } else if (vectorEnabled) {
            components.add(new ComponentHealth("vectorIndex", DEGRADED, null, "关键词检索已关闭，仅向量检索可用"));
        } else if (keywordEnabled) {
            components.add(new ComponentHealth("vectorIndex", DEGRADED, null, "向量检索已关闭，仅关键词检索可用"));
        } else {
            components.add(new ComponentHealth("vectorIndex", DOWN, null, "检索能力已关闭"));
        }

        // Built-in local AI/parsing pieces always exist in this reference implementation.
        components.add(new ComponentHealth("embedding", UP, null, "内置本地嵌入"));
        components.add(new ComponentHealth("chat", chatStatus(), null, chatMessage()));
        components.add(new ComponentHealth("verifier", UP, null, "内置确定性核验"));
        components.add(new ComponentHealth("parser", UP, null, "内置 TXT/Markdown/PDF/DOCX/PPTX 解析器"));

        // taskWorker is a built-in in-process worker; flag only stale leases, not expected backlog.
        String workerStatus;
        String workerMessage;
        if (!dbUp) {
            workerStatus = DEGRADED;
            workerMessage = "数据库不可用，无法读取任务队列";
        } else if (staleLeases > 0) {
            workerStatus = DEGRADED;
            workerMessage = "存在 " + staleLeases + " 个租约过期的运行中任务";
        } else if (ingestRunning > 0) {
            workerStatus = UP;
            workerMessage = "正在处理 " + ingestRunning + " 个任务";
        } else if (ingestQueued > 0) {
            workerStatus = UP;
            workerMessage = "有 " + ingestQueued + " 个任务等待处理";
        } else {
            workerStatus = UP;
            workerMessage = "任务队列空闲";
        }
        components.add(new ComponentHealth("taskWorker", workerStatus, null, workerMessage));

        boolean anyDown = false;
        boolean anyDegraded = false;
        for (ComponentHealth c : components) {
            if (DOWN.equals(c.status())) anyDown = true;
            else if (DEGRADED.equals(c.status())) anyDegraded = true;
        }
        // Database loss is a global outage; any other component issue is a degraded summary.
        String overall = !dbUp ? DOWN : (anyDown || anyDegraded) ? DEGRADED : UP;

        QueueSummary queue = new QueueSummary(ingestQueued, ingestRunning, qaActive, cleanupPending);
        return new HealthResponse(overall, checkedAt, components, queue, limits());
    }

    private String chatStatus() {
        if ("local".equalsIgnoreCase(props.ai.mode) || !props.ai.chatEnabled) return UP;
        return hasText(props.ai.chatBaseUrl) ? UP : DEGRADED;
    }

    private String chatMessage() {
        if ("local".equalsIgnoreCase(props.ai.mode) || !props.ai.chatEnabled) {
            return "内置本地学习引擎";
        }
        if (hasText(props.ai.chatBaseUrl)) {
            return "OpenAI 兼容端点已配置";
        }
        return "外部模型端点未配置，使用本地回退";
    }

    /** Safe threshold summary only: no endpoints, secrets or model identifiers. */
    private Map<String, Object> limits() {
        Map<String, Object> limits = new LinkedHashMap<>();
        // Rate-limit keys follow the admin system page's threshold labels (2.9 values).
        limits.put("pageMaxSize", 100);
        limits.put("writePerMinute", 120);
        limits.put("searchPerMinute", 60);
        limits.put("qaPerMinute", 10);
        limits.put("uploadPerHour", 20);
        limits.put("inviteGeneratePerHour", 10);
        limits.put("inviteRedeemPerHour", 10);
        limits.put("loginFailuresPer15Minutes", props.security.loginAccountLimit);
        limits.put("loginFailuresPerIpPer15Minutes", props.security.loginIpLimit);
        limits.put("registerPerHour", props.security.registerLimitPerHour);
        limits.put("loginWindowSeconds", props.security.loginWindowSeconds);
        limits.put("accessTokenTtlSeconds", props.jwt.accessTtlSeconds);
        limits.put("refreshTtlDays", props.jwt.refreshTtlDays);
        limits.put("refreshGraceSeconds", props.security.refreshGraceSeconds);
        limits.put("uploadMaxBytes", props.upload.maxBytes);
        limits.put("uploadMaxPages", props.upload.maxPages);
        limits.put("uploadMaxChars", props.upload.maxChars);
        limits.put("uploadMaxChunks", props.upload.maxChunks);
        limits.put("jsonMaxBytes", props.http.maxJsonBytes);
        limits.put("auditDefaultRangeDays", 7);
        limits.put("auditMaxRangeDays", 180);
        limits.put("idempotencyRetentionHours", 24);
        return limits;
    }

    private static boolean hasText(String s) {
        return s != null && !s.isBlank();
    }
}
