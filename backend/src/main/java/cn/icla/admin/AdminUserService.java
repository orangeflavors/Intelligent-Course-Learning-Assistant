package cn.icla.admin;

import cn.icla.admin.AdminDtos.AdminUserDetail;
import cn.icla.admin.AdminDtos.AdminUserSummary;
import cn.icla.admin.AdminDtos.CourseRelation;
import cn.icla.admin.AdminDtos.TemporaryPasswordResult;
import cn.icla.audit.AuditService;
import cn.icla.common.ApiException;
import cn.icla.common.AuthContext;
import cn.icla.common.Db;
import cn.icla.common.Ids;
import cn.icla.common.PageArgs;
import cn.icla.common.PageResult;
import cn.icla.common.Times;
import cn.icla.common.Validate;
import cn.icla.security.PasswordService;
import cn.icla.service.AccessService;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * B1-B5 account governance. Metadata only: password hashes, sessions and refresh tokens are
 * written/revoked internally but never returned. All state changes and their audit events are
 * committed in one transaction.
 */
@Service
public class AdminUserService {
    /** TEACHER: created courses; STUDENT: ACTIVE memberships; ADMIN: 0. */
    private static final String COURSE_COUNT_SQL =
            "CASE WHEN u.platform_role = 'TEACHER' THEN "
                    + "(SELECT COUNT(*) FROM course c WHERE c.teacher_id = u.id) "
                    + "WHEN u.platform_role = 'STUDENT' THEN "
                    + "(SELECT COUNT(*) FROM course_member m WHERE m.user_id = u.id AND m.status = 'ACTIVE') "
                    + "ELSE 0 END";

    private static final String SESSION_REVOKE_REASON_DISABLED = "USER_DISABLED";
    private static final String SESSION_REVOKE_REASON_RESET = "ADMIN_PASSWORD_RESET";

    private final Db db;
    private final PasswordService passwords;
    private final AuditService audit;
    private final AccessService access;
    private final TransactionTemplate tx;

    public AdminUserService(Db db, PasswordService passwords, AuditService audit, AccessService access,
                            PlatformTransactionManager transactionManager) {
        this.db = db;
        this.passwords = passwords;
        this.audit = audit;
        this.access = access;
        this.tx = new TransactionTemplate(transactionManager);
    }

    // ------------------------------------------------------------------ B1

    public PageResult<AdminUserSummary> list(Map<String, String> params) {
        access.requireAdmin();
        String role = Validate.queryEnum(params, "role", AdminValidation.USER_ROLES);
        String status = Validate.queryEnum(params, "status", AdminValidation.ACCOUNT_STATUSES);
        String keyword = Validate.keyword(params);
        PageArgs page = Validate.page(params, 20, 100);

        StringBuilder where = new StringBuilder(" WHERE 1=1");
        List<Object> args = new ArrayList<>();
        if (role != null) {
            where.append(" AND u.platform_role = ?");
            args.add(role);
        }
        if (status != null) {
            where.append(" AND u.status = ?");
            args.add(status);
        }
        if (keyword != null) {
            String like = AdminValidation.likePattern(keyword);
            where.append(" AND (u.username_normalized LIKE ? ESCAPE '!' OR LOWER(u.display_name) LIKE ? ESCAPE '!')");
            args.add(like);
            args.add(like);
        }

        long total = db.count("SELECT COUNT(*) FROM app_user u" + where, args.toArray());
        List<Object> pageArgs = new ArrayList<>(args);
        pageArgs.add(page.pageSize());
        pageArgs.add(page.offset());
        List<Map<String, Object>> rows = db.list(
                "SELECT u.*, " + COURSE_COUNT_SQL + " AS course_count FROM app_user u" + where
                        + " ORDER BY u.created_at DESC, u.id DESC LIMIT ? OFFSET ?",
                pageArgs.toArray());
        List<AdminUserSummary> items = new ArrayList<>(rows.size());
        for (Map<String, Object> row : rows) items.add(toSummary(row));
        return PageResult.of(items, page.page(), page.pageSize(), total);
    }

    // ------------------------------------------------------------------ B2

    public TemporaryPasswordResult createUser(Map<String, Object> body) {
        access.requireAdmin();
        AuthContext.AuthUser actor = AuthContext.require();
        // Role is checked first so a forbidden STUDENT/invalid role always yields the dedicated
        // 422 ROLE_NOT_ALLOWED, even when other fields are absent or malformed.
        String role = AdminValidation.createRole(body);
        String username = AdminValidation.username(body);
        String displayName = AdminValidation.displayName(body);
        String normalized = username.toLowerCase(Locale.ROOT);

        String temporaryPassword = AdminPasswords.generate(passwords);
        String passwordHash = AdminPasswords.hash(passwords, temporaryPassword);
        String now = Times.now();
        String id = Ids.newId();

        try {
            tx.executeWithoutResult(status -> {
                if (db.count("SELECT COUNT(*) FROM app_user WHERE username_normalized = ?", normalized) > 0) {
                    throw usernameUnavailable();
                }
                db.insert("INSERT INTO app_user (id,username,username_normalized,display_name,password_hash,"
                                + "platform_role,status,auth_version,must_change_password,created_by,disabled_at,"
                                + "disabled_by,disabled_reason,created_at,updated_at) "
                                + "VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
                        id, username, normalized, displayName, passwordHash, role, "ACTIVE", 1, 1,
                        actor.userId(), null, null, null, now, now);
                Map<String, Object> metadata = new LinkedHashMap<>();
                metadata.put("username", username);
                metadata.put("platformRole", role);
                metadata.put("status", "ACTIVE");
                metadata.put("mustChangePassword", true);
                // Never includes the temporary password or its hash.
                audit.success("USER_CREATED", "PLATFORM", "USER", id, null, metadata);
            });
        } catch (DuplicateKeyException race) {
            // Concurrent creation of the same normalized username: unique constraint wins.
            throw usernameUnavailable();
        }

        AdminUserSummary summary = new AdminUserSummary(id, username, displayName, role, "ACTIVE", true,
                now, 0L, null, null);
        return new TemporaryPasswordResult(summary, temporaryPassword);
    }

    // ------------------------------------------------------------------ B3

    public AdminUserDetail getUser(String userId) {
        access.requireAdmin();
        String id = canonicalUserId(userId);
        Map<String, Object> row = loadUserWithCount(id);
        if (row == null) throw userNotFound();
        AdminUserSummary summary = toSummary(row);

        List<CourseRelation> relations = new ArrayList<>();
        if ("TEACHER".equals(summary.platformRole())) {
            // A teacher's relations are the courses they created; the TEACHER membership is
            // ALWAYS ACTIVE (a course being DISABLED is a course state, not a member state).
            List<Map<String, Object>> rows = db.list(
                    "SELECT c.id AS course_id, c.name AS course_name, c.created_at AS course_created_at, "
                            + "m.status AS member_status, m.joined_at AS member_joined_at, m.removed_at AS member_removed_at "
                            + "FROM course c LEFT JOIN course_member m ON m.course_id = c.id "
                            + "AND m.user_id = ? AND m.member_role = 'TEACHER' "
                            + "WHERE c.teacher_id = ? ORDER BY c.created_at DESC, c.id DESC",
                    id, id);
            for (Map<String, Object> r : rows) {
                String joinedAt = Db.str(r, "member_joined_at");
                relations.add(new CourseRelation(
                        Db.str(r, "course_id"), Db.str(r, "course_name"), "TEACHER",
                        Db.str(r, "member_status") == null ? "ACTIVE" : Db.str(r, "member_status"),
                        joinedAt == null ? Db.str(r, "course_created_at") : joinedAt,
                        Db.str(r, "member_removed_at")));
            }
        } else if ("STUDENT".equals(summary.platformRole())) {
            // All student membership records, including REMOVED ones (removedAt is then set).
            List<Map<String, Object>> rows = db.list(
                    "SELECT m.course_id AS course_id, c.name AS course_name, m.member_role AS member_role, "
                            + "m.status AS member_status, m.joined_at AS joined_at, m.removed_at AS removed_at "
                            + "FROM course_member m JOIN course c ON c.id = m.course_id "
                            + "WHERE m.user_id = ? ORDER BY m.joined_at DESC, m.course_id DESC",
                    id);
            for (Map<String, Object> r : rows) {
                relations.add(new CourseRelation(
                        Db.str(r, "course_id"), Db.str(r, "course_name"), Db.str(r, "member_role"),
                        Db.str(r, "member_status"), Db.str(r, "joined_at"), Db.str(r, "removed_at")));
            }
        }
        // ADMIN accounts have no course relations by contract.

        return new AdminUserDetail(summary.id(), summary.username(), summary.displayName(),
                summary.platformRole(), summary.status(), summary.mustChangePassword(), summary.createdAt(),
                summary.courseCount(), summary.disabledAt(), summary.disabledBy(), relations);
    }

    // ------------------------------------------------------------------ B4

    public AdminUserSummary setStatus(String userId, Map<String, Object> body) {
        access.requireAdmin();
        AuthContext.AuthUser actor = AuthContext.require();
        String targetStatus = AdminValidation.requiredStatus(body, "status", AdminValidation.ACCOUNT_STATUSES);
        String reason = AdminValidation.optionalReason(body);
        String id = canonicalUserId(userId);

        return tx.execute(status -> {
            // Governance lock set, always first and in a deterministic order: all ACTIVE admins.
            // This serialises concurrent disables so "last ACTIVE admin" cannot be bypassed.
            List<Map<String, Object>> activeAdmins = db.list(
                    "SELECT id FROM app_user WHERE platform_role = 'ADMIN' AND status = 'ACTIVE' "
                            + "ORDER BY id FOR UPDATE");
            Map<String, Object> target = db.one("SELECT * FROM app_user WHERE id = ? FOR UPDATE", id);
            if (target == null) throw userNotFound();

            String current = Db.str(target, "status");
            if (targetStatus.equals(current)) {
                // Natural idempotency: current metadata, no audit, no auth_version bump/re-wrap.
                return toSummary(loadUserWithCount(id));
            }

            String now = Times.now();
            if ("DISABLED".equals(targetStatus)) {
                if (id.equals(actor.userId())) {
                    throw ApiException.conflict("SELF_DISABLE_FORBIDDEN", "不能停用当前登录的管理员账号。");
                }
                boolean targetIsActiveAdmin = "ADMIN".equals(Db.str(target, "platform_role"))
                        && "ACTIVE".equals(current);
                if (targetIsActiveAdmin && activeAdmins.size() <= 1) {
                    throw ApiException.conflict("LAST_ADMIN_REQUIRED", "至少需要保留一个启用的管理员账号。");
                }
                db.update("UPDATE app_user SET status = 'DISABLED', auth_version = auth_version + 1, "
                                + "disabled_at = ?, disabled_by = ?, disabled_reason = NULL, updated_at = ? WHERE id = ?",
                        now, actor.userId(), now, id);
                RevocationResult revocation = revokeSessionsAndTokens(id, now, SESSION_REVOKE_REASON_DISABLED);
                Map<String, Object> metadata = new LinkedHashMap<>();
                metadata.put("fromStatus", "ACTIVE");
                metadata.put("toStatus", "DISABLED");
                metadata.put("sessionsRevoked", revocation.sessionsRevoked());
                metadata.put("tokensRevoked", revocation.tokensRevoked());
                // B4: reason is kept only in the audit metadata (never on the account row or in content).
                if (reason != null) metadata.put("reason", reason);
                audit.success("USER_DISABLED", "PLATFORM", "USER", id, null, metadata);
            } else {
                // Restore only: ACTIVE, no auth_version bump, no session/token resurrection.
                db.update("UPDATE app_user SET status = 'ACTIVE', disabled_at = NULL, disabled_by = NULL, "
                        + "disabled_reason = NULL, updated_at = ? WHERE id = ?", now, id);
                Map<String, Object> metadata = new LinkedHashMap<>();
                metadata.put("fromStatus", "DISABLED");
                metadata.put("toStatus", "ACTIVE");
                if (reason != null) metadata.put("reason", reason);
                audit.success("USER_ENABLED", "PLATFORM", "USER", id, null, metadata);
            }
            return toSummary(loadUserWithCount(id));
        });
    }

    // ------------------------------------------------------------------ B5

    public TemporaryPasswordResult resetPassword(String userId) {
        access.requireAdmin();
        String id = canonicalUserId(userId);

        String temporaryPassword = AdminPasswords.generate(passwords);
        String passwordHash = AdminPasswords.hash(passwords, temporaryPassword);
        String now = Times.now();

        AdminUserSummary summary = tx.execute(status -> {
            Map<String, Object> target = db.one("SELECT * FROM app_user WHERE id = ? FOR UPDATE", id);
            if (target == null) throw userNotFound();
            // Password reset is allowed for ANY account including self and the last active admin;
            // account status is deliberately left untouched (a DISABLED account stays DISABLED).
            db.update("UPDATE app_user SET password_hash = ?, must_change_password = 1, "
                    + "auth_version = auth_version + 1, updated_at = ? WHERE id = ?",
                    passwordHash, now, id);
            RevocationResult revocation = revokeSessionsAndTokens(id, now, SESSION_REVOKE_REASON_RESET);
            Map<String, Object> metadata = new LinkedHashMap<>();
            metadata.put("mustChangePassword", true);
            metadata.put("sessionsRevoked", revocation.sessionsRevoked());
            metadata.put("tokensRevoked", revocation.tokensRevoked());
            // Never includes the temporary password or its hash.
            audit.success("AUTH_PASSWORD_RESET", "PLATFORM", "USER", id, null, metadata);
            return toSummary(loadUserWithCount(id));
        });
        return new TemporaryPasswordResult(summary, temporaryPassword);
    }

    // ------------------------------------------------------------------ helpers

    private record RevocationResult(int sessionsRevoked, int tokensRevoked) {}

    /** Revokes every not-yet-revoked session and refresh token of the user (counts for audit metadata). */
    private RevocationResult revokeSessionsAndTokens(String userId, String now, String reason) {
        int sessionsRevoked = db.update(
                "UPDATE auth_session SET status = 'REVOKED', revoked_at = ?, revoke_reason = ?, updated_at = ? "
                        + "WHERE user_id = ? AND status <> 'REVOKED'",
                now, reason, now, userId);
        int tokensRevoked = db.update("UPDATE auth_refresh_token SET revoked_at = ? WHERE revoked_at IS NULL "
                + "AND session_id IN (SELECT id FROM auth_session WHERE user_id = ?)", now, userId);
        return new RevocationResult(sessionsRevoked, tokensRevoked);
    }

    private Map<String, Object> loadUserWithCount(String userId) {
        return db.one("SELECT u.*, " + COURSE_COUNT_SQL + " AS course_count FROM app_user u WHERE u.id = ?", userId);
    }

    private static AdminUserSummary toSummary(Map<String, Object> row) {
        return new AdminUserSummary(
                Db.str(row, "id"),
                Db.str(row, "username"),
                Db.str(row, "display_name"),
                Db.str(row, "platform_role"),
                Db.str(row, "status"),
                Db.bool(row, "must_change_password"),
                Db.str(row, "created_at"),
                Db.longVal(row, "course_count"),
                Db.str(row, "disabled_at"),
                Db.str(row, "disabled_by"));
    }

    /** Path IDs are validated like a lookup: malformed and missing both yield USER_NOT_FOUND. */
    private static String canonicalUserId(String raw) {
        String id = Ids.uuidOrNull(raw);
        if (id == null) throw userNotFound();
        return id;
    }

    private static ApiException userNotFound() {
        return ApiException.notFound("USER_NOT_FOUND", "用户不存在或不可访问。");
    }

    private static ApiException usernameUnavailable() {
        return ApiException.conflict("USERNAME_UNAVAILABLE", "该用户名不可用，请更换后重试。");
    }
}
