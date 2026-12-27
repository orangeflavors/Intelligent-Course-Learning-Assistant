package cn.icla.audit;

import cn.icla.common.ApiException;
import cn.icla.common.Db;
import cn.icla.common.Ids;
import cn.icla.common.Json;
import cn.icla.common.PageResult;
import cn.icla.common.Times;
import cn.icla.common.Validate;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

@Service
public class AuditQueryService {
    private static final Set<String> RESULTS = Set.of("SUCCESS", "DENIED", "FAILED");
    private static final Set<String> AUDIENCES = Set.of("COURSE", "PLATFORM");
    private final Db db;

    public AuditQueryService(Db db) {
        this.db = db;
    }

    public PageResult<Map<String, Object>> queryForAdmin(Map<String, String> params) {
        return query(null, params, true);
    }

    public PageResult<Map<String, Object>> queryForCourse(String courseId, Map<String, String> params) {
        return query(courseId, params, false);
    }

    private PageResult<Map<String, Object>> query(String fixedCourseId, Map<String, String> params, boolean admin) {
        int page = Validate.queryInt(params, "page", 1, 100000, 1);
        int pageSize = Validate.queryInt(params, "pageSize", 1, 100, 20);
        Instant to = Times.parse(params.get("occurredTo"));
        Instant from = Times.parse(params.get("occurredFrom"));
        if (params.get("occurredTo") != null && !params.get("occurredTo").isBlank() && to == null) {
            throw Validate.fail("occurredTo", "INVALID", "时间格式须为带时区的 ISO 8601。");
        }
        if (params.get("occurredFrom") != null && !params.get("occurredFrom").isBlank() && from == null) {
            throw Validate.fail("occurredFrom", "INVALID", "时间格式须为带时区的 ISO 8601。");
        }
        Instant now = Instant.now();
        if (from == null && to == null) {
            to = now;
            from = now.minus(Duration.ofDays(7));
        } else if (from == null) {
            from = to.minus(Duration.ofDays(7));
        } else if (to == null) {
            to = now.isBefore(from) ? from : now;
        }
        if (from.isAfter(to)) {
            throw ApiException.unprocessable("AUDIT_QUERY_RANGE_INVALID", "审计查询的开始时间不能晚于结束时间。");
        }
        if (Duration.between(from, to).compareTo(Duration.ofDays(180)) > 0) {
            throw ApiException.unprocessable("AUDIT_QUERY_RANGE_INVALID", "审计查询时间跨度不能超过 180 天。");
        }
        StringBuilder where = new StringBuilder(" WHERE occurred_at >= ? AND occurred_at <= ?");
        List<Object> args = new ArrayList<>();
        args.add(Times.format(from));
        args.add(Times.format(to));
        if (fixedCourseId != null) {
            where.append(" AND course_id = ? AND audience = 'COURSE'");
            args.add(fixedCourseId);
        } else if (admin) {
            String audience = Validate.queryEnum(params, "audience", AUDIENCES);
            if (audience != null) {
                where.append(" AND audience = ?");
                args.add(audience);
            }
        }
        String actorUserId = trimToNull(params.get("actorUserId"));
        if (actorUserId != null) {
            if (Ids.uuidOrNull(actorUserId) == null) throw Validate.fail("actorUserId", "INVALID", "操作者 ID 必须为合法 UUID。");
            where.append(" AND actor_user_id = ?");
            args.add(actorUserId);
        }
        String objectType = trimToNull(params.get("objectType"));
        if (objectType != null) { where.append(" AND object_type = ?"); args.add(objectType); }
        String objectId = trimToNull(params.get("objectId"));
        if (objectId != null) { where.append(" AND object_id = ?"); args.add(objectId); }
        String action = trimToNull(params.get("action"));
        if (action != null) { where.append(" AND action = ?"); args.add(action); }
        String result = Validate.queryEnum(params, "result", RESULTS);
        if (result != null) { where.append(" AND result = ?"); args.add(result); }
        String requestId = trimToNull(params.get("requestId"));
        if (requestId != null) { where.append(" AND request_id = ?"); args.add(requestId); }

        long total = db.count("SELECT COUNT(*) FROM audit_event" + where, args.toArray());
        List<Object> pageArgs = new ArrayList<>(args);
        pageArgs.add(pageSize);
        pageArgs.add((page - 1) * pageSize);
        List<Map<String, Object>> rows = db.list(
                "SELECT * FROM audit_event" + where + " ORDER BY occurred_at DESC, id DESC LIMIT ? OFFSET ?",
                pageArgs.toArray());
        List<Map<String, Object>> items = new ArrayList<>();
        for (Map<String, Object> r : rows) items.add(toView(r));
        return PageResult.of(items, page, pageSize, total);
    }

    private static String trimToNull(String s) {
        if (s == null) return null;
        String t = s.trim();
        return t.isEmpty() ? null : t;
    }

    public static Map<String, Object> toView(Map<String, Object> r) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", r.get("id"));
        out.put("occurredAt", r.get("occurred_at"));
        out.put("requestId", r.get("request_id"));
        out.put("actorUserId", r.get("actor_user_id"));
        out.put("actorRole", r.get("actor_role"));
        out.put("action", r.get("action"));
        out.put("objectType", r.get("object_type"));
        out.put("objectId", r.get("object_id"));
        out.put("courseId", r.get("course_id"));
        out.put("result", r.get("result"));
        out.put("errorCategory", r.get("error_category"));
        Object dm = r.get("duration_ms");
        out.put("durationMs", dm instanceof Number n ? n.intValue() : null);
        out.put("audience", r.get("audience"));
        String meta = Db.str(r, "metadata_json");
        out.put("metadata", meta == null || meta.isBlank() ? Map.of() : Json.readMap(meta));
        out.put("createdAt", r.get("created_at"));
        return out;
    }
}
