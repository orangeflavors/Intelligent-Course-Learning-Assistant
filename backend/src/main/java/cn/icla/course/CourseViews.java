package cn.icla.course;

import cn.icla.common.Db;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Builders for the role-specific API objects. Student representations deliberately contain
 * no unpublished counters at all; teacher representations expose the aggregate counts.
 */
final class CourseViews {
    private CourseViews() {}

    static Map<String, Object> teacherRef(Object id, Object displayName) {
        Map<String, Object> teacher = new LinkedHashMap<>();
        teacher.put("id", id);
        teacher.put("displayName", displayName);
        return teacher;
    }

    static Map<String, Object> teacherSummary(Map<String, Object> row) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", Db.str(row, "id"));
        out.put("name", Db.str(row, "name"));
        out.put("description", Db.str(row, "description"));
        out.put("status", Db.str(row, "status"));
        out.put("teacher", teacherRef(Db.str(row, "teacher_id"), Db.str(row, "teacher_display_name")));
        out.put("memberRole", "TEACHER");
        String joinedAt = Db.str(row, "viewer_joined_at");
        out.put("joinedAt", joinedAt != null ? joinedAt : Db.str(row, "created_at"));
        out.put("memberCount", Db.longVal(row, "member_count"));
        out.put("knowledgeBaseCount", Db.longVal(row, "knowledge_base_count"));
        out.put("materialCount", Db.longVal(row, "material_count"));
        out.put("publishedMaterialCount", Db.longVal(row, "published_material_count"));
        out.put("createdAt", Db.str(row, "created_at"));
        out.put("updatedAt", Db.str(row, "updated_at"));
        return out;
    }

    /**
     * Student view: stays on the published/visible facts only. No memberCount/materialCount/
     * knowledgeBaseCount/publishedMaterialCount fields are emitted.
     */
    static Map<String, Object> studentSummary(Map<String, Object> row, String teacherDisplayName, String joinedAt) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", Db.str(row, "id"));
        out.put("name", Db.str(row, "name"));
        out.put("description", Db.str(row, "description"));
        out.put("status", Db.str(row, "status"));
        out.put("teacher", teacherRef(Db.str(row, "teacher_id"), teacherDisplayName));
        out.put("memberRole", "STUDENT");
        out.put("joinedAt", joinedAt != null ? joinedAt : Db.str(row, "created_at"));
        out.put("createdAt", Db.str(row, "created_at"));
        out.put("updatedAt", Db.str(row, "updated_at"));
        return out;
    }
}
