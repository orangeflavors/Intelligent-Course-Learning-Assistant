package cn.icla.service;

import cn.icla.common.ApiException;
import cn.icla.common.AuthContext;
import cn.icla.common.Db;
import org.springframework.stereotype.Service;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Shared course/role authorization primitives. All content endpoints go through these
 * checks so that the 401 -> 403 -> 404 anti-enumeration order stays consistent.
 */
@Service
public class AccessService {
    private final Db db;

    public AccessService(Db db) {
        this.db = db;
    }

    public AuthContext.AuthUser actor() {
        return AuthContext.require();
    }

    public void requireAdmin() {
        AuthContext.AuthUser actor = actor();
        if (!actor.isAdmin()) throw ApiException.forbidden();
    }

    public void requireStudent() {
        if (!actor().isStudent()) throw ApiException.forbidden();
    }

    public void requireTeacherRole() {
        if (!actor().isTeacher()) throw ApiException.forbidden();
    }

    public Map<String, Object> courseOrNull(String courseId) {
        return db.one("SELECT * FROM course WHERE id = ?", courseId);
    }

    public boolean isActiveMember(String courseId, String userId) {
        Map<String, Object> m = db.one(
                "SELECT id FROM course_member WHERE course_id = ? AND user_id = ? AND status = 'ACTIVE'",
                courseId, userId);
        return m != null;
    }

    /** Effective member of an ACTIVE course. Admin -> 403; non-member -> 404. */
    public Map<String, Object> requireMember(String courseId) {
        return requireMemberInternal(courseId, true);
    }

    public Map<String, Object> requireMemberAllowDisabled(String courseId) {
        return requireMemberInternal(courseId, false);
    }

    private Map<String, Object> requireMemberInternal(String courseId, boolean requireActive) {
        AuthContext.AuthUser actor = actor();
        if (actor.isAdmin()) throw ApiException.forbidden();
        Map<String, Object> course = courseOrNull(courseId);
        if (course == null) throw ApiException.resourceNotFound();
        Map<String, Object> member = db.one(
                "SELECT * FROM course_member WHERE course_id = ? AND user_id = ? AND status = 'ACTIVE'",
                courseId, actor.userId());
        if (member == null) throw ApiException.resourceNotFound();
        if (requireActive && "DISABLED".equals(course.get("status"))) throw ApiException.courseDisabled();
        Map<String, Object> out = new LinkedHashMap<>(course);
        out.put("member_role", member.get("member_role"));
        out.put("joined_at", member.get("joined_at"));
        return out;
    }

    /** Active teacher of an ACTIVE course. Student member -> 403; non-member -> 404. */
    public Map<String, Object> requireTeacher(String courseId) {
        return requireTeacherInternal(courseId, true);
    }

    public Map<String, Object> requireTeacherAllowDisabled(String courseId) {
        return requireTeacherInternal(courseId, false);
    }

    private Map<String, Object> requireTeacherInternal(String courseId, boolean requireActive) {
        AuthContext.AuthUser actor = actor();
        if (actor.isAdmin()) throw ApiException.forbidden();
        Map<String, Object> course = courseOrNull(courseId);
        if (course == null) throw ApiException.resourceNotFound();
        Map<String, Object> member = db.one(
                "SELECT * FROM course_member WHERE course_id = ? AND user_id = ? AND status = 'ACTIVE'",
                courseId, actor.userId());
        boolean owns = actor.userId().equals(course.get("teacher_id"));
        if (member == null && !owns) throw ApiException.resourceNotFound();
        if (!owns || !"TEACHER".equals(member == null ? null : member.get("member_role"))) {
            throw ApiException.forbidden();
        }
        if (requireActive && "DISABLED".equals(course.get("status"))) throw ApiException.courseDisabled();
        Map<String, Object> out = new LinkedHashMap<>(course);
        out.put("member_role", "TEACHER");
        out.put("joined_at", member == null ? null : member.get("joined_at"));
        return out;
    }

    /** Material visible to an ACTIVE member. Students only see PUBLISHED; teachers see all non-deleted. */
    public Map<String, Object> requireMaterialForMember(String materialId) {
        AuthContext.AuthUser actor = actor();
        if (actor.isAdmin()) throw ApiException.forbidden();
        Map<String, Object> material = db.one("SELECT * FROM material WHERE id = ?", materialId);
        if (material == null || material.get("deleted_at") != null) {
            throw ApiException.notFound("MATERIAL_NOT_FOUND", "资料不存在或不可访问。");
        }
        Map<String, Object> course = requireMember(Db.str(material, "course_id"));
        boolean teacher = "TEACHER".equals(course.get("member_role"));
        if (!teacher && !"PUBLISHED".equals(material.get("status"))) {
            throw ApiException.notFound("MATERIAL_NOT_FOUND", "资料不存在或不可访问。");
        }
        return material;
    }

    /** Teacher-only material view; cross-course or non-member gets anti-enumeration 404. */
    public Map<String, Object> requireMaterialForTeacher(String materialId) {
        AuthContext.AuthUser actor = actor();
        if (actor.isAdmin()) throw ApiException.forbidden();
        Map<String, Object> material = db.one("SELECT * FROM material WHERE id = ?", materialId);
        if (material == null) throw ApiException.notFound("MATERIAL_NOT_FOUND", "资料不存在或不可访问。");
        Map<String, Object> course = requireTeacher(Db.str(material, "course_id"));
        if (material.get("deleted_at") != null) {
            throw ApiException.notFound("MATERIAL_NOT_FOUND", "资料不存在或不可访问。");
        }
        material.put("_course", course);
        return material;
    }

    public Map<String, Object> requireVersionForTeacher(String versionId) {
        AuthContext.AuthUser actor = actor();
        if (actor.isAdmin()) throw ApiException.forbidden();
        Map<String, Object> version = db.one("SELECT * FROM material_version WHERE id = ?", versionId);
        if (version == null || version.get("deleted_at") != null) {
            throw ApiException.notFound("VERSION_NOT_FOUND", "版本不存在或不可访问。");
        }
        Map<String, Object> material = db.one("SELECT * FROM material WHERE id = ?", Db.str(version, "material_id"));
        if (material == null) throw ApiException.notFound("VERSION_NOT_FOUND", "版本不存在或不可访问。");
        Map<String, Object> course = requireTeacher(Db.str(material, "course_id"));
        if (material.get("deleted_at") != null) {
            throw ApiException.notFound("VERSION_NOT_FOUND", "版本不存在或不可访问。");
        }
        version.put("_material", material);
        version.put("_course", course);
        return version;
    }

    public Map<String, Object> requireKbForMember(String kbId) {
        AuthContext.AuthUser actor = actor();
        if (actor.isAdmin()) throw ApiException.forbidden();
        Map<String, Object> kb = db.one("SELECT * FROM knowledge_base WHERE id = ?", kbId);
        if (kb == null || kb.get("deleted_at") != null) {
            throw ApiException.notFound("KB_NOT_FOUND", "知识库不存在或不可访问。");
        }
        Map<String, Object> course = requireMember(Db.str(kb, "course_id"));
        kb.put("_course", course);
        return kb;
    }

    public Map<String, Object> requireKbForTeacher(String kbId) {
        AuthContext.AuthUser actor = actor();
        if (actor.isAdmin()) throw ApiException.forbidden();
        Map<String, Object> kb = db.one("SELECT * FROM knowledge_base WHERE id = ?", kbId);
        if (kb == null) throw ApiException.notFound("KB_NOT_FOUND", "知识库不存在或不可访问。");
        Map<String, Object> course = requireTeacher(Db.str(kb, "course_id"));
        if (kb.get("deleted_at") != null) throw ApiException.notFound("KB_NOT_FOUND", "知识库不存在或不可访问。");
        kb.put("_course", course);
        return kb;
    }
}
