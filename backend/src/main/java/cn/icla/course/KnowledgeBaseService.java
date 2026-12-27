package cn.icla.course;

import cn.icla.audit.AuditService;
import cn.icla.common.ApiException;
import cn.icla.common.AuthContext;
import cn.icla.common.Db;
import cn.icla.common.Ids;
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
import java.util.Locale;
import java.util.Map;

/**
 * Knowledge bases D1-D4.
 *
 * Role-specific counters: teachers see materialCount = all non-deleted materials in the KB and
 * publishedMaterialCount = PUBLISHED with an effective version; students see both counters
 * limited to the published/effective set (materialCount == publishedMaterialCount).
 */
@Service
public class KnowledgeBaseService {
    private static final int WRITE_LIMIT = 120;
    private static final int WRITE_WINDOW_SECONDS = 60;

    private static final String MATERIAL_LIVE =
            "m.deleted_at IS NULL AND m.status IN ('UNPUBLISHED','PUBLISHED','WITHDRAWN')";
    private static final String MATERIAL_PUBLISHED =
            "m.deleted_at IS NULL AND m.status = 'PUBLISHED' AND m.effective_version_id IS NOT NULL";

    private static final String KB_SELECT =
            "SELECT kb.*, "
                    + "(SELECT COUNT(*) FROM material m WHERE m.kb_id = kb.id AND m.course_id = kb.course_id AND "
                    + MATERIAL_LIVE + ") AS material_count, "
                    + "(SELECT COUNT(*) FROM material m WHERE m.kb_id = kb.id AND m.course_id = kb.course_id AND "
                    + MATERIAL_PUBLISHED + ") AS published_material_count "
                    + "FROM knowledge_base kb ";

    private final Db db;
    private final AccessService access;
    private final AuditService audit;
    private final RateLimiter rateLimiter;
    private final TransactionTemplate tx;

    public KnowledgeBaseService(Db db, AccessService access, AuditService audit, RateLimiter rateLimiter,
                                PlatformTransactionManager txManager) {
        this.db = db;
        this.access = access;
        this.audit = audit;
        this.rateLimiter = rateLimiter;
        this.tx = new TransactionTemplate(txManager);
    }

    /** D1: list non-deleted knowledge bases in createdAt ASC, id ASC order with role counters. */
    public Map<String, Object> list(String courseId) {
        Map<String, Object> course = access.requireMember(courseId);
        boolean teacher = "TEACHER".equals(course.get("member_role"));
        List<Map<String, Object>> rows = db.list(
                KB_SELECT + "WHERE kb.course_id = ? AND kb.deleted_at IS NULL ORDER BY kb.created_at ASC, kb.id ASC",
                courseId);
        List<Map<String, Object>> items = new ArrayList<>(rows.size());
        for (Map<String, Object> row : rows) items.add(view(row, teacher));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("items", items);
        return out;
    }

    /** D2: create a knowledge base; active names are unique per course (trim + case-insensitive). */
    public Map<String, Object> create(String courseId, Map<String, Object> body) {
        AuthContext.AuthUser actor = access.actor();
        access.requireTeacher(courseId);
        rateLimiter.acquire("WRITE", actor.userId(), WRITE_LIMIT, WRITE_WINDOW_SECONDS);
        String name = Validate.text(body, "name", 1, 50);
        String rawDescription = Validate.description(body, "description", 300);
        final String description = rawDescription == null ? "" : rawDescription;

        return tx.execute(status -> {
            Map<String, Object> locked = db.one("SELECT * FROM course WHERE id = ? FOR UPDATE", courseId);
            if (locked == null) throw ApiException.resourceNotFound();
            access.requireTeacher(courseId);
            if (nameExists(courseId, name, null)) throw kbNameConflict();

            String id = Ids.newId();
            String now = Times.now();
            db.insert("INSERT INTO knowledge_base (id, course_id, name, description, created_by, created_at, updated_at) "
                    + "VALUES (?, ?, ?, ?, ?, ?, ?)", id, courseId, name, description, actor.userId(), now, now);
            audit.success("KB_CREATED", "COURSE", "KNOWLEDGE_BASE", id, courseId);
            Map<String, Object> row = db.one(KB_SELECT + "WHERE kb.id = ?", id);
            if (row == null) throw ApiException.internal();
            return view(row, true);
        });
    }

    /** D3: rename/re-describe an existing KB; ownership and course are immutable. */
    public Map<String, Object> update(String kbId, Map<String, Object> body) {
        Map<String, Object> existing = access.requireKbForTeacher(kbId);
        rateLimiter.acquire("WRITE", AuthContext.userId(), WRITE_LIMIT, WRITE_WINDOW_SECONDS);
        String courseId = Db.str(existing, "course_id");

        boolean hasName = body != null && body.containsKey("name");
        if (hasName && body.get("name") == null) {
            throw Validate.fail("name", "REQUIRED", "知识库名称不能为空。");
        }
        boolean hasDescription = body != null && body.containsKey("description") && body.get("description") != null;
        if (!hasName && !hasDescription) {
            throw Validate.fail("name", "REQUIRED", "至少需要提供 name 或 description 之一。");
        }
        final String newName = hasName ? Validate.text(body, "name", 1, 50) : null;
        final String newDescription = hasDescription ? Validate.description(body, "description", 300) : null;
        final List<String> changedFields = new ArrayList<>(2);
        if (hasName) changedFields.add("name");
        if (hasDescription) changedFields.add("description");

        return tx.execute(status -> {
            Map<String, Object> lockedCourse = db.one("SELECT * FROM course WHERE id = ? FOR UPDATE", courseId);
            if (lockedCourse == null) throw ApiException.resourceNotFound();
            access.requireTeacher(courseId);
            Map<String, Object> kb = db.one("SELECT * FROM knowledge_base WHERE id = ? FOR UPDATE", kbId);
            if (kb == null || kb.get("deleted_at") != null || !courseId.equals(Db.str(kb, "course_id"))) {
                throw kbNotFound();
            }
            if (hasName && nameExists(courseId, newName, kbId)) throw kbNameConflict();

            String finalName = hasName ? newName : Db.str(kb, "name");
            String finalDescription = hasDescription ? newDescription : Db.str(kb, "description");
            String now = Times.now();
            db.update("UPDATE knowledge_base SET name = ?, description = ?, updated_at = ? WHERE id = ?",
                    finalName, finalDescription, now, kbId);
            Map<String, Object> metadata = new LinkedHashMap<>();
            metadata.put("changedFields", changedFields);
            audit.success("KB_UPDATED", "COURSE", "KNOWLEDGE_BASE", kbId, courseId, metadata);
            Map<String, Object> row = db.one(KB_SELECT + "WHERE kb.id = ?", kbId);
            if (row == null) throw kbNotFound();
            return view(row, true);
        });
    }

    /**
     * D4: soft-delete an empty KB. Any non-deleted material (UNPUBLISHED/PUBLISHED/WITHDRAWN)
     * blocks the delete; DELETED tombstones do not. No material/version/task state is touched.
     */
    public void delete(String kbId) {
        Map<String, Object> existing = access.requireKbForTeacher(kbId);
        rateLimiter.acquire("WRITE", AuthContext.userId(), WRITE_LIMIT, WRITE_WINDOW_SECONDS);
        String courseId = Db.str(existing, "course_id");
        tx.executeWithoutResult(status -> {
            Map<String, Object> lockedCourse = db.one("SELECT * FROM course WHERE id = ? FOR UPDATE", courseId);
            if (lockedCourse == null) throw ApiException.resourceNotFound();
            access.requireTeacher(courseId);
            Map<String, Object> kb = db.one("SELECT * FROM knowledge_base WHERE id = ? FOR UPDATE", kbId);
            if (kb == null || kb.get("deleted_at") != null || !courseId.equals(Db.str(kb, "course_id"))) {
                throw kbNotFound();
            }
            long remaining = db.count("SELECT COUNT(*) FROM material WHERE kb_id = ? AND course_id = ? AND "
                    + "deleted_at IS NULL AND status IN ('UNPUBLISHED','PUBLISHED','WITHDRAWN')", kbId, courseId);
            if (remaining > 0) {
                throw ApiException.conflict("KB_NOT_EMPTY", "知识库中仍有资料，不能删除。");
            }
            String now = Times.now();
            db.update("UPDATE knowledge_base SET deleted_at = ?, updated_at = ? WHERE id = ?", now, now, kbId);
            audit.success("KB_DELETED", "COURSE", "KNOWLEDGE_BASE", kbId, courseId);
        });
    }

    private Map<String, Object> view(Map<String, Object> row, boolean teacher) {
        long materialCount = Db.longVal(row, "material_count");
        long publishedCount = Db.longVal(row, "published_material_count");
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", Db.str(row, "id"));
        out.put("courseId", Db.str(row, "course_id"));
        out.put("name", Db.str(row, "name"));
        out.put("description", Db.str(row, "description"));
        out.put("materialCount", teacher ? materialCount : publishedCount);
        out.put("publishedMaterialCount", publishedCount);
        out.put("createdAt", Db.str(row, "created_at"));
        out.put("updatedAt", Db.str(row, "updated_at"));
        return out;
    }

    /** True when another non-deleted KB of the same course has the same trimmed/case-folded name. */
    private boolean nameExists(String courseId, String candidate, String excludeId) {
        String normalized = normalizeName(candidate);
        List<Map<String, Object>> rows = db.list(
                "SELECT id, name FROM knowledge_base WHERE course_id = ? AND deleted_at IS NULL", courseId);
        for (Map<String, Object> row : rows) {
            if (excludeId != null && excludeId.equals(Db.str(row, "id"))) continue;
            if (normalized.equals(normalizeName(Db.str(row, "name")))) return true;
        }
        return false;
    }

    private static String normalizeName(String name) {
        return name == null ? "" : name.trim().toLowerCase(Locale.ROOT);
    }

    private static ApiException kbNameConflict() {
        return ApiException.conflict("KB_NAME_CONFLICT", "同一课程内已存在同名知识库。");
    }

    private static ApiException kbNotFound() {
        return ApiException.notFound("KB_NOT_FOUND", "知识库不存在或不可访问。");
    }
}
