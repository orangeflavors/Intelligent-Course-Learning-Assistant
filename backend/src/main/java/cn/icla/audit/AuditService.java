package cn.icla.audit;

import cn.icla.common.AuthContext;
import cn.icla.common.Db;
import cn.icla.common.Ids;
import cn.icla.common.Json;
import cn.icla.common.RequestContext;
import cn.icla.common.Times;
import org.springframework.stereotype.Service;

import java.util.Map;

@Service
public class AuditService {
    private final Db db;

    public AuditService(Db db) {
        this.db = db;
    }

    public void success(String action, String audience, String objectType, String objectId, String courseId) {
        success(action, audience, objectType, objectId, courseId, null);
    }

    public void success(String action, String audience, String objectType, String objectId, String courseId,
                        Map<String, Object> metadata) {
        AuthContext.AuthUser actor = AuthContext.current();
        log(action, audience, objectType, objectId, courseId,
                actor == null ? null : actor.userId(), actor == null ? null : actor.platformRole(),
                "SUCCESS", null, null, metadata);
    }

    public void failure(String action, String audience, String objectType, String objectId, String courseId,
                        String errorCategory, Map<String, Object> metadata) {
        AuthContext.AuthUser actor = AuthContext.current();
        log(action, audience, objectType, objectId, courseId,
                actor == null ? null : actor.userId(), actor == null ? null : actor.platformRole(),
                "FAILED", errorCategory, null, metadata);
    }

    /** Unauthenticated auth audit (login failure, registration, etc.). */
    public void anonymous(String action, String actorUserId, String actorRole, String result,
                          String errorCategory, Map<String, Object> metadata) {
        log(action, "PLATFORM", "USER", actorUserId, null, actorUserId, actorRole, result, errorCategory, null, metadata);
    }

    public void denied(String action, String objectType, String objectId, String courseId, String errorCategory) {
        AuthContext.AuthUser actor = AuthContext.current();
        log(action, "PLATFORM", objectType, objectId, courseId,
                actor == null ? null : actor.userId(), actor == null ? null : actor.platformRole(),
                "DENIED", errorCategory, null, null);
    }

    public void log(String action, String audience, String objectType, String objectId, String courseId,
                    String actorUserId, String actorRole, String result, String errorCategory,
                    Integer durationMs, Map<String, Object> metadata) {
        String now = Times.now();
        String requestId = RequestContext.requestId();
        db.insert("INSERT INTO audit_event (id,occurred_at,request_id,actor_user_id,actor_role,action,object_type,"
                        + "object_id,course_id,result,error_category,duration_ms,audience,metadata_json,created_at) "
                        + "VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
                Ids.newId(), now, requestId == null ? Ids.newId() : requestId, actorUserId, actorRole, action,
                objectType, objectId, courseId, result, errorCategory, durationMs, audience,
                metadata == null ? null : Json.write(metadata), now);
    }
}
