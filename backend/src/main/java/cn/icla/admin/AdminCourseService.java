package cn.icla.admin;

import cn.icla.admin.AdminDtos.AdminCourseDetail;
import cn.icla.admin.AdminDtos.AdminCourseSummary;
import cn.icla.admin.AdminDtos.KnowledgeBaseRef;
import cn.icla.admin.AdminDtos.TaskSummary;
import cn.icla.admin.AdminDtos.TeacherRef;
import cn.icla.audit.AuditService;
import cn.icla.common.ApiException;
import cn.icla.common.AuthContext;
import cn.icla.common.Db;
import cn.icla.common.Ids;
import cn.icla.common.PageArgs;
import cn.icla.common.PageResult;
import cn.icla.common.Times;
import cn.icla.common.Validate;
import cn.icla.service.AccessService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * B6-B8 course metadata governance. Admins may only read metadata and toggle the course status:
 * no material titles/bodies, no knowledge-base content, no invite/task/member changes and no
 * direct QA table writes here. QA stops active attempts by checking course status on its own.
 */
@Service
public class AdminCourseService {
    /** B6 counters: ACTIVE students, non-deleted knowledge bases, non-deleted materials. */
    private static final String SUMMARY_SELECT =
            "SELECT c.*, u.display_name AS teacher_display_name, "
                    + "(SELECT COUNT(*) FROM course_member m WHERE m.course_id = c.id "
                    + "AND m.member_role = 'STUDENT' AND m.status = 'ACTIVE') AS member_count, "
                    + "(SELECT COUNT(*) FROM knowledge_base k WHERE k.course_id = c.id "
                    + "AND k.deleted_at IS NULL) AS kb_count, "
                    + "(SELECT COUNT(*) FROM material mt WHERE mt.course_id = c.id "
                    + "AND mt.deleted_at IS NULL) AS material_count "
                    + "FROM course c LEFT JOIN app_user u ON u.id = c.teacher_id";

    private final Db db;
    private final AuditService audit;
    private final AccessService access;
    private final TransactionTemplate tx;

    public AdminCourseService(Db db, AuditService audit, AccessService access,
                              PlatformTransactionManager transactionManager) {
        this.db = db;
        this.audit = audit;
        this.access = access;
        this.tx = new TransactionTemplate(transactionManager);
    }

    // ------------------------------------------------------------------ B6

    public PageResult<AdminCourseSummary> list(Map<String, String> params) {
        access.requireAdmin();
        String status = Validate.queryEnum(params, "status", AdminValidation.COURSE_STATUSES);
        String keyword = Validate.keyword(params);
        PageArgs page = Validate.page(params, 20, 100);

        StringBuilder where = new StringBuilder(" WHERE 1=1");
        List<Object> args = new ArrayList<>();
        if (status != null) {
            where.append(" AND c.status = ?");
            args.add(status);
        }
        if (keyword != null) {
            where.append(" AND LOWER(c.name) LIKE ? ESCAPE '!'");
            args.add(AdminValidation.likePattern(keyword));
        }

        long total = db.count("SELECT COUNT(*) FROM course c" + where, args.toArray());
        List<Object> pageArgs = new ArrayList<>(args);
        pageArgs.add(page.pageSize());
        pageArgs.add(page.offset());
        List<Map<String, Object>> rows = db.list(
                SUMMARY_SELECT + where + " ORDER BY c.created_at DESC, c.id DESC LIMIT ? OFFSET ?",
                pageArgs.toArray());
        List<AdminCourseSummary> items = new ArrayList<>(rows.size());
        for (Map<String, Object> row : rows) items.add(toSummary(row));
        return PageResult.of(items, page.page(), page.pageSize(), total);
    }

    // ------------------------------------------------------------------ B7

    public AdminCourseDetail detail(String courseId) {
        access.requireAdmin();
        String id = canonicalCourseId(courseId);
        Map<String, Object> row = loadSummary(id);
        if (row == null) throw courseNotFound();
        AdminCourseSummary s = toSummary(row);

        // Knowledge-base names + non-deleted material counts only. No material titles or content.
        List<Map<String, Object>> kbRows = db.list(
                "SELECT k.id, k.name, (SELECT COUNT(*) FROM material m WHERE m.kb_id = k.id "
                        + "AND m.deleted_at IS NULL) AS material_count "
                        + "FROM knowledge_base k WHERE k.course_id = ? AND k.deleted_at IS NULL "
                        + "ORDER BY k.created_at ASC, k.id ASC", id);
        List<KnowledgeBaseRef> knowledgeBases = new ArrayList<>(kbRows.size());
        for (Map<String, Object> r : kbRows) {
            knowledgeBases.add(new KnowledgeBaseRef(Db.str(r, "id"), Db.str(r, "name"),
                    Db.longVal(r, "material_count")));
        }

        Map<String, Object> summary = db.one(
                "SELECT "
                        + "COALESCE(SUM(CASE WHEN t.status = 'QUEUED' THEN 1 ELSE 0 END), 0) AS queued, "
                        + "COALESCE(SUM(CASE WHEN t.status = 'RUNNING' THEN 1 ELSE 0 END), 0) AS running, "
                        + "COALESCE(SUM(CASE WHEN t.status = 'FAILED' THEN 1 ELSE 0 END), 0) AS failed "
                        + "FROM ingest_task t JOIN material_version v ON v.id = t.version_id "
                        + "JOIN material m ON m.id = v.material_id WHERE m.course_id = ?", id);
        TaskSummary taskSummary = new TaskSummary(
                Db.longVal(summary, "queued"), Db.longVal(summary, "running"), Db.longVal(summary, "failed"));

        return new AdminCourseDetail(s.id(), s.name(), s.description(), s.status(), s.teacher(),
                s.memberCount(), s.knowledgeBaseCount(), s.materialCount(), s.createdAt(), s.updatedAt(),
                s.disabledAt(), s.disabledReason(), knowledgeBases, taskSummary);
    }

    // ------------------------------------------------------------------ B8

    public AdminCourseSummary setStatus(String courseId, Map<String, Object> body) {
        access.requireAdmin();
        AuthContext.AuthUser actor = AuthContext.require();
        String targetStatus = AdminValidation.requiredStatus(body, "status", AdminValidation.COURSE_STATUSES);
        String reason = AdminValidation.optionalReason(body);
        String id = canonicalCourseId(courseId);

        return tx.execute(status -> {
            Map<String, Object> course = db.one("SELECT * FROM course WHERE id = ? FOR UPDATE", id);
            if (course == null) throw courseNotFound();
            String current = Db.str(course, "status");
            if (targetStatus.equals(current)) {
                // Same state: 200 current metadata, no audit, no updatedAt/row_version churn.
                return toSummary(loadSummary(id));
            }

            String now = Times.now();
            if ("DISABLED".equals(targetStatus)) {
                // Only the course row changes: data, invite codes, ingest tasks and QA rows are
                // untouched (QA performs its own status check / sweep for active attempts).
                db.update("UPDATE course SET status = 'DISABLED', disabled_at = ?, disabled_by = ?, "
                                + "disabled_reason = ?, updated_at = ?, row_version = row_version + 1 WHERE id = ?",
                        now, actor.userId(), reason, now, id);
                Map<String, Object> metadata = new LinkedHashMap<>();
                metadata.put("fromStatus", "ACTIVE");
                metadata.put("toStatus", "DISABLED");
                if (reason != null) metadata.put("reason", reason);
                audit.success("COURSE_DISABLED", "COURSE", "COURSE", id, id, metadata);
            } else {
                // Restore only sets ACTIVE; members regain access with existing data/invites.
                db.update("UPDATE course SET status = 'ACTIVE', disabled_at = NULL, disabled_by = NULL, "
                                + "disabled_reason = NULL, updated_at = ?, row_version = row_version + 1 WHERE id = ?",
                        now, id);
                Map<String, Object> metadata = new LinkedHashMap<>();
                metadata.put("fromStatus", "DISABLED");
                metadata.put("toStatus", "ACTIVE");
                if (reason != null) metadata.put("reason", reason);
                audit.success("COURSE_ENABLED", "COURSE", "COURSE", id, id, metadata);
            }
            return toSummary(loadSummary(id));
        });
    }

    // ------------------------------------------------------------------ helpers

    private Map<String, Object> loadSummary(String courseId) {
        return db.one(SUMMARY_SELECT + " WHERE c.id = ?", courseId);
    }

    private static AdminCourseSummary toSummary(Map<String, Object> r) {
        TeacherRef teacher = new TeacherRef(Db.str(r, "teacher_id"), Db.str(r, "teacher_display_name"));
        return new AdminCourseSummary(
                Db.str(r, "id"),
                Db.str(r, "name"),
                Db.str(r, "description"),
                Db.str(r, "status"),
                teacher,
                Db.longVal(r, "member_count"),
                Db.longVal(r, "kb_count"),
                Db.longVal(r, "material_count"),
                Db.str(r, "created_at"),
                Db.str(r, "updated_at"),
                Db.str(r, "disabled_at"),
                Db.str(r, "disabled_reason"));
    }

    /** Path IDs are validated like a lookup: malformed and missing both yield COURSE_NOT_FOUND. */
    private static String canonicalCourseId(String raw) {
        String id = Ids.uuidOrNull(raw);
        if (id == null) throw courseNotFound();
        return id;
    }

    private static ApiException courseNotFound() {
        return ApiException.notFound("COURSE_NOT_FOUND", "课程不存在或不可访问。");
    }
}
