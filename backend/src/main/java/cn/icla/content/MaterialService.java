package cn.icla.content;

import cn.icla.audit.AuditService;
import cn.icla.common.ApiException;
import cn.icla.common.AuthContext;
import cn.icla.common.Crypto;
import cn.icla.common.Db;
import cn.icla.common.Ids;
import cn.icla.common.RequestContext;
import cn.icla.common.Text;
import cn.icla.common.Times;
import cn.icla.common.Validate;
import cn.icla.config.IclaProperties;
import cn.icla.parser.DocumentInspector;
import cn.icla.parser.FileKind;
import cn.icla.parser.UploadInspect;
import cn.icla.security.RateLimiter;
import cn.icla.service.AccessService;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.multipart.MultipartHttpServletRequest;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Write endpoints E2, E4, E6, E9, E10, E11, E12, E13, E14.
 * Every state transition takes row locks in the order course -> knowledge_base -> material ->
 * version -> task, re-checks authorization/state inside the transaction and writes its audit
 * record in the same transaction.
 */
@Service
public class MaterialService {
    private static final int UPLOAD_WINDOW_SECONDS = 3600;
    private static final int WRITE_LIMIT = 120;
    private static final int WRITE_WINDOW_SECONDS = 60;

    private final Db db;
    private final AccessService access;
    private final AuditService auditService;
    private final RateLimiter rateLimiter;
    private final IclaProperties props;
    private final FileStorage fileStorage;
    private final IngestWorker ingestWorker;
    private final ContentViews views;
    private final TransactionTemplate tx;

    public MaterialService(Db db, AccessService access, AuditService auditService, RateLimiter rateLimiter,
                           IclaProperties props, FileStorage fileStorage, IngestWorker ingestWorker,
                           ContentViews views,
                           @Qualifier("contentTransactionTemplate") TransactionTemplate tx) {
        this.db = db;
        this.access = access;
        this.auditService = auditService;
        this.rateLimiter = rateLimiter;
        this.props = props;
        this.fileStorage = fileStorage;
        this.ingestWorker = ingestWorker;
        this.views = views;
        this.tx = tx;
    }

    private record PreparedUpload(UploadInspect inspect, byte[] data) {}

    // ================================================================== E2

    public Map<String, Object> createMaterial(String courseId, MultipartHttpServletRequest request) {
        access.requireTeacher(courseId);
        AuthContext.AuthUser actor = access.actor();
        rateLimitUpload(actor);

        String kbRaw = trimToNull(request.getParameter("kbId"));
        if (kbRaw == null) throw Validate.fail("kbId", "REQUIRED", "该字段为必填项。");
        String kbId = Ids.uuidOrNull(kbRaw);
        if (kbId == null) throw Validate.fail("kbId", "INVALID", "该字段必须为合法的 UUID。");
        Map<String, Object> kb = db.one("SELECT * FROM knowledge_base WHERE id = ?", kbId);
        if (kb == null || kb.get("deleted_at") != null || !courseId.equals(kb.get("course_id"))) {
            throw ContentConstants.kbNotFound();
        }
        String title = Validate.textValue(trimToNull(request.getParameter("title")), "title", 1, 150, false, true);
        boolean allowDuplicateTitle = parseAllowDuplicateTitle(request.getParameter("allowDuplicateTitle"));

        MultipartFile file = singleFile(request);
        PreparedUpload prepared = prepareUpload(file, "MATERIAL_UPLOADED", courseId, null);

        String versionId = Ids.newId();
        String materialId = Ids.newId();
        String taskId = Ids.newId();
        String buildId = Ids.newId();
        String requestId = RequestContext.requireRequestId();
        String now = Times.now();
        String storageKey = fileStorage.write(versionId, prepared.data());
        String[] createdTask = new String[1];
        Map<String, Object> out;
        try {
            out = tx.execute(st -> {
                Map<String, Object> lockedCourse = db.one("SELECT * FROM course WHERE id = ? FOR UPDATE", courseId);
                access.requireTeacher(courseId);
                Map<String, Object> lockedKb = db.one("SELECT * FROM knowledge_base WHERE id = ? FOR UPDATE", kbId);
                if (lockedKb == null || lockedKb.get("deleted_at") != null
                        || !courseId.equals(lockedKb.get("course_id"))) {
                    throw ContentConstants.kbNotFound();
                }
                Map<String, Object> sameTitle = db.one(
                        "SELECT id, title FROM material WHERE course_id = ? AND kb_id = ? AND deleted_at IS NULL "
                                + "AND title = ? LIMIT 1", courseId, kbId, title);
                if (sameTitle != null && !allowDuplicateTitle) {
                    Map<String, Object> details = new LinkedHashMap<>();
                    details.put("existingMaterialId", sameTitle.get("id"));
                    details.put("title", sameTitle.get("title"));
                    details.put("suggestion", "ALLOW_DUPLICATE_TITLE");
                    throw ApiException.conflict("MATERIAL_TITLE_EXISTS",
                            "同一知识库下已存在同名资料，请更换标题或确认允许同名。", details);
                }
                List<Map<String, Object>> matches = duplicateMatches(courseId, kbId,
                        prepared.inspect().sha256(), null);
                if (!matches.isEmpty()) {
                    throw ApiException.conflict("DUPLICATE_CONTENT",
                            "同一知识库中已存在相同内容的资料版本。", duplicateDetails(matches.get(0), null));
                }
                db.insert("INSERT INTO material (id,course_id,kb_id,title,status,effective_version_id,row_version,"
                                + "created_at,updated_at) VALUES (?,?,?,?,'UNPUBLISHED',NULL,1,?,?)",
                        materialId, courseId, kbId, title, now, now);
                insertVersion(versionId, materialId, 1, prepared, "PENDING", storageKey, actor.userId(), now);
                insertTask(taskId, versionId, 1, buildId, requestId, actor.userId(), now);

                Map<String, Object> meta = new LinkedHashMap<>();
                meta.put("materialId", materialId);
                meta.put("versionId", versionId);
                meta.put("versionNo", 1);
                meta.put("fileType", prepared.inspect().kind().name());
                meta.put("sizeBytes", prepared.inspect().sizeBytes());
                meta.put("kbId", kbId);
                auditService.success("MATERIAL_UPLOADED", "COURSE", "MATERIAL", materialId, courseId, meta);

                Map<String, Object> mRow = db.one("SELECT * FROM material WHERE id = ?", materialId);
                Map<String, Object> vRow = db.one("SELECT * FROM material_version WHERE id = ?", versionId);
                Map<String, Object> tRow = db.one("SELECT * FROM ingest_task WHERE id = ?", taskId);
                Map<String, Object> result = new LinkedHashMap<>();
                result.put("reused", false);
                result.put("material", views.materialSummary(mRow, true));
                result.put("version", views.versionDetail(vRow, mRow, Db.str(lockedCourse, "status")));
                result.put("task", taskView(tRow, vRow, mRow));
                createdTask[0] = taskId;
                return result;
            });
        } catch (RuntimeException e) {
            fileStorage.deleteQuietly(storageKey);
            throw e;
        }
        ingestWorker.wake(createdTask[0]);
        return out;
    }

    // ================================================================== E6

    public Map<String, Object> createVersion(String materialId, MultipartHttpServletRequest request) {
        Map<String, Object> material0 = access.requireMaterialForTeacher(materialId);
        AuthContext.AuthUser actor = access.actor();
        rateLimitUpload(actor);
        String courseId = Db.str(material0, "course_id");
        String kbId = Db.str(material0, "kb_id");
        if ("WITHDRAWN".equals(material0.get("status"))) {
            throw ApiException.conflict("MATERIAL_WITHDRAWN", "资料已撤回，恢复后方可上传修订版本。");
        }
        MultipartFile file = singleFile(request);
        PreparedUpload prepared = prepareUpload(file, "MATERIAL_VERSION_UPLOADED", courseId, materialId);
        String sha = prepared.inspect().sha256();

        Map<String, Object> course0 = db.one("SELECT * FROM course WHERE id = ?", courseId);
        String courseStatus0 = course0 == null ? "ACTIVE" : Db.str(course0, "status");

        // Fast reuse path (no file is staged, no version/task is created, no audit).
        Map<String, Object> preReusable = pickReusable(duplicateMatches(courseId, kbId, sha, materialId), materialId);
        if (preReusable != null) {
            return reusedResponse(preReusable, material0, courseStatus0);
        }

        String versionId = Ids.newId();
        String taskId = Ids.newId();
        String buildId = Ids.newId();
        String requestId = RequestContext.requireRequestId();
        String now = Times.now();
        String storageKey = fileStorage.write(versionId, prepared.data());
        String[] createdTask = new String[1];
        Map<String, Object> out;
        try {
            out = tx.execute(st -> {
                Map<String, Object> lockedCourse = db.one("SELECT * FROM course WHERE id = ? FOR UPDATE", courseId);
                access.requireTeacher(courseId);
                Map<String, Object> lockedKb = db.one("SELECT * FROM knowledge_base WHERE id = ? FOR UPDATE", kbId);
                if (lockedKb == null || lockedKb.get("deleted_at") != null) throw ContentConstants.kbNotFound();
                Map<String, Object> material = db.one("SELECT * FROM material WHERE id = ? FOR UPDATE", materialId);
                if (material == null || material.get("deleted_at") != null) {
                    throw ContentConstants.materialNotFound();
                }
                if ("WITHDRAWN".equals(material.get("status"))) {
                    throw ApiException.conflict("MATERIAL_WITHDRAWN", "资料已撤回，恢复后方可上传修订版本。");
                }
                List<Map<String, Object>> matches = duplicateMatches(courseId, kbId, sha, materialId);
                Map<String, Object> reusable = pickReusable(matches, materialId);
                if (reusable != null) {
                    return reusedResponse(reusable, material, Db.str(lockedCourse, "status"));
                }
                List<Map<String, Object>> activeDrafts = db.list(
                        "SELECT * FROM material_version WHERE material_id = ? AND deleted_at IS NULL "
                                + "AND status IN ('PENDING','PROCESSING','PENDING_PUBLISH') "
                                + "ORDER BY version_no DESC, id DESC", materialId);
                if (!activeDrafts.isEmpty()) {
                    Map<String, Object> d = activeDrafts.get(0);
                    Map<String, Object> details = new LinkedHashMap<>();
                    details.put("existingVersionId", d.get("id"));
                    details.put("existingVersionNo", Db.integer(d, "version_no", 0));
                    details.put("existingStatus", d.get("status"));
                    throw ApiException.conflict("DRAFT_VERSION_EXISTS",
                            "该资料已有正在处理或待发布的草稿版本，请先处理后再上传。", details);
                }
                if (!matches.isEmpty()) {
                    throw ApiException.conflict("DUPLICATE_CONTENT",
                            "知识库中已存在相同内容的资料版本。", duplicateDetails(pickConflict(matches, materialId), materialId));
                }
                Integer maxNo = db.scalar(
                        "SELECT COALESCE(MAX(version_no), 0) FROM material_version WHERE material_id = ?",
                        Integer.class, materialId);
                int versionNo = (maxNo == null ? 0 : maxNo) + 1;
                insertVersion(versionId, materialId, versionNo, prepared, "PENDING",
                        storageKey, actor.userId(), now);
                insertTask(taskId, versionId, 1, buildId, requestId, actor.userId(), now);
                db.update("UPDATE material SET updated_at = ?, row_version = row_version + 1 WHERE id = ?",
                        now, materialId);

                Map<String, Object> meta = new LinkedHashMap<>();
                meta.put("materialId", materialId);
                meta.put("versionId", versionId);
                meta.put("versionNo", versionNo);
                meta.put("fileType", prepared.inspect().kind().name());
                meta.put("sizeBytes", prepared.inspect().sizeBytes());
                auditService.success("MATERIAL_VERSION_UPLOADED", "COURSE", "VERSION", versionId, courseId, meta);

                Map<String, Object> mRow = db.one("SELECT * FROM material WHERE id = ?", materialId);
                Map<String, Object> vRow = db.one("SELECT * FROM material_version WHERE id = ?", versionId);
                Map<String, Object> tRow = db.one("SELECT * FROM ingest_task WHERE id = ?", taskId);
                Map<String, Object> result = new LinkedHashMap<>();
                result.put("reused", false);
                result.put("material", views.materialSummary(mRow, true));
                result.put("version", views.versionDetail(vRow, mRow, Db.str(lockedCourse, "status")));
                result.put("task", taskView(tRow, vRow, mRow));
                createdTask[0] = taskId;
                return result;
            });
        } catch (RuntimeException e) {
            fileStorage.deleteQuietly(storageKey);
            throw e;
        }
        if (Boolean.TRUE.equals(out.get("reused"))) {
            // A concurrent identical upload won the race: drop the staged file and do not wake.
            fileStorage.deleteQuietly(storageKey);
        } else {
            ingestWorker.wake(createdTask[0]);
        }
        return out;
    }

    // ================================================================== E4

    public Map<String, Object> renameMaterial(String materialId, Map<String, Object> body) {
        Map<String, Object> material0 = access.requireMaterialForTeacher(materialId);
        AuthContext.AuthUser actor = access.actor();
        rateLimitWrite(actor);
        String courseId = Db.str(material0, "course_id");
        String title = Validate.text(body, "title", 1, 150);
        return tx.execute(st -> {
            db.one("SELECT * FROM course WHERE id = ? FOR UPDATE", courseId);
            access.requireTeacher(courseId);
            Map<String, Object> material = db.one("SELECT * FROM material WHERE id = ? FOR UPDATE", materialId);
            if (material == null || material.get("deleted_at") != null) {
                throw ContentConstants.materialNotFound();
            }
            String now = Times.now();
            db.update("UPDATE material SET title = ?, row_version = row_version + 1, updated_at = ? WHERE id = ?",
                    title, now, materialId);
            Map<String, Object> meta = new LinkedHashMap<>();
            meta.put("materialId", materialId);
            meta.put("previousStatus", material.get("status"));
            auditService.success("MATERIAL_RENAMED", "COURSE", "MATERIAL", materialId, courseId, meta);
            return views.materialSummary(db.one("SELECT * FROM material WHERE id = ?", materialId), true);
        });
    }

    // ================================================================== E9

    public Map<String, Object> publish(String versionId, String ifMatch, Map<String, Object> body) {
        Map<String, Object> version0 = access.requireVersionForTeacher(versionId);
        if (ifMatch == null || ifMatch.isEmpty()) throw PreviewEtag.missingIfMatch();
        if (!PreviewEtag.validIfMatch(ifMatch)) throw PreviewEtag.invalidIfMatch();
        boolean acknowledgeWarnings = Validate.booleanValue(body, "acknowledgeWarnings", false);
        AuthContext.AuthUser actor = access.actor();
        rateLimitWrite(actor);

        String materialId = Db.str(version0, "material_id");
        Map<String, Object> m0 = db.one("SELECT course_id FROM material WHERE id = ?", materialId);
        if (m0 == null) throw ContentConstants.versionNotFound();
        String courseId = Db.str(m0, "course_id");

        return tx.execute(st -> {
            Map<String, Object> lockedCourse = db.one("SELECT * FROM course WHERE id = ? FOR UPDATE", courseId);
            access.requireTeacher(courseId);
            Map<String, Object> material = db.one("SELECT * FROM material WHERE id = ? FOR UPDATE", materialId);
            if (material == null || material.get("deleted_at") != null) {
                throw ApiException.conflict("MATERIAL_STATE_CONFLICT", "资料已删除，无法发布。");
            }
            Map<String, Object> version = db.one("SELECT * FROM material_version WHERE id = ? FOR UPDATE", versionId);
            if (version == null || version.get("deleted_at") != null) {
                throw ContentConstants.versionNotFound();
            }
            String currentEtag = PreviewEtag.quoted(versionId, Db.str(version, "sha256"),
                    Db.integer(version, "preview_revision", 1), Db.str(version, "warning_digest"),
                    Db.str(material, "effective_version_id"), Db.str(material, "status"));
            if (!Crypto.constantTimeEquals(ifMatch, currentEtag)) {
                Map<String, Object> details = new LinkedHashMap<>();
                details.put("currentEffectiveVersionId", material.get("effective_version_id"));
                details.put("currentVersionStatus", version.get("status"));
                throw ApiException.conflict("STALE_PREVIEW",
                        "预览已过期，请刷新预览并重新确认后再发布。", details);
            }
            if (!"PENDING_PUBLISH".equals(version.get("status"))) {
                throw ApiException.conflict("VERSION_STATE_CONFLICT", "当前版本状态不可发布，请刷新后重试。");
            }
            if (!"PUBLISHED".equals(material.get("status")) && !"UNPUBLISHED".equals(material.get("status"))) {
                throw ApiException.conflict("MATERIAL_STATE_CONFLICT", "资料当前状态不可发布。");
            }
            if (!"ACTIVE".equals(Db.str(lockedCourse, "status"))) throw ApiException.courseDisabled();
            if (views.hasActiveTask(versionId)) {
                throw ApiException.conflict("VERSION_STATE_CONFLICT", "版本仍有进行中的入库任务，暂不可发布。");
            }
            String activeSpace = views.activeEmbeddingSpaceId();
            String versionSpace = Db.str(version, "embedding_space_id");
            if (versionSpace == null || !versionSpace.equals(activeSpace)) {
                throw ApiException.conflict("VERSION_STATE_CONFLICT", "索引空间已变化，请重新构建后再发布。");
            }
            int warningCount = Db.integer(version, "warning_count", 0);
            boolean hasWarnings = warningCount > 0 || !views.warnings(version).isEmpty();
            if (hasWarnings && !acknowledgeWarnings) {
                throw ApiException.unprocessable("WARNINGS_NOT_ACKNOWLEDGED",
                        "该版本存在解析警告，请先在预览中核对并确认后再发布。");
            }

            String now = Times.now();
            String previous = Db.str(material, "effective_version_id");
            if (previous != null && !previous.equals(versionId)) {
                db.update("UPDATE material_version SET status = 'SUPERSEDED', superseded_at = ?, updated_at = ?, "
                                + "row_version = row_version + 1 WHERE id = ? AND status = 'PUBLISHED'",
                        now, now, previous);
            }
            int n = db.update("UPDATE material_version SET status = 'PUBLISHED', published_by = ?, published_at = ?, "
                            + "updated_at = ?, row_version = row_version + 1 WHERE id = ? AND status = 'PENDING_PUBLISH'",
                    actor.userId(), now, now, versionId);
            if (n != 1) throw ApiException.conflict("VERSION_STATE_CONFLICT", "版本状态已变化，请刷新后重试。");
            db.update("UPDATE material SET status = 'PUBLISHED', effective_version_id = ?, "
                            + "row_version = row_version + 1, updated_at = ? WHERE id = ?",
                    versionId, now, materialId);

            Map<String, Object> meta = new LinkedHashMap<>();
            meta.put("materialId", materialId);
            meta.put("versionId", versionId);
            meta.put("versionNo", Db.integer(version, "version_no", 0));
            meta.put("previousEffectiveVersionId", previous);
            meta.put("newEffectiveVersionId", versionId);
            meta.put("warningCount", warningCount);
            meta.put("warningsAcknowledged", hasWarnings && acknowledgeWarnings);
            auditService.success("VERSION_PUBLISHED", "COURSE", "VERSION", versionId, courseId, meta);

            Map<String, Object> mRow = db.one("SELECT * FROM material WHERE id = ?", materialId);
            Map<String, Object> vRow = db.one("SELECT * FROM material_version WHERE id = ?", versionId);
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("material", views.materialSummary(mRow, true));
            out.put("version", views.versionDetail(vRow, mRow, Db.str(lockedCourse, "status")));
            out.put("previousEffectiveVersionId", previous);
            return out;
        });
    }

    // ================================================================== E10

    public Map<String, Object> retryVersion(String versionId) {
        Map<String, Object> version0 = access.requireVersionForTeacher(versionId);
        AuthContext.AuthUser actor = access.actor();
        rateLimitWrite(actor);
        String materialId = Db.str(version0, "material_id");
        Map<String, Object> m0 = db.one("SELECT course_id FROM material WHERE id = ?", materialId);
        if (m0 == null) throw ContentConstants.versionNotFound();
        String courseId = Db.str(m0, "course_id");
        String[] createdTask = new String[1];

        Map<String, Object> out = tx.execute(st -> {
            Map<String, Object> lockedCourse = db.one("SELECT * FROM course WHERE id = ? FOR UPDATE", courseId);
            access.requireTeacher(courseId);
            Map<String, Object> material = db.one("SELECT * FROM material WHERE id = ? FOR UPDATE", materialId);
            if (material == null || material.get("deleted_at") != null) throw ContentConstants.versionNotFound();
            Map<String, Object> version = db.one("SELECT * FROM material_version WHERE id = ? FOR UPDATE", versionId);
            if (version == null || version.get("deleted_at") != null) throw ContentConstants.versionNotFound();
            if ("WITHDRAWN".equals(material.get("status"))) {
                throw ApiException.conflict("MATERIAL_WITHDRAWN", "资料已撤回，无法重试版本。");
            }
            if (!"ACTIVE".equals(Db.str(lockedCourse, "status"))) throw ApiException.courseDisabled();
            if (!"FAILED".equals(version.get("status"))) {
                throw ApiException.conflict("VERSION_NOT_RETRYABLE", "仅失败的版本可以重试。");
            }
            Integer latestNo = db.scalar(
                    "SELECT MAX(version_no) FROM material_version WHERE material_id = ? AND deleted_at IS NULL",
                    Integer.class, materialId);
            if (latestNo == null || latestNo.intValue() != Db.integer(version, "version_no", -1)) {
                throw ApiException.conflict("VERSION_NOT_RETRYABLE", "仅资料的最新版本可以重试。");
            }
            String failureCode = Db.str(version, "failure_code");
            boolean retryable = Db.bool(version, "retryable") && failureCode != null
                    && !ContentConstants.NON_RETRYABLE_FAILURES.contains(failureCode);
            if (!retryable) {
                throw ApiException.conflict("TASK_NOT_RETRYABLE",
                        "该失败原因不支持重试，请删除失败版本后重新上传。");
            }
            long activeDrafts = db.count(
                    "SELECT COUNT(*) FROM material_version WHERE material_id = ? AND deleted_at IS NULL "
                            + "AND status IN ('PENDING','PROCESSING','PENDING_PUBLISH')", materialId);
            long activeTasks = db.count(
                    "SELECT COUNT(*) FROM ingest_task WHERE version_id IN "
                            + "(SELECT id FROM material_version WHERE material_id = ? AND deleted_at IS NULL) "
                            + "AND status IN ('QUEUED','RUNNING')", materialId);
            if (activeDrafts > 0 || activeTasks > 0) {
                throw ApiException.conflict("VERSION_STATE_CONFLICT",
                        "资料仍有其他进行中的版本或任务，暂不可重试。");
            }
            Integer maxAttempt = db.scalar("SELECT MAX(attempt_no) FROM ingest_task WHERE version_id = ?",
                    Integer.class, versionId);
            int attemptNo = (maxAttempt == null ? 0 : maxAttempt) + 1;
            String taskId = Ids.newId();
            String buildId = Ids.newId();
            String requestId = RequestContext.requireRequestId();
            String now = Times.now();
            db.update("DELETE FROM version_chunk WHERE version_id = ?", versionId);
            db.update("UPDATE material_version SET status = 'PENDING', failure_code = NULL, failure_stage = NULL, "
                            + "retryable = 0, processed_at = NULL, processing_started_at = NULL, warnings_json = '[]', "
                            + "warning_count = 0, warning_digest = '', chunk_count = 0, extracted_char_count = 0, "
                            + "index_build_id = NULL, embedding_space_id = NULL, preview_revision = preview_revision + 1, "
                            + "retry_count = retry_count + 1, updated_at = ?, row_version = row_version + 1 WHERE id = ?",
                    now, versionId);
            insertTask(taskId, versionId, attemptNo, buildId, requestId, actor.userId(), now);
            db.update("UPDATE material SET updated_at = ?, row_version = row_version + 1 WHERE id = ?",
                    now, materialId);

            Map<String, Object> meta = new LinkedHashMap<>();
            meta.put("materialId", materialId);
            meta.put("versionId", versionId);
            meta.put("versionNo", Db.integer(version, "version_no", 0));
            meta.put("attemptNo", attemptNo);
            meta.put("previousFailureCode", failureCode);
            auditService.success("VERSION_RETRY_REQUESTED", "COURSE", "VERSION", versionId, courseId, meta);

            Map<String, Object> mRow = db.one("SELECT * FROM material WHERE id = ?", materialId);
            Map<String, Object> vRow = db.one("SELECT * FROM material_version WHERE id = ?", versionId);
            Map<String, Object> tRow = db.one("SELECT * FROM ingest_task WHERE id = ?", taskId);
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("version", views.versionDetail(vRow, mRow, Db.str(lockedCourse, "status")));
            result.put("task", taskView(tRow, vRow, mRow));
            createdTask[0] = taskId;
            return result;
        });
        ingestWorker.wake(createdTask[0]);
        return out;
    }

    // ================================================================== E11

    public void deleteVersion(String versionId, String confirm) {
        if (confirm == null || !confirm.equals(versionId)) throw ContentConstants.confirmationRequired();
        Map<String, Object> version0 = access.requireVersionForTeacher(versionId);
        AuthContext.AuthUser actor = access.actor();
        rateLimitWrite(actor);
        String materialId = Db.str(version0, "material_id");
        Map<String, Object> m0 = db.one("SELECT course_id FROM material WHERE id = ?", materialId);
        if (m0 == null) throw ContentConstants.versionNotFound();
        String courseId = Db.str(m0, "course_id");
        String[] storageKey = new String[1];
        String now = Times.now();

        tx.executeWithoutResult(st -> {
            db.one("SELECT * FROM course WHERE id = ? FOR UPDATE", courseId);
            access.requireTeacher(courseId);
            Map<String, Object> material = db.one("SELECT * FROM material WHERE id = ? FOR UPDATE", materialId);
            if (material == null || material.get("deleted_at") != null) throw ContentConstants.versionNotFound();
            Map<String, Object> version = db.one("SELECT * FROM material_version WHERE id = ? FOR UPDATE", versionId);
            if (version == null || version.get("deleted_at") != null) throw ContentConstants.versionNotFound();
            String status = Db.str(version, "status");
            if (versionId.equals(material.get("effective_version_id"))
                    || "PUBLISHED".equals(status) || "SUPERSEDED".equals(status)
                    || !ContentConstants.DELETABLE_VERSION_STATUSES.contains(status)) {
                throw ApiException.conflict("VERSION_NOT_DELETABLE",
                        "已发布、已替代或当前生效的版本不可删除。");
            }
            db.update("UPDATE ingest_task SET status = 'CANCELLED', finished_at = ?, updated_at = ?, "
                            + "lease_owner = NULL, lease_token = NULL, lease_expires_at = NULL "
                            + "WHERE version_id = ? AND status IN ('QUEUED','RUNNING')",
                    now, now, versionId);
            if ("PENDING".equals(status) || "PROCESSING".equals(status) || "PENDING_PUBLISH".equals(status)) {
                db.update("UPDATE material_version SET status = 'CANCELLED', cancelled_at = ?, deleted_at = ?, "
                                + "updated_at = ?, row_version = row_version + 1 WHERE id = ?",
                        now, now, now, versionId);
            } else {
                db.update("UPDATE material_version SET deleted_at = ?, updated_at = ?, "
                        + "row_version = row_version + 1 WHERE id = ?", now, now, versionId);
            }
            db.update("DELETE FROM version_chunk WHERE version_id = ?", versionId);
            db.update("UPDATE material SET updated_at = ?, row_version = row_version + 1 WHERE id = ?",
                    now, materialId);
            storageKey[0] = Db.str(version, "storage_key");
            insertPurge("MATERIAL_VERSION", versionId, RequestContext.requireRequestId(), now);

            Map<String, Object> meta = new LinkedHashMap<>();
            meta.put("materialId", materialId);
            meta.put("versionId", versionId);
            meta.put("versionNo", Db.integer(version, "version_no", 0));
            meta.put("previousStatus", status);
            auditService.success("VERSION_DELETED", "COURSE", "VERSION", versionId, courseId, meta);
        });
        fileStorage.deleteQuietly(storageKey[0]);
    }

    // ================================================================== E12

    public Map<String, Object> withdraw(String materialId) {
        Map<String, Object> material0 = access.requireMaterialForTeacher(materialId);
        AuthContext.AuthUser actor = access.actor();
        rateLimitWrite(actor);
        String courseId = Db.str(material0, "course_id");

        return tx.execute(st -> {
            Map<String, Object> lockedCourse = db.one("SELECT * FROM course WHERE id = ? FOR UPDATE", courseId);
            access.requireTeacher(courseId);
            Map<String, Object> material = db.one("SELECT * FROM material WHERE id = ? FOR UPDATE", materialId);
            if (material == null || material.get("deleted_at") != null) {
                throw ContentConstants.materialNotFound();
            }
            if ("WITHDRAWN".equals(material.get("status"))) {
                // Natural idempotency: repeat of the same-state request returns the current result
                // without writing a second audit event.
                return actionResponse(material, List.of());
            }
            if (!"PUBLISHED".equals(material.get("status"))) {
                throw ApiException.conflict("MATERIAL_NOT_WITHDRAWABLE", "仅已发布的资料可以撤回。");
            }
            String now = Times.now();
            db.update("UPDATE material SET status = 'WITHDRAWN', withdrawn_at = ?, withdrawn_by = ?, "
                            + "restored_at = NULL, updated_at = ?, row_version = row_version + 1 WHERE id = ?",
                    now, actor.userId(), now, materialId);
            List<Map<String, Object>> drafts = db.list(
                    "SELECT * FROM material_version WHERE material_id = ? AND deleted_at IS NULL "
                            + "AND status IN ('PENDING','PROCESSING','PENDING_PUBLISH','FAILED') "
                            + "ORDER BY version_no ASC", materialId);
            List<Map<String, Object>> affected = new ArrayList<>();
            for (Map<String, Object> v : drafts) {
                String from = Db.str(v, "status");
                int n = db.update("UPDATE material_version SET status = 'CANCELLED', cancelled_at = ?, updated_at = ?, "
                                + "row_version = row_version + 1 WHERE id = ? AND status = ?",
                        now, now, v.get("id"), from);
                if (n == 1) {
                    Map<String, Object> a = new LinkedHashMap<>();
                    a.put("versionId", v.get("id"));
                    a.put("versionNo", Db.integer(v, "version_no", 0));
                    a.put("fromStatus", from);
                    a.put("toStatus", "CANCELLED");
                    affected.add(a);
                }
            }
            db.update("UPDATE ingest_task SET status = 'CANCELLED', finished_at = ?, updated_at = ?, "
                            + "lease_owner = NULL, lease_token = NULL, lease_expires_at = NULL "
                            + "WHERE status IN ('QUEUED','RUNNING') AND version_id IN "
                            + "(SELECT id FROM material_version WHERE material_id = ?)", now, now, materialId);

            Map<String, Object> meta = new LinkedHashMap<>();
            meta.put("materialId", materialId);
            meta.put("effectiveVersionId", material.get("effective_version_id"));
            meta.put("affectedVersionCount", affected.size());
            auditService.success("MATERIAL_WITHDRAWN", "COURSE", "MATERIAL", materialId, courseId, meta);

            Map<String, Object> fresh = db.one("SELECT * FROM material WHERE id = ?", materialId);
            return actionResponse(fresh, affected);
        });
    }

    // ================================================================== E13

    public Map<String, Object> restore(String materialId) {
        Map<String, Object> material0 = access.requireMaterialForTeacher(materialId);
        AuthContext.AuthUser actor = access.actor();
        rateLimitWrite(actor);
        String courseId = Db.str(material0, "course_id");

        return tx.execute(st -> {
            db.one("SELECT * FROM course WHERE id = ? FOR UPDATE", courseId);
            access.requireTeacher(courseId);
            Map<String, Object> material = db.one("SELECT * FROM material WHERE id = ? FOR UPDATE", materialId);
            if (material == null || material.get("deleted_at") != null) {
                throw ContentConstants.materialNotFound();
            }
            if ("PUBLISHED".equals(material.get("status"))) {
                // Natural idempotency: same-state repeat returns the current result, no new audit.
                return actionResponse(material, List.of());
            }
            if (!"WITHDRAWN".equals(material.get("status"))) {
                throw ApiException.conflict("MATERIAL_NOT_RESTORABLE", "仅已撤回的资料可以恢复。");
            }
            String effectiveId = Db.str(material, "effective_version_id");
            Map<String, Object> effective = effectiveId == null ? null : db.one(
                    "SELECT * FROM material_version WHERE id = ? AND material_id = ? AND deleted_at IS NULL",
                    effectiveId, materialId);
            if (effective == null || !"PUBLISHED".equals(effective.get("status"))) {
                throw ApiException.conflict("MATERIAL_STATE_CONFLICT", "生效版本不可用，无法恢复资料。");
            }
            String now = Times.now();
            db.update("UPDATE material SET status = 'PUBLISHED', restored_at = ?, updated_at = ?, "
                    + "row_version = row_version + 1 WHERE id = ?", now, now, materialId);
            Map<String, Object> meta = new LinkedHashMap<>();
            meta.put("materialId", materialId);
            meta.put("effectiveVersionId", effectiveId);
            auditService.success("MATERIAL_RESTORED", "COURSE", "MATERIAL", materialId, courseId, meta);
            return actionResponse(db.one("SELECT * FROM material WHERE id = ?", materialId), List.of());
        });
    }

    // ================================================================== E14

    public void deleteMaterial(String materialId, String confirm) {
        if (confirm == null || !confirm.equals(materialId)) throw ContentConstants.confirmationRequired();
        Map<String, Object> material0 = access.requireMaterialForTeacher(materialId);
        AuthContext.AuthUser actor = access.actor();
        rateLimitWrite(actor);
        String courseId = Db.str(material0, "course_id");
        String now = Times.now();
        List<String> storageKeys = new ArrayList<>();

        tx.executeWithoutResult(st -> {
            db.one("SELECT * FROM course WHERE id = ? FOR UPDATE", courseId);
            access.requireTeacher(courseId);
            Map<String, Object> material = db.one("SELECT * FROM material WHERE id = ? FOR UPDATE", materialId);
            if (material == null || material.get("deleted_at") != null) {
                throw ContentConstants.materialNotFound();
            }
            List<Map<String, Object>> versions = db.list(
                    "SELECT * FROM material_version WHERE material_id = ? ORDER BY version_no ASC", materialId);
            for (Map<String, Object> v : versions) {
                String key = Db.str(v, "storage_key");
                if (key != null) storageKeys.add(key);
            }
            db.update("UPDATE ingest_task SET status = 'CANCELLED', finished_at = ?, updated_at = ?, "
                            + "lease_owner = NULL, lease_token = NULL, lease_expires_at = NULL "
                            + "WHERE status IN ('QUEUED','RUNNING') AND version_id IN "
                            + "(SELECT id FROM material_version WHERE material_id = ?)", now, now, materialId);
            db.update("UPDATE material_version SET status = 'CANCELLED', cancelled_at = ?, updated_at = ?, "
                            + "row_version = row_version + 1 WHERE material_id = ? AND deleted_at IS NULL "
                            + "AND status IN ('PENDING','PROCESSING','PENDING_PUBLISH','FAILED')",
                    now, now, materialId);
            db.update("DELETE FROM version_chunk WHERE version_id IN "
                    + "(SELECT id FROM material_version WHERE material_id = ?)", materialId);
            db.update("UPDATE material SET status = 'DELETED', deleted_at = ?, deleted_by = ?, "
                            + "effective_version_id = NULL, updated_at = ?, row_version = row_version + 1 WHERE id = ?",
                    now, actor.userId(), now, materialId);
            // Minimal cross-module collaboration: attempts that cited this material are redacted
            // immediately; QA read paths also compute visibility dynamically from material status.
            db.update("UPDATE qa_attempt SET answer_markdown = NULL, draft_markdown = NULL, redacted_at = ?, "
                            + "redaction_reason = 'SOURCE_DELETED', updated_at = ?, row_version = row_version + 1 "
                            + "WHERE redacted_at IS NULL AND id IN "
                            + "(SELECT DISTINCT attempt_id FROM qa_citation WHERE material_id = ?)",
                    now, now, materialId);
            insertPurge("MATERIAL", materialId, RequestContext.requireRequestId(), now);

            Map<String, Object> meta = new LinkedHashMap<>();
            meta.put("previousStatus", material.get("status"));
            meta.put("effectiveVersionId", material.get("effective_version_id"));
            meta.put("versionCount", versions.size());
            auditService.success("MATERIAL_DELETED", "COURSE", "MATERIAL", materialId, courseId, meta);
        });
        for (String key : storageKeys) fileStorage.deleteQuietly(key);
    }

    // ================================================================== helpers

    private Map<String, Object> actionResponse(Map<String, Object> material, List<Map<String, Object>> affected) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("material", views.materialSummary(material, true));
        out.put("effectiveVersionId", material.get("effective_version_id"));
        out.put("affectedVersions", affected);
        out.put("withdrawnAt", material.get("withdrawn_at"));
        out.put("restoredAt", material.get("restored_at"));
        return out;
    }

    private Map<String, Object> taskView(Map<String, Object> task, Map<String, Object> version,
                                         Map<String, Object> material) {
        if (task == null) return null;
        Map<String, Object> row = new LinkedHashMap<>(task);
        row.put("version_no", version.get("version_no"));
        row.put("material_id", material.get("id"));
        row.put("material_title", material.get("title"));
        row.put("course_id", material.get("course_id"));
        return views.teacherTaskView(row);
    }

    private Map<String, Object> reusedResponse(Map<String, Object> match, Map<String, Object> material,
                                               String courseStatus) {
        String versionId = Db.str(match, "version_id");
        Map<String, Object> version = db.one("SELECT * FROM material_version WHERE id = ?", versionId);
        if (version == null) throw ContentConstants.versionNotFound();
        Map<String, Object> task = db.one(
                "SELECT * FROM ingest_task WHERE version_id = ? ORDER BY attempt_no DESC, id DESC LIMIT 1", versionId);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("reused", true);
        out.put("material", views.materialSummary(material, true));
        out.put("version", views.versionDetail(version, material, courseStatus));
        out.put("task", taskView(task, version, material));
        return out;
    }

    private List<Map<String, Object>> duplicateMatches(String courseId, String kbId, String sha256,
                                                       String targetMaterialId) {
        List<Map<String, Object>> matches = db.list(
                "SELECT v.id AS version_id, v.version_no, v.status AS version_status, v.failure_code, "
                        + "v.retryable, v.material_id, m.title, m.kb_id "
                        + "FROM material_version v JOIN material m ON m.id = v.material_id "
                        + "WHERE m.course_id = ? AND m.kb_id = ? AND m.deleted_at IS NULL "
                        + "AND m.status <> 'DELETED' AND v.deleted_at IS NULL AND v.status <> 'CANCELLED' "
                        + "AND v.sha256 = ? ORDER BY v.version_no DESC, v.id DESC",
                courseId, kbId, sha256);
        matches.sort(Comparator.comparingInt((Map<String, Object> x) ->
                        targetMaterialId != null && targetMaterialId.equals(x.get("material_id")) ? 0 : 1)
                .thenComparingInt(x -> -Db.integer(x, "version_no", 0)));
        return matches;
    }

    private static Map<String, Object> pickReusable(List<Map<String, Object>> matches, String materialId) {
        for (Map<String, Object> match : matches) {
            if (materialId.equals(match.get("material_id"))
                    && ContentConstants.REUSABLE_STATUSES.contains(Db.str(match, "version_status"))) {
                return match;
            }
        }
        return null;
    }

    private static Map<String, Object> pickConflict(List<Map<String, Object>> matches, String materialId) {
        for (Map<String, Object> match : matches) {
            if (materialId != null && materialId.equals(match.get("material_id"))) return match;
        }
        return matches.get(0);
    }

    private static Map<String, Object> duplicateDetails(Map<String, Object> match, String targetMaterialId) {
        String existingMaterialId = Db.str(match, "material_id");
        String status = Db.str(match, "version_status");
        String suggestion;
        if (targetMaterialId == null || !targetMaterialId.equals(existingMaterialId)) {
            suggestion = "USE_EXISTING_MATERIAL";
        } else if ("FAILED".equals(status) && Db.bool(match, "retryable")
                && !ContentConstants.NON_RETRYABLE_FAILURES.contains(Db.str(match, "failure_code"))) {
            suggestion = "RETRY_FAILED_VERSION";
        } else {
            suggestion = "UPLOAD_REVISED_FILE";
        }
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("existingMaterialId", existingMaterialId);
        details.put("existingVersionId", match.get("version_id"));
        details.put("existingVersionNo", Db.integer(match, "version_no", 0));
        details.put("status", status);
        details.put("title", match.get("title"));
        details.put("suggestion", suggestion);
        // Alias kept for the design-report wording of the same detail.
        details.put("versionId", match.get("version_id"));
        return details;
    }

    private MultipartFile singleFile(MultipartHttpServletRequest request) {
        Map<String, MultipartFile> files = request.getFileMap();
        if (files.isEmpty()) throw Validate.fail("file", "REQUIRED", "请选择要上传的文件。");
        if (files.size() > 1 || request.getFiles("file").size() > 1) {
            throw Validate.fail("file", "INVALID", "一次仅支持上传一个文件。");
        }
        MultipartFile file = request.getFile("file");
        if (file == null) throw Validate.fail("file", "REQUIRED", "请选择要上传的文件。");
        return file;
    }

    private PreparedUpload prepareUpload(MultipartFile file, String failureAction, String courseId,
                                         String materialId) {
        String safeName = Text.stripPathAndControl(file.getOriginalFilename());
        FileKind kind = FileKind.fromFilename(safeName);
        if (kind == null) {
            auditUploadFailure(failureAction, courseId, materialId, "FILE_TYPE_UNSUPPORTED", null, file.getSize());
            throw ApiException.unsupportedMedia("FILE_TYPE_UNSUPPORTED",
                    "仅支持上传 PDF、DOCX、PPTX、TXT 与 Markdown 文件。");
        }
        if (file.getSize() > props.upload.maxBytes) {
            auditUploadFailure(failureAction, courseId, materialId, "FILE_TOO_LARGE", kind, file.getSize());
            throw ApiException.tooLarge("FILE_TOO_LARGE", "文件超过 50 MiB 限制。");
        }
        if (file.getSize() == 0) {
            auditUploadFailure(failureAction, courseId, materialId, "FILE_EMPTY", kind, 0L);
            throw ApiException.unprocessable("FILE_EMPTY", "文件内容为空，无法上传。");
        }
        byte[] bytes;
        try {
            bytes = file.getBytes();
        } catch (IOException e) {
            throw ApiException.badRequest("BAD_REQUEST", "上传内容读取失败，请重试。");
        }
        try {
            UploadInspect inspect = DocumentInspector.inspect(safeName, bytes, props.upload.maxBytes,
                    props.upload.maxPages, props.upload.maxChars);
            return new PreparedUpload(inspect, bytes);
        } catch (ApiException e) {
            auditUploadFailure(failureAction, courseId, materialId, e.code(), kind, bytes.length);
            throw e;
        }
    }

    private void auditUploadFailure(String action, String courseId, String materialId, String errorCode,
                                    FileKind kind, long sizeBytes) {
        Map<String, Object> meta = new LinkedHashMap<>();
        meta.put("errorCode", errorCode);
        if (kind != null) meta.put("fileType", kind.name());
        meta.put("sizeBytes", sizeBytes);
        auditService.failure(action, "COURSE", "MATERIAL", materialId, courseId, errorCode, meta);
    }

    private void insertVersion(String versionId, String materialId, int versionNo, PreparedUpload prepared,
                               String status, String storageKey, String actorId, String now) {
        UploadInspect i = prepared.inspect();
        db.insert("INSERT INTO material_version (id,material_id,version_no,original_filename,file_type,mime_type,"
                        + "size_bytes,sha256,page_count,slide_count,extracted_char_count,status,chunk_count,warning_count,"
                        + "warnings_json,warning_digest,preview_revision,retryable,retry_count,storage_key,created_by,"
                        + "row_version,created_at,updated_at) "
                        + "VALUES (?,?,?,?,?,?,?,?,?,?,?,?,0,0,'[]','',1,0,0,?,?,1,?,?)",
                versionId, materialId, versionNo, i.originalFilename(), i.kind().name(), i.mimeType(),
                i.sizeBytes(), i.sha256(), i.pageCount(), i.slideCount(), 0, status, storageKey, actorId, now, now);
    }

    private void insertTask(String taskId, String versionId, int attemptNo, String buildId, String requestId,
                            String actorId, String now) {
        db.insert("INSERT INTO ingest_task (id,version_id,attempt_no,build_id,status,stage,progress,retryable,"
                        + "request_id,run_epoch,queued_at,created_by,created_at,updated_at) "
                        + "VALUES (?,?,?,?,'QUEUED','QUEUED',0,0,?,1,?,?,?,?)",
                taskId, versionId, attemptNo, buildId, requestId, now, actorId, now, now);
    }

    private void insertPurge(String targetType, String targetId, String requestId, String now) {
        db.insert("INSERT INTO purge_job (id,target_type,target_id,state,attempt_count,next_run_at,request_id,created_at) "
                        + "VALUES (?,?,?,'PENDING',0,?,?,?)",
                Ids.newId(), targetType, targetId, now, requestId, now);
    }

    private void rateLimitUpload(AuthContext.AuthUser actor) {
        rateLimiter.acquire("UPLOAD", actor.userId(), props.upload.limitPerHour, UPLOAD_WINDOW_SECONDS);
    }

    private void rateLimitWrite(AuthContext.AuthUser actor) {
        rateLimiter.acquire("WRITE", actor.userId(), WRITE_LIMIT, WRITE_WINDOW_SECONDS);
    }

    private static boolean parseAllowDuplicateTitle(String raw) {
        if (raw == null) return false;
        String v = raw.trim();
        if (v.isEmpty()) return false;
        if ("true".equals(v)) return true;
        if ("false".equals(v)) return false;
        throw Validate.fail("allowDuplicateTitle", "INVALID", "该字段仅接受 true 或 false。");
    }

    private static String trimToNull(String value) {
        if (value == null) return null;
        String t = value.trim();
        return t.isEmpty() ? null : t;
    }
}
