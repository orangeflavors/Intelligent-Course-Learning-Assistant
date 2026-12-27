package cn.icla.course;

import cn.icla.audit.AuditService;
import cn.icla.common.ApiException;
import cn.icla.common.AuthContext;
import cn.icla.common.Db;
import cn.icla.common.Ids;
import cn.icla.common.Times;
import cn.icla.common.Validate;
import cn.icla.config.IclaProperties;
import cn.icla.security.RateLimiter;
import cn.icla.service.AccessService;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Invite-code metadata/generation (C5, C6) and redemption (C7).
 *
 * Security properties:
 *  - only the HMAC-SHA-256 digest and the last four characters are persisted;
 *  - the plaintext is returned exactly once in the C6 success response (the shared idempotency
 *    interceptor strips "code" from its replay snapshot);
 *  - rotation and redemption take the course row lock first (then the invite row), so a course
 *    never has two ACTIVE invites and old codes stop working atomically.
 */
@Service
public class InviteService {
    static final String INVALID_CODE_MESSAGE = "邀请码无效或已失效。";
    private static final int GENERATE_LIMIT = 10;
    private static final int REDEEM_LIMIT = 10;
    private static final int WINDOW_SECONDS = 3600;
    private static final int HASH_ATTEMPTS = 5;

    public record RedeemOutcome(int status, Map<String, Object> body) {}

    private final Db db;
    private final AccessService access;
    private final AuditService audit;
    private final RateLimiter rateLimiter;
    private final IclaProperties props;
    private final TransactionTemplate tx;

    public InviteService(Db db, AccessService access, AuditService audit, RateLimiter rateLimiter,
                         IclaProperties props, PlatformTransactionManager txManager) {
        this.db = db;
        this.access = access;
        this.audit = audit;
        this.rateLimiter = rateLimiter;
        this.props = props;
        this.tx = new TransactionTemplate(txManager);
    }

    /** C5: current ACTIVE invite metadata, never the plaintext. */
    public Map<String, Object> currentInvite(String courseId) {
        access.requireTeacher(courseId);
        Map<String, Object> row = db.one(
                "SELECT i.*, u.display_name AS creator_display_name FROM course_invite i "
                        + "LEFT JOIN app_user u ON u.id = i.created_by "
                        + "WHERE i.course_id = ? AND i.status = 'ACTIVE' "
                        + "ORDER BY i.created_at DESC, i.id DESC LIMIT 1", courseId);
        Map<String, Object> out = new LinkedHashMap<>();
        if (row == null) {
            out.put("active", false);
            return out;
        }
        String last4 = Db.str(row, "code_hint");
        out.put("active", true);
        out.put("maskedCode", InviteCodes.maskedFromLast4(last4));
        out.put("last4", last4);
        out.put("createdAt", Db.str(row, "created_at"));
        out.put("createdBy", CourseViews.teacherRef(Db.str(row, "created_by"), Db.str(row, "creator_display_name")));
        return out;
    }

    /** C6: rotate the course's invite code. Returns the plaintext code once. */
    public Map<String, Object> rotate(String courseId) {
        AuthContext.AuthUser actor = access.actor();
        access.requireTeacher(courseId);
        rateLimiter.acquire("INVITE_GENERATE", courseId, GENERATE_LIMIT, WINDOW_SECONDS);

        return tx.execute(status -> {
            Map<String, Object> locked = db.one("SELECT * FROM course WHERE id = ? FOR UPDATE", courseId);
            if (locked == null) throw ApiException.resourceNotFound();
            access.requireTeacher(courseId);

            List<Map<String, Object>> activeInvites = db.list(
                    "SELECT id FROM course_invite WHERE course_id = ? AND status = 'ACTIVE' FOR UPDATE", courseId);
            boolean reset = !activeInvites.isEmpty();
            String now = Times.now();
            String newInviteId = Ids.newId();

            // Revoke the old ACTIVE code(s) in the same transaction; the new row points back to
            // its replacement. If no new code can be generated the transaction rolls back and
            // the old code stays valid.
            db.update("UPDATE course_invite SET status = 'REVOKED', revoked_at = ?, revoked_by = ?, "
                            + "revoked_by_invite_id = ? WHERE course_id = ? AND status = 'ACTIVE'",
                    now, actor.userId(), newInviteId, courseId);

            for (int attempt = 0; attempt < HASH_ATTEMPTS; attempt++) {
                String normalized = InviteCodes.generate();
                String digest = InviteCodes.hash(props.security.hmacSecret, normalized);
                String last4 = InviteCodes.last4(normalized);
                try {
                    db.insert("INSERT INTO course_invite (id, course_id, code_hash, code_hint, status, created_by, created_at) "
                                    + "VALUES (?, ?, ?, ?, 'ACTIVE', ?, ?)",
                            newInviteId, courseId, digest, last4, actor.userId(), now);
                    Map<String, Object> metadata = new LinkedHashMap<>();
                    metadata.put("reset", reset);
                    audit.success("INVITE_ROTATED", "COURSE", "COURSE_INVITE", newInviteId, courseId, metadata);

                    Map<String, Object> out = new LinkedHashMap<>();
                    out.put("courseId", courseId);
                    out.put("code", InviteCodes.format(normalized));
                    out.put("maskedCode", InviteCodes.maskedFromLast4(last4));
                    out.put("last4", last4);
                    out.put("reset", reset);
                    out.put("createdAt", now);
                    return out;
                } catch (DuplicateKeyException collision) {
                    // Digest collision with another code: try a fresh random code.
                }
            }
            throw ApiException.conflictRetryable("INVITE_CONFLICT", "邀请码生成冲突，请稍后重试。", 1);
        });
    }

    /**
     * C7: redeem an invite code as a STUDENT.
     * - ACTIVE member -> 200, alreadyMember=true
     * - REMOVED member -> restore the same row -> 200, alreadyMember=false
     * - new member -> 201, alreadyMember=false
     * Any unknown/revoked/disabled-course code yields the same 422 INVITE_CODE_INVALID.
     */
    public RedeemOutcome redeem(Map<String, Object> body) {
        AuthContext.AuthUser actor = access.actor();
        access.requireStudent();
        rateLimiter.acquire("INVITE_REDEEM", actor.userId(), REDEEM_LIMIT, WINDOW_SECONDS);

        Object raw = body == null ? null : body.get("code");
        if (raw == null) throw Validate.fail("code", "REQUIRED", "邀请码为必填项。");
        if (!(raw instanceof String codeText)) throw Validate.fail("code", "INVALID", "邀请码必须为字符串。");
        String normalized = InviteCodes.normalizeOrNull(codeText);
        if (normalized == null) throw invalidCode();
        String digest = InviteCodes.hash(props.security.hmacSecret, normalized);

        // Non-locking lookup only to learn which course row to lock first.
        Map<String, Object> inviteRef = db.one(
                "SELECT id, course_id FROM course_invite WHERE code_hash = ?", digest);
        if (inviteRef == null) throw invalidCode();
        final String inviteId = Db.str(inviteRef, "id");
        final String courseId = Db.str(inviteRef, "course_id");

        return tx.execute(status -> {
            Map<String, Object> course = db.one("SELECT * FROM course WHERE id = ? FOR UPDATE", courseId);
            if (course == null) throw invalidCode();
            Map<String, Object> invite = db.one("SELECT * FROM course_invite WHERE id = ? FOR UPDATE", inviteId);
            if (invite == null || !"ACTIVE".equals(invite.get("status"))
                    || !digest.equals(Db.str(invite, "code_hash"))
                    || !courseId.equals(Db.str(invite, "course_id"))) {
                throw invalidCode();
            }
            if (!"ACTIVE".equals(course.get("status"))) throw invalidCode();

            String now = Times.now();
            String userId = actor.userId();
            Map<String, Object> member = db.one(
                    "SELECT * FROM course_member WHERE course_id = ? AND user_id = ? FOR UPDATE", courseId, userId);
            boolean alreadyMember;
            boolean restored = false;
            String joinedAt;
            String memberId;

            if (member != null && !"STUDENT".equals(member.get("member_role"))) {
                // A STUDENT platform account must never be treated as a teacher membership.
                throw ApiException.forbidden();
            }
            if (member != null && "ACTIVE".equals(member.get("status"))) {
                alreadyMember = true;
                joinedAt = Db.str(member, "joined_at");
                memberId = Db.str(member, "id");
            } else if (member != null) {
                alreadyMember = false;
                restored = true;
                joinedAt = now;
                memberId = Db.str(member, "id");
                db.update("UPDATE course_member SET status = 'ACTIVE', joined_at = ?, removed_at = NULL, "
                                + "removed_by = NULL, updated_at = ? WHERE id = ?",
                        now, now, memberId);
            } else {
                alreadyMember = false;
                joinedAt = now;
                memberId = Ids.newId();
                db.insert("INSERT INTO course_member (id, course_id, user_id, member_role, status, joined_at, created_at, updated_at) "
                                + "VALUES (?, ?, ?, 'STUDENT', 'ACTIVE', ?, ?, ?)",
                        memberId, courseId, userId, now, now, now);
            }

            Map<String, Object> metadata = new LinkedHashMap<>();
            metadata.put("inviteId", inviteId);
            metadata.put("alreadyMember", alreadyMember);
            metadata.put("restored", restored);
            audit.success("INVITE_REDEEMED", "COURSE", "COURSE_MEMBER", memberId, courseId, metadata);

            Map<String, Object> courseRow = db.one("SELECT c.*, u.display_name AS teacher_display_name FROM course c "
                    + "JOIN app_user u ON u.id = c.teacher_id WHERE c.id = ?", courseId);
            if (courseRow == null) throw ApiException.internal();
            Map<String, Object> summary = CourseViews.studentSummary(courseRow,
                    Db.str(courseRow, "teacher_display_name"), joinedAt);
            Map<String, Object> membership = new LinkedHashMap<>();
            membership.put("memberRole", "STUDENT");
            membership.put("status", "ACTIVE");
            membership.put("joinedAt", joinedAt);
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("course", summary);
            out.put("membership", membership);
            out.put("alreadyMember", alreadyMember);
            return new RedeemOutcome(alreadyMember || restored ? 200 : 201, out);
        });
    }

    private static ApiException invalidCode() {
        return ApiException.unprocessable("INVITE_CODE_INVALID", INVALID_CODE_MESSAGE);
    }
}
