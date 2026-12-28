package cn.icla.content;

import cn.icla.audit.AuditQueryService;
import cn.icla.audit.AuditService;
import cn.icla.common.AuthContext;
import cn.icla.common.Db;
import cn.icla.common.Ids;
import cn.icla.common.PageArgs;
import cn.icla.common.PageResult;
import cn.icla.common.Times;
import cn.icla.common.Validate;
import cn.icla.service.AccessService;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Read endpoints E1, E3, E5, E7, E8, E15, E16, E17. */
@Service
public class ContentQueryService {
    private static final String FILE_TYPE_EXPR = "COALESCE("
            + "(SELECT ef.file_type FROM material_version ef WHERE ef.id = m.effective_version_id), "
            + "(SELECT lv.file_type FROM material_version lv WHERE lv.material_id = m.id AND lv.deleted_at IS NULL "
            + "ORDER BY lv.version_no DESC LIMIT 1), "
            + "(SELECT av.file_type FROM material_version av WHERE av.material_id = m.id "
            + "ORDER BY av.version_no DESC LIMIT 1))";

    private final Db db;
    private final AccessService access;
    private final AuditService auditService;
    private final AuditQueryService auditQueryService;
    private final ContentViews views;

    public ContentQueryService(Db db, AccessService access, AuditService auditService,
                               AuditQueryService auditQueryService, ContentViews views) {
        this.db = db;
        this.access = access;
        this.auditService = auditService;
        this.auditQueryService = auditQueryService;
        this.views = views;
    }

    // ------------------------------------------------------------------ E1

    public PageResult<Map<String, Object>> listMaterials(String courseId, Map<String, String> params) {
        Map<String, Object> course = access.requireMember(courseId);
        boolean teacher = "TEACHER".equals(course.get("member_role"));

        String status = trimToNull(params.get("status"));
        if (teacher) {
            if (status != null && !ContentConstants.TEACHER_MATERIAL_FILTERS.contains(status)) {
                throw Validate.fail("status", "INVALID", "不支持的资料状态筛选。");
            }
        } else if (status != null && !"PUBLISHED".equals(status)) {
            throw Validate.fail("status", "INVALID", "学生仅可查询已发布资料。");
        }
        String fileType = Validate.queryEnum(params, "fileType", ContentConstants.FILE_TYPES);
        String keyword = Validate.keyword(params);
        String kbRaw = trimToNull(params.get("kbId"));
        String kbId = null;
        if (kbRaw != null) {
            kbId = Ids.uuidOrNull(kbRaw);
            if (kbId == null) throw Validate.fail("kbId", "INVALID", "知识库 ID 必须为合法 UUID。");
        }
        PageArgs page = Validate.page(params, 20, 100);

        StringBuilder where = new StringBuilder(
                " FROM material m WHERE m.course_id = ? AND m.deleted_at IS NULL AND m.status <> 'DELETED'");
        List<Object> args = new ArrayList<>();
        args.add(courseId);
        if (!teacher) {
            where.append(" AND m.status = 'PUBLISHED' AND m.effective_version_id IS NOT NULL");
        } else if (status != null) {
            where.append(" AND m.status = ?");
            args.add(status);
        }
        if (kbId != null) {
            where.append(" AND m.kb_id = ?");
            args.add(kbId);
        }
        if (fileType != null) {
            where.append(" AND ").append(FILE_TYPE_EXPR).append(" = ?");
            args.add(fileType);
        }
        if (keyword != null) {
            where.append(" AND LOWER(m.title) LIKE ? ESCAPE '!'");
            args.add("%" + escapeLike(keyword.toLowerCase(Locale.ROOT)) + "%");
        }

        long total = db.count("SELECT COUNT(*)" + where, args.toArray());
        List<Object> pageArgs = new ArrayList<>(args);
        pageArgs.add(page.pageSize());
        pageArgs.add(page.offset());
        List<Map<String, Object>> rows = db.list(
                "SELECT m.*" + where + " ORDER BY m.updated_at DESC, m.id DESC LIMIT ? OFFSET ?",
                pageArgs.toArray());
        List<Map<String, Object>> items = views.materialSummaries(rows, teacher);
        return PageResult.of(items, page.page(), page.pageSize(), total);
    }

    // ------------------------------------------------------------------ E3

    public Map<String, Object> materialDetail(String materialId) {
        Map<String, Object> material = access.requireMaterialForMember(materialId);
        String courseId = Db.str(material, "course_id");
        Map<String, Object> course = access.requireMember(courseId);
        boolean teacher = "TEACHER".equals(course.get("member_role"));
        if (!teacher && (material.get("effective_version_id") == null
                || !"PUBLISHED".equals(material.get("status")))) {
            throw ContentConstants.materialNotFound();
        }
        return views.materialSummary(material, teacher);
    }

    // ------------------------------------------------------------------ E5

    public Map<String, Object> materialVersions(String materialId) {
        Map<String, Object> material = access.requireMaterialForTeacher(materialId);
        Map<String, Object> course = passedCourse(material);
        String courseStatus = Db.str(course, "status");
        List<Map<String, Object>> rows = db.list(
                "SELECT * FROM material_version WHERE material_id = ? AND deleted_at IS NULL "
                        + "ORDER BY version_no DESC, id DESC", materialId);
        List<Map<String, Object>> items = new ArrayList<>(rows.size());
        for (Map<String, Object> v : rows) {
            items.add(views.versionDetail(v, material, courseStatus));
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("items", items);
        return out;
    }

    // ------------------------------------------------------------------ E7

    public Map<String, Object> versionDetail(String versionId) {
        Map<String, Object> version = access.requireVersionForTeacher(versionId);
        Map<String, Object> material = passedMaterial(version);
        Map<String, Object> course = passedCourse(version);
        return views.versionDetail(version, material, Db.str(course, "status"));
    }

    // ------------------------------------------------------------------ E8

    public ResponseEntity<Map<String, Object>> preview(String versionId, Map<String, String> params) {
        Map<String, Object> version = access.requireVersionForTeacher(versionId);
        PageArgs page = Validate.page(params, 20, 100);
        Map<String, Object> material = passedMaterial(version);
        Map<String, Object> course = passedCourse(version);
        String courseStatus = Db.str(course, "status");
        String materialId = Db.str(material, "id");
        String kbId = Db.str(material, "kb_id");
        String kbName = "";
        Map<String, Object> kb = db.one("SELECT name FROM knowledge_base WHERE id = ?", kbId);
        if (kb != null && kb.get("name") != null) kbName = Db.str(kb, "name");

        ContentViews.Publishability publishability = views.publishability(version, material, courseStatus);
        Map<String, Object> versionView = views.versionDetail(version, material, courseStatus, publishability);
        List<Map<String, Object>> warnings = views.warnings(version);
        int warningCount = Db.integer(version, "warning_count", warnings.size());
        String effectiveVersionId = Db.str(material, "effective_version_id");
        int previewRevision = Db.integer(version, "preview_revision", 1);

        PageResult<Map<String, Object>> chunks;
        String indexBuildId = Db.str(version, "index_build_id");
        if (indexBuildId == null) {
            chunks = PageResult.of(List.of(), page.page(), page.pageSize(), 0);
        } else {
            long total = db.count("SELECT COUNT(*) FROM version_chunk WHERE version_id = ? AND index_build_id = ?",
                    versionId, indexBuildId);
            List<Map<String, Object>> rows = db.list(
                    "SELECT * FROM version_chunk WHERE version_id = ? AND index_build_id = ? "
                            + "ORDER BY chunk_no ASC LIMIT ? OFFSET ?",
                    versionId, indexBuildId, page.pageSize(), page.offset());
            List<Map<String, Object>> items = new ArrayList<>(rows.size());
            for (Map<String, Object> row : rows) items.add(views.chunkPreview(row));
            chunks = PageResult.of(items, page.page(), page.pageSize(), total);
        }

        String etag = PreviewEtag.quoted(versionId, Db.str(version, "sha256"), previewRevision,
                Db.str(version, "warning_digest"), effectiveVersionId, Db.str(material, "status"));

        Map<String, Object> materialView = new LinkedHashMap<>();
        materialView.put("id", material.get("id"));
        materialView.put("title", material.get("title"));
        materialView.put("kbId", material.get("kb_id"));
        materialView.put("kbName", kbName);
        materialView.put("status", material.get("status"));

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("version", versionView);
        body.put("material", materialView);
        body.put("effectiveVersionId", effectiveVersionId);
        body.put("previewRevision", previewRevision);
        body.put("warnings", warnings);
        body.put("warningCount", warningCount);
        body.put("canPublish", publishability.canPublish());
        body.put("blockingReasons", publishability.blockingReasons());
        body.put("chunks", chunks);

        Map<String, Object> meta = new LinkedHashMap<>();
        meta.put("materialId", materialId);
        meta.put("versionNo", Db.integer(version, "version_no", 0));
        meta.put("page", page.page());
        meta.put("pageSize", page.pageSize());
        auditService.success("VERSION_PREVIEWED", "COURSE", "VERSION", versionId,
                Db.str(material, "course_id"), meta);

        return ResponseEntity.ok()
                .header("ETag", etag)
                .header("Cache-Control", "no-store")
                .body(body);
    }

    // ------------------------------------------------------------------ E15

    public PageResult<Map<String, Object>> listTasks(String courseId, Map<String, String> params) {
        access.requireTeacher(courseId);
        PageArgs page = Validate.page(params, 20, 100);
        String status = Validate.queryEnum(params, "status", ContentConstants.TASK_STATUSES);
        String stage = Validate.queryEnum(params, "stage", ContentConstants.TASK_STAGES);
        String materialId = uuidParam(params, "materialId");
        String versionId = uuidParam(params, "versionId");
        Instant createdFrom = timeParam(params, "createdFrom");
        Instant createdTo = timeParam(params, "createdTo");
        if (createdFrom != null && createdTo != null && createdFrom.isAfter(createdTo)) {
            throw Validate.fail("createdFrom", "INVALID", "开始时间不能晚于结束时间。");
        }

        StringBuilder where = new StringBuilder(
                " FROM ingest_task t JOIN material_version v ON v.id = t.version_id "
                        + "JOIN material m ON m.id = v.material_id "
                        + "WHERE m.course_id = ? AND m.deleted_at IS NULL AND m.status <> 'DELETED' "
                        + "AND v.deleted_at IS NULL");
        List<Object> args = new ArrayList<>();
        args.add(courseId);
        if (status != null) {
            where.append(" AND t.status = ?");
            args.add(status);
        }
        if (stage != null) {
            where.append(" AND t.stage = ?");
            args.add(stage);
        }
        if (materialId != null) {
            where.append(" AND m.id = ?");
            args.add(materialId);
        }
        if (versionId != null) {
            where.append(" AND t.version_id = ?");
            args.add(versionId);
        }
        if (createdFrom != null) {
            where.append(" AND t.created_at >= ?");
            args.add(Times.format(createdFrom));
        }
        if (createdTo != null) {
            where.append(" AND t.created_at <= ?");
            args.add(Times.format(createdTo));
        }

        long total = db.count("SELECT COUNT(*)" + where, args.toArray());
        List<Object> pageArgs = new ArrayList<>(args);
        pageArgs.add(page.pageSize());
        pageArgs.add(page.offset());
        List<Map<String, Object>> rows = db.list(
                "SELECT t.*, v.version_no AS version_no, m.id AS material_id, m.title AS material_title, "
                        + "m.course_id AS course_id" + where + " ORDER BY t.created_at DESC, t.id DESC LIMIT ? OFFSET ?",
                pageArgs.toArray());
        List<Map<String, Object>> items = new ArrayList<>(rows.size());
        for (Map<String, Object> row : rows) items.add(views.teacherTaskView(row));
        return PageResult.of(items, page.page(), page.pageSize(), total);
    }

    // ------------------------------------------------------------------ E16

    public Map<String, Object> taskDetail(String taskId) {
        AuthContext.AuthUser actor = AuthContext.require();
        String sql = "SELECT t.*, v.version_no AS version_no, m.id AS material_id, m.title AS material_title, "
                + "m.course_id AS course_id, m.deleted_at AS material_deleted_at, v.deleted_at AS version_deleted_at "
                + "FROM ingest_task t LEFT JOIN material_version v ON v.id = t.version_id "
                + "LEFT JOIN material m ON m.id = v.material_id WHERE t.id = ?";
        Map<String, Object> row = db.one(sql, taskId);
        if (row == null) throw ContentConstants.taskNotFound();
        if (actor.isAdmin()) {
            // Admin metadata view: readable for any task, never exposes material relation/title.
            return views.adminTaskView(row);
        }
        if (row.get("course_id") == null || row.get("material_deleted_at") != null
                || row.get("version_deleted_at") != null) {
            throw ContentConstants.taskNotFound();
        }
        access.requireTeacher(Db.str(row, "course_id"));
        return views.teacherTaskView(row);
    }

    // ------------------------------------------------------------------ E17

    public PageResult<Map<String, Object>> auditEvents(String courseId, Map<String, String> params) {
        access.requireTeacher(courseId);
        return auditQueryService.queryForCourse(courseId, params);
    }

    // ------------------------------------------------------------------ helpers

    @SuppressWarnings("unchecked")
    private static Map<String, Object> passedMaterial(Map<String, Object> versionOrMaterial) {
        Object m = versionOrMaterial.get("_material");
        return m instanceof Map<?, ?> map ? (Map<String, Object>) map : versionOrMaterial;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> passedCourse(Map<String, Object> row) {
        Object c = row.get("_course");
        return c instanceof Map<?, ?> map ? (Map<String, Object>) map : Map.of();
    }

    private static String trimToNull(String value) {
        if (value == null) return null;
        String t = value.trim();
        return t.isEmpty() ? null : t;
    }

    private static String uuidParam(Map<String, String> params, String name) {
        String raw = trimToNull(params.get(name));
        if (raw == null) return null;
        String id = Ids.uuidOrNull(raw);
        if (id == null) throw Validate.fail(name, "INVALID", "该参数必须为合法的 UUID。");
        return id;
    }

    private static Instant timeParam(Map<String, String> params, String name) {
        String raw = trimToNull(params.get(name));
        if (raw == null) return null;
        Instant instant = Times.parse(raw);
        if (instant == null) throw Validate.fail(name, "INVALID", "时间格式须为带时区的 ISO 8601。");
        return instant;
    }

    private static String escapeLike(String value) {
        return value.replace("!", "!!").replace("%", "!%").replace("_", "!_");
    }
}
