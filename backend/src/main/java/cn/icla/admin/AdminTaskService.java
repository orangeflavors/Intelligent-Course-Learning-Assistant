package cn.icla.admin;

import cn.icla.admin.AdminDtos.AdminIngestTask;
import cn.icla.common.Db;
import cn.icla.common.PageArgs;
import cn.icla.common.PageResult;
import cn.icla.common.Times;
import cn.icla.common.Validate;
import cn.icla.service.AccessService;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * B10 platform ingest-task metadata. The course is derived through ingest_task -> material_version
 * -> material; the response deliberately contains no materialId/materialTitle/versionNo (and no
 * material content), only the task's own runtime metadata.
 */
@Service
public class AdminTaskService {
    private static final String FROM_SQL =
            " FROM ingest_task t "
                    + "JOIN material_version v ON v.id = t.version_id "
                    + "JOIN material m ON m.id = v.material_id";

    private final Db db;
    private final AccessService access;

    public AdminTaskService(Db db, AccessService access) {
        this.db = db;
        this.access = access;
    }

    public PageResult<AdminIngestTask> list(Map<String, String> params) {
        access.requireAdmin();
        String status = Validate.queryEnum(params, "status", AdminValidation.TASK_STATUSES);
        String stage = Validate.queryEnum(params, "stage", AdminValidation.TASK_STAGES);
        String courseId = AdminValidation.queryUuid(params, "courseId");
        Instant createdFrom = AdminValidation.queryInstant(params, "createdFrom");
        Instant createdTo = AdminValidation.queryInstant(params, "createdTo");
        if (createdFrom != null && createdTo != null && createdFrom.isAfter(createdTo)) {
            throw Validate.fail("createdFrom", "INVALID", "开始时间不能晚于结束时间。");
        }
        PageArgs page = Validate.page(params, 20, 100);

        StringBuilder where = new StringBuilder(" WHERE 1=1");
        List<Object> args = new ArrayList<>();
        if (status != null) {
            where.append(" AND t.status = ?");
            args.add(status);
        }
        if (stage != null) {
            where.append(" AND t.stage = ?");
            args.add(stage);
        }
        if (courseId != null) {
            where.append(" AND m.course_id = ?");
            args.add(courseId);
        }
        if (createdFrom != null) {
            where.append(" AND t.created_at >= ?");
            args.add(Times.format(createdFrom));
        }
        if (createdTo != null) {
            where.append(" AND t.created_at <= ?");
            args.add(Times.format(createdTo));
        }

        long total = db.count("SELECT COUNT(*)" + FROM_SQL + where, args.toArray());
        List<Object> pageArgs = new ArrayList<>(args);
        pageArgs.add(page.pageSize());
        pageArgs.add(page.offset());
        List<Map<String, Object>> rows = db.list(
                "SELECT t.id, t.version_id, m.course_id, t.attempt_no, t.status, t.stage, t.progress, "
                        + "t.error_code, t.error_detail, t.retryable, t.request_id, t.created_at, "
                        + "t.started_at, t.finished_at"
                        + FROM_SQL + where + " ORDER BY t.created_at DESC, t.id DESC LIMIT ? OFFSET ?",
                pageArgs.toArray());
        List<AdminIngestTask> items = new ArrayList<>(rows.size());
        for (Map<String, Object> row : rows) items.add(toView(row));
        return PageResult.of(items, page.page(), page.pageSize(), total);
    }

    private static AdminIngestTask toView(Map<String, Object> r) {
        String startedAt = Db.str(r, "started_at");
        String finishedAt = Db.str(r, "finished_at");
        Long durationMs = null;
        if (startedAt != null && finishedAt != null) {
            Instant start = Times.parse(startedAt);
            Instant finish = Times.parse(finishedAt);
            if (start != null && finish != null) {
                long ms = Duration.between(start, finish).toMillis();
                durationMs = Math.max(0L, ms);
            }
        }
        return new AdminIngestTask(
                Db.str(r, "id"),
                Db.str(r, "course_id"),
                Db.str(r, "version_id"),
                Db.integer(r, "attempt_no", 0),
                Db.str(r, "status"),
                Db.str(r, "stage"),
                Db.integer(r, "progress", 0),
                Db.str(r, "error_code"),
                Db.str(r, "error_detail"),
                Db.bool(r, "retryable"),
                Db.str(r, "request_id"),
                Db.str(r, "created_at"),
                startedAt,
                finishedAt,
                durationMs);
    }
}
