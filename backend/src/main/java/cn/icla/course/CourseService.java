package cn.icla.course;

import cn.icla.audit.AuditService;
import cn.icla.common.ApiException;
import cn.icla.common.AuthContext;
import cn.icla.common.Db;
import cn.icla.common.Ids;
import cn.icla.common.PageArgs;
import cn.icla.common.PageResult;
import cn.icla.common.Times;
import cn.icla.common.Validate;
import cn.icla.security.RateLimiter;
import cn.icla.service.AccessService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Courses C1-C4: role-scoped list, creation, summary and update.
 *
 * Teacher counts: memberCount = ACTIVE STUDENT members (not the teacher); knowledgeBaseCount =
 * non-deleted knowledge bases; materialCount = non-deleted materials (UNPUBLISHED/PUBLISHED/
 * WITHDRAWN); publishedMaterialCount = PUBLISHED materials with an effective version.
 * Student summaries omit every unpublished counter.
 */
@Service
public class CourseService {
    private static final int WRITE_LIMIT = 120;
    private static final int WRITE_WINDOW_SECONDS = 60;

    private static final String MATERIAL_LIVE =
            "m.deleted_at IS NULL AND m.status IN ('UNPUBLISHED','PUBLISHED','WITHDRAWN')";
    private static final String MATERIAL_PUBLISHED =
            "m.deleted_at IS NULL AND m.status = 'PUBLISHED' AND m.effective_version_id IS NOT NULL";

    static final String TEACHER_SUMMARY_SELECT =
            "SELECT c.*, u.display_name AS teacher_display_name, "
                    + "COALESCE((SELECT cm.joined_at FROM course_member cm WHERE cm.course_id = c.id "
                    + "AND cm.user_id = c.teacher_id AND cm.member_role = 'TEACHER' AND cm.status = 'ACTIVE' LIMIT 1), c.created_at) AS viewer_joined_at, "
                    + "(SELECT COUNT(*) FROM course_member cm WHERE cm.course_id = c.id AND cm.member_role = 'STUDENT' AND cm.status = 'ACTIVE') AS member_count, "
                    + "(SELECT COUNT(*) FROM knowledge_base kb WHERE kb.course_id = c.id AND kb.deleted_at IS NULL) AS knowledge_base_count, "
                    + "(SELECT COUNT(*) FROM material m WHERE m.course_id = c.id AND " + MATERIAL_LIVE + ") AS material_count, "
                    + "(SELECT COUNT(*) FROM material m WHERE m.course_id = c.id AND " + MATERIAL_PUBLISHED + ") AS published_material_count "
                    + "FROM course c JOIN app_user u ON u.id = c.teacher_id ";

    private final Db db;
    private final AccessService access;
    private final AuditService audit;
    private final RateLimiter rateLimiter;
    private final TransactionTemplate tx;

    public CourseService(Db db, AccessService access, AuditService audit, RateLimiter rateLimiter,
                         PlatformTransactionManager txManager) {
        this.db = db;
        this.access = access;
        this.audit = audit;
        this.rateLimiter = rateLimiter;
        this.tx = new TransactionTemplate(txManager);
    }

    /** C1: teacher -> all own courses (incl. DISABLED); student -> ACTIVE memberships (incl. DISABLED course). */
    public PageResult<Map<String, Object>> listMyCourses(Map<String, String> params) {
        AuthContext.AuthUser actor = AuthContext.require();
        if (actor.isAdmin()) throw ApiException.forbidden();
        if (actor.isTeacher()) {
            PageArgs page = Validate.page(params, 20, 100);
            return listTeacherCourses(actor.userId(), page);
        }
        if (actor.isStudent()) {
            PageArgs page = Validate.page(params, 20, 100);
            return listStudentCourses(actor.userId(), page);
        }
        throw ApiException.forbidden();
    }

    private PageResult<Map<String, Object>> listTeacherCourses(String teacherId, PageArgs page) {
        long total = db.count("SELECT COUNT(*) FROM course WHERE teacher_id = ?", teacherId);
        List<Map<String, Object>> rows = db.list(
                TEACHER_SUMMARY_SELECT + "WHERE c.teacher_id = ? ORDER BY c.updated_at DESC, c.id DESC LIMIT ? OFFSET ?",
                teacherId, page.pageSize(), page.offset());
        List<Map<String, Object>> items = new ArrayList<>(rows.size());
        for (Map<String, Object> row : rows) items.add(CourseViews.teacherSummary(row));
        return PageResult.of(items, page.page(), page.pageSize(), total);
    }

    private PageResult<Map<String, Object>> listStudentCourses(String userId, PageArgs page) {
        String from = " FROM course_member cm JOIN course c ON c.id = cm.course_id "
                + "JOIN app_user u ON u.id = c.teacher_id "
                + "WHERE cm.user_id = ? AND cm.member_role = 'STUDENT' AND cm.status = 'ACTIVE' ";
        long total = db.count("SELECT COUNT(*)" + from, userId);
        List<Map<String, Object>> rows = db.list(
                "SELECT c.*, u.display_name AS teacher_display_name, cm.joined_at AS viewer_joined_at" + from
                        + "ORDER BY c.updated_at DESC, c.id DESC LIMIT ? OFFSET ?",
                userId, page.pageSize(), page.offset());
        List<Map<String, Object>> items = new ArrayList<>(rows.size());
        for (Map<String, Object> row : rows) {
            items.add(CourseViews.studentSummary(row, Db.str(row, "teacher_display_name"),
                    Db.str(row, "viewer_joined_at")));
        }
        return PageResult.of(items, page.page(), page.pageSize(), total);
    }

    /** C2: create course + TEACHER membership + audit in one transaction. */
    public Map<String, Object> createCourse(Map<String, Object> body) {
        AuthContext.AuthUser actor = AuthContext.require();
        access.requireTeacherRole();
        rateLimiter.acquire("WRITE", actor.userId(), WRITE_LIMIT, WRITE_WINDOW_SECONDS);
        String name = Validate.text(body, "name", 1, 100);
        String rawDescription = Validate.description(body, "description", 500);
        final String description = rawDescription == null ? "" : rawDescription;
        final String teacherId = actor.userId();
        return tx.execute(status -> {
            String id = Ids.newId();
            String now = Times.now();
            db.insert("INSERT INTO course (id, name, description, teacher_id, status, row_version, created_at, updated_at) "
                    + "VALUES (?, ?, ?, ?, 'ACTIVE', 0, ?, ?)", id, name, description, teacherId, now, now);
            db.insert("INSERT INTO course_member (id, course_id, user_id, member_role, status, joined_at, created_at, updated_at) "
                    + "VALUES (?, ?, ?, 'TEACHER', 'ACTIVE', ?, ?, ?)", Ids.newId(), id, teacherId, now, now, now);
            audit.success("COURSE_CREATED", "COURSE", "COURSE", id, id);
            Map<String, Object> row = db.one(TEACHER_SUMMARY_SELECT + "WHERE c.id = ?", id);
            if (row == null) throw ApiException.internal();
            return CourseViews.teacherSummary(row);
        });
    }

    /** C3: effective member sees the summary even when the course is DISABLED. */
    public Map<String, Object> getCourse(String courseId) {
        Map<String, Object> course = access.requireMemberAllowDisabled(courseId);
        if ("TEACHER".equals(course.get("member_role"))) {
            Map<String, Object> row = db.one(TEACHER_SUMMARY_SELECT + "WHERE c.id = ?", courseId);
            if (row == null) throw ApiException.resourceNotFound();
            return CourseViews.teacherSummary(row);
        }
        Map<String, Object> row = db.one("SELECT c.*, u.display_name AS teacher_display_name FROM course c "
                + "JOIN app_user u ON u.id = c.teacher_id WHERE c.id = ?", courseId);
        if (row == null) throw ApiException.resourceNotFound();
        return CourseViews.studentSummary(row, Db.str(row, "teacher_display_name"), Db.str(course, "joined_at"));
    }

    /** C4: only the owning teacher of an ACTIVE course may update name/description. */
    public Map<String, Object> updateCourse(String courseId, Map<String, Object> body) {
        access.requireTeacher(courseId);
        AuthContext.AuthUser actor = access.actor();
        rateLimiter.acquire("WRITE", actor.userId(), WRITE_LIMIT, WRITE_WINDOW_SECONDS);

        boolean hasName = body != null && body.containsKey("name");
        if (hasName && body.get("name") == null) {
            throw Validate.fail("name", "REQUIRED", "课程名称不能为空。");
        }
        boolean hasDescription = body != null && body.containsKey("description") && body.get("description") != null;
        if (!hasName && !hasDescription) {
            throw Validate.fail("name", "REQUIRED", "至少需要提供 name 或 description 之一。");
        }
        final String newName = hasName ? Validate.text(body, "name", 1, 100) : null;
        final String newDescription = hasDescription ? Validate.description(body, "description", 500) : null;
        final List<String> changedFields = new ArrayList<>(2);
        if (hasName) changedFields.add("name");
        if (hasDescription) changedFields.add("description");

        return tx.execute(status -> {
            Map<String, Object> locked = db.one("SELECT * FROM course WHERE id = ? FOR UPDATE", courseId);
            if (locked == null) throw ApiException.resourceNotFound();
            Map<String, Object> course = access.requireTeacher(courseId);
            String finalName = hasName ? newName : Db.str(course, "name");
            String finalDescription = hasDescription ? newDescription : Db.str(course, "description");
            String now = Times.now();
            db.update("UPDATE course SET name = ?, description = ?, row_version = row_version + 1, updated_at = ? WHERE id = ?",
                    finalName, finalDescription, now, courseId);
            Map<String, Object> metadata = new LinkedHashMap<>();
            metadata.put("changedFields", changedFields);
            audit.success("COURSE_UPDATED", "COURSE", "COURSE", courseId, courseId, metadata);
            Map<String, Object> row = db.one(TEACHER_SUMMARY_SELECT + "WHERE c.id = ?", courseId);
            if (row == null) throw ApiException.resourceNotFound();
            return CourseViews.teacherSummary(row);
        });
    }
}
