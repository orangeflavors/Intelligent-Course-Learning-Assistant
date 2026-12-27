package cn.icla.idempotency;

import cn.icla.common.ApiException;
import cn.icla.common.AuthContext;
import cn.icla.common.Db;
import org.springframework.stereotype.Component;

import java.util.Map;

/**
 * Re-checks current authorization before replaying a completed write response.
 * Pure 204 deletion replays are exempt by contract (resource may already be gone).
 */
@Component
public class ReplayAccessGuard {
    private final Db db;

    public ReplayAccessGuard(Db db) {
        this.db = db;
    }

    public void check(String method, String path, Map<String, String> vars, int originalStatus) {
        AuthContext.AuthUser actor = AuthContext.current();
        if (actor == null) return;
        if (originalStatus == 204) return;
        if (path.startsWith("/api/v1/admin/")) {
            if (!actor.isAdmin()) throw ApiException.forbidden();
            return;
        }
        if (path.startsWith("/api/v1/auth/")) return;
        if (path.equals("/api/v1/course-invitations/redeem")) {
            if (!actor.isStudent()) throw ApiException.forbidden();
            return;
        }
        if (path.equals("/api/v1/courses")) {
            if (!actor.isTeacher()) throw ApiException.forbidden();
            return;
        }
        if (path.startsWith("/api/v1/courses/")) {
            String courseId = vars.get("courseId");
            guardCourse(actor, courseId, "RESOURCE_NOT_FOUND");
            return;
        }
        if (path.startsWith("/api/v1/materials/")) {
            String materialId = vars.get("materialId");
            Map<String, Object> material = materialId == null ? null : db.one("SELECT * FROM material WHERE id = ?", materialId);
            if (material == null || material.get("deleted_at") != null) throw ApiException.notFound("MATERIAL_NOT_FOUND", "资料不存在或不可访问。");
            guardCourse(actor, Db.str(material, "course_id"), "RESOURCE_NOT_FOUND");
            guardTeacher(actor, Db.str(material, "course_id"));
            return;
        }
        if (path.startsWith("/api/v1/versions/")) {
            String versionId = vars.get("versionId");
            Map<String, Object> version = versionId == null ? null : db.one("SELECT * FROM material_version WHERE id = ?", versionId);
            if (version == null || version.get("deleted_at") != null) throw ApiException.notFound("VERSION_NOT_FOUND", "版本不存在或不可访问。");
            Map<String, Object> material = db.one("SELECT * FROM material WHERE id = ?", Db.str(version, "material_id"));
            if (material == null || material.get("deleted_at") != null) throw ApiException.notFound("MATERIAL_NOT_FOUND", "资料不存在或不可访问。");
            guardCourse(actor, Db.str(material, "course_id"), "RESOURCE_NOT_FOUND");
            guardTeacher(actor, Db.str(material, "course_id"));
            return;
        }
        if (path.startsWith("/api/v1/knowledge-bases/")) {
            String kbId = vars.get("kbId");
            Map<String, Object> kb = kbId == null ? null : db.one("SELECT * FROM knowledge_base WHERE id = ?", kbId);
            if (kb == null || kb.get("deleted_at") != null) throw ApiException.notFound("KB_NOT_FOUND", "知识库不存在或不可访问。");
            guardCourse(actor, Db.str(kb, "course_id"), "RESOURCE_NOT_FOUND");
            guardTeacher(actor, Db.str(kb, "course_id"));
            return;
        }
        if (path.startsWith("/api/v1/tasks/")) {
            if (actor.isAdmin()) return;
            String taskId = vars.get("taskId");
            Map<String, Object> task = taskId == null ? null : db.one("SELECT * FROM ingest_task WHERE id = ?", taskId);
            if (task == null) throw ApiException.notFound("TASK_NOT_FOUND", "任务不存在或不可访问。");
            Map<String, Object> version = db.one("SELECT * FROM material_version WHERE id = ?", Db.str(task, "version_id"));
            Map<String, Object> material = version == null ? null : db.one("SELECT * FROM material WHERE id = ?", Db.str(version, "material_id"));
            if (material == null || material.get("deleted_at") != null) throw ApiException.notFound("TASK_NOT_FOUND", "任务不存在或不可访问。");
            guardCourse(actor, Db.str(material, "course_id"), "RESOURCE_NOT_FOUND");
            guardTeacher(actor, Db.str(material, "course_id"));
            return;
        }
        if (path.startsWith("/api/v1/qa/sessions/")) {
            String sessionId = vars.get("sessionId");
            Map<String, Object> s = sessionId == null ? null : db.one("SELECT * FROM qa_session WHERE id = ?", sessionId);
            if (s == null || !actor.userId().equals(s.get("user_id")) || !"ACTIVE".equals(s.get("status"))) {
                throw ApiException.notFound("QA_SESSION_NOT_FOUND", "会话不存在或不可访问。");
            }
            guardCourse(actor, Db.str(s, "course_id"), "QA_SESSION_NOT_FOUND");
            return;
        }
        if (path.startsWith("/api/v1/qa/turns/")) {
            String turnId = vars.get("turnId");
            Map<String, Object> turn = turnId == null ? null : db.one("SELECT * FROM qa_turn WHERE id = ?", turnId);
            Map<String, Object> s = turn == null ? null : db.one("SELECT * FROM qa_session WHERE id = ?", Db.str(turn, "session_id"));
            if (s == null || !actor.userId().equals(s.get("user_id")) || !"ACTIVE".equals(s.get("status"))) {
                throw ApiException.notFound("RESOURCE_NOT_FOUND", "资源不存在或不可访问。");
            }
            guardCourse(actor, Db.str(s, "course_id"), "RESOURCE_NOT_FOUND");
            return;
        }
        if (path.startsWith("/api/v1/qa/attempts/")) {
            String attemptId = vars.get("attemptId");
            Map<String, Object> a = attemptId == null ? null : db.one(
                    "SELECT a.id, t.session_id FROM qa_attempt a JOIN qa_turn t ON t.id = a.turn_id WHERE a.id = ?", attemptId);
            Map<String, Object> s = a == null ? null : db.one("SELECT * FROM qa_session WHERE id = ?", Db.str(a, "session_id"));
            if (s == null || !actor.userId().equals(s.get("user_id")) || !"ACTIVE".equals(s.get("status"))) {
                throw ApiException.notFound("QA_ATTEMPT_NOT_FOUND", "回答尝试不存在或不可访问。");
            }
            guardCourse(actor, Db.str(s, "course_id"), "QA_ATTEMPT_NOT_FOUND");
        }
    }

    private void guardCourse(AuthContext.AuthUser actor, String courseId, String notFoundCode) {
        Map<String, Object> course = courseId == null ? null : db.one("SELECT * FROM course WHERE id = ?", courseId);
        if (course == null) throw ApiException.notFound(notFoundCode, "资源不存在或不可访问。");
        Map<String, Object> member = db.one("SELECT * FROM course_member WHERE course_id = ? AND user_id = ? AND status = 'ACTIVE'", courseId, actor.userId());
        boolean owner = actor.userId().equals(course.get("teacher_id"));
        if (member == null && !owner) throw ApiException.notFound(notFoundCode, "资源不存在或不可访问。");
        if ("DISABLED".equals(course.get("status"))) throw ApiException.courseDisabled();
    }

    private void guardTeacher(AuthContext.AuthUser actor, String courseId) {
        Map<String, Object> course = db.one("SELECT * FROM course WHERE id = ?", courseId);
        if (course == null || !actor.userId().equals(course.get("teacher_id"))) {
            Map<String, Object> member = db.one("SELECT * FROM course_member WHERE course_id = ? AND user_id = ? AND status = 'ACTIVE'", courseId, actor.userId());
            if (member == null) throw ApiException.notFound("RESOURCE_NOT_FOUND", "资源不存在或不可访问。");
            throw ApiException.forbidden();
        }
    }
}
