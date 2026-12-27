package cn.icla.admin;

import cn.icla.admin.AdminDtos.AdminCourseDetail;
import cn.icla.admin.AdminDtos.AdminCourseSummary;
import cn.icla.admin.AdminDtos.AdminIngestTask;
import cn.icla.admin.AdminDtos.AdminUserDetail;
import cn.icla.admin.AdminDtos.AdminUserSummary;
import cn.icla.admin.AdminDtos.HealthResponse;
import cn.icla.admin.AdminDtos.TemporaryPasswordResult;
import cn.icla.audit.AuditQueryService;
import cn.icla.common.AuthContext;
import cn.icla.common.PageResult;
import cn.icla.idempotency.Idempotent;
import cn.icla.security.RateLimiter;
import cn.icla.service.AccessService;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.net.URI;
import java.util.Map;

/**
 * B1-B11 under /api/v1/admin/**. AuthFilter already restricts the prefix to ACTIVE ADMIN accounts
 * (and blocks admin access to content endpoints before resource parsing); every handler also
 * calls {@link AccessService#requireAdmin()} as a second line of defence.
 *
 * <p>Write endpoints B2/B4/B5/B8 carry {@link Idempotent}; the shared interceptor validates the
 * key, replays the stored snapshot and strips the one-time temporaryPassword from stored bodies.
 * B9 delegates all parameter validation to {@link AuditQueryService#queryForAdmin(Map)}.</p>
 */
@RestController
@RequestMapping("/api/v1/admin")
public class AdminController {
    /** 2.9: other (non-upload) writes are limited to 120/min/user. Replays never reach the controller. */
    private static final String ADMIN_WRITE_LIMIT = "ADMIN_WRITE";
    private static final int ADMIN_WRITE_PER_MINUTE = 120;
    private static final int ADMIN_WRITE_WINDOW_SECONDS = 60;

    private final AdminUserService userService;
    private final AdminCourseService courseService;
    private final AdminTaskService taskService;
    private final AdminHealthService healthService;
    private final AuditQueryService auditQueryService;
    private final AccessService accessService;
    private final RateLimiter rateLimiter;

    public AdminController(AdminUserService userService, AdminCourseService courseService,
                           AdminTaskService taskService, AdminHealthService healthService,
                           AuditQueryService auditQueryService, AccessService accessService,
                           RateLimiter rateLimiter) {
        this.userService = userService;
        this.courseService = courseService;
        this.taskService = taskService;
        this.healthService = healthService;
        this.auditQueryService = auditQueryService;
        this.accessService = accessService;
        this.rateLimiter = rateLimiter;
    }

    // ------------------------------------------------------------------ B1

    @GetMapping("/users")
    public PageResult<AdminUserSummary> listUsers(@RequestParam Map<String, String> params) {
        accessService.requireAdmin();
        return userService.list(params);
    }

    // ------------------------------------------------------------------ B2

    @PostMapping("/users")
    @Idempotent
    public ResponseEntity<TemporaryPasswordResult> createUser(
            @RequestBody(required = false) Map<String, Object> body) {
        limitWrite();
        TemporaryPasswordResult result = userService.createUser(body);
        return ResponseEntity.status(HttpStatus.CREATED)
                .location(URI.create("/api/v1/admin/users/" + result.user().id()))
                .body(result);
    }

    // ------------------------------------------------------------------ B3

    @GetMapping("/users/{userId}")
    public AdminUserDetail getUser(@PathVariable String userId) {
        accessService.requireAdmin();
        return userService.getUser(userId);
    }

    // ------------------------------------------------------------------ B4

    @PatchMapping("/users/{userId}/status")
    @Idempotent
    public AdminUserSummary updateUserStatus(@PathVariable String userId,
                                             @RequestBody(required = false) Map<String, Object> body) {
        limitWrite();
        return userService.setStatus(userId, body);
    }

    // ------------------------------------------------------------------ B5

    @PostMapping("/users/{userId}/password-reset")
    @Idempotent
    public TemporaryPasswordResult resetPassword(@PathVariable String userId) {
        limitWrite();
        return userService.resetPassword(userId);
    }

    // ------------------------------------------------------------------ B6

    @GetMapping("/courses")
    public PageResult<AdminCourseSummary> listCourses(@RequestParam Map<String, String> params) {
        accessService.requireAdmin();
        return courseService.list(params);
    }

    // ------------------------------------------------------------------ B7

    @GetMapping("/courses/{courseId}")
    public AdminCourseDetail getCourse(@PathVariable String courseId) {
        accessService.requireAdmin();
        return courseService.detail(courseId);
    }

    // ------------------------------------------------------------------ B8

    @PatchMapping("/courses/{courseId}/status")
    @Idempotent
    public AdminCourseSummary updateCourseStatus(@PathVariable String courseId,
                                                 @RequestBody(required = false) Map<String, Object> body) {
        limitWrite();
        return courseService.setStatus(courseId, body);
    }

    // ------------------------------------------------------------------ B9

    @GetMapping("/audit-events")
    public PageResult<Map<String, Object>> auditEvents(@RequestParam Map<String, String> params) {
        accessService.requireAdmin();
        // Page/pageSize/time-range/enum validation is owned by AuditQueryService (2.7, 2.10).
        return auditQueryService.queryForAdmin(params);
    }

    // ------------------------------------------------------------------ B10

    @GetMapping("/tasks")
    public PageResult<AdminIngestTask> listTasks(@RequestParam Map<String, String> params) {
        accessService.requireAdmin();
        return taskService.list(params);
    }

    // ------------------------------------------------------------------ B11

    @GetMapping("/system/health")
    public HealthResponse health() {
        accessService.requireAdmin();
        return healthService.health();
    }

    /**
     * Admin write quota (2.9 "other writes" 120/min/user). This runs after the idempotency
     * interceptor, so a replayed Idempotency-Key never consumes quota; only a fresh execution
     * (possibly one that later fails validation) is counted.
     */
    private void limitWrite() {
        AuthContext.AuthUser actor = accessService.actor();
        accessService.requireAdmin();
        rateLimiter.acquire(ADMIN_WRITE_LIMIT, actor.userId(), ADMIN_WRITE_PER_MINUTE, ADMIN_WRITE_WINDOW_SECONDS);
    }
}
