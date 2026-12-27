package cn.icla.course;

import cn.icla.audit.AuditService;
import cn.icla.common.ApiException;
import cn.icla.common.AuthContext;
import cn.icla.common.Db;
import cn.icla.common.PageArgs;
import cn.icla.common.PageResult;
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

/** C8 student roster and C9 student removal. QA data is intentionally never touched here. */
@Service
public class MemberService {
    private static final int WRITE_LIMIT = 120;
    private static final int WRITE_WINDOW_SECONDS = 60;

    private final Db db;
    private final AccessService access;
    private final AuditService audit;
    private final RateLimiter rateLimiter;
    private final TransactionTemplate tx;

    public MemberService(Db db, AccessService access, AuditService audit, RateLimiter rateLimiter,
                         PlatformTransactionManager txManager) {
        this.db = db;
        this.access = access;
        this.audit = audit;
        this.rateLimiter = rateLimiter;
        this.tx = new TransactionTemplate(txManager);
    }

    /** C8: paginated ACTIVE STUDENT roster, joinedAt ASC, userId ASC. */
    public PageResult<Map<String, Object>> listMembers(String courseId, Map<String, String> params) {
        access.requireTeacher(courseId);
        PageArgs page = Validate.page(params, 20, 100);
        String keyword = Validate.keyword(params);

        StringBuilder where = new StringBuilder(
                " WHERE cm.course_id = ? AND cm.member_role = 'STUDENT' AND cm.status = 'ACTIVE'");
        List<Object> args = new ArrayList<>();
        args.add(courseId);
        if (keyword != null) {
            String pattern = "%" + escapeLike(keyword.toLowerCase(Locale.ROOT)) + "%";
            where.append(" AND (LOWER(u.username) LIKE ? ESCAPE '!' OR LOWER(u.display_name) LIKE ? ESCAPE '!')");
            args.add(pattern);
            args.add(pattern);
        }
        String from = " FROM course_member cm JOIN app_user u ON u.id = cm.user_id";
        long total = db.count("SELECT COUNT(*)" + from + where, args.toArray());
        List<Object> pageArgs = new ArrayList<>(args);
        pageArgs.add(page.pageSize());
        pageArgs.add(page.offset());
        List<Map<String, Object>> rows = db.list(
                "SELECT cm.user_id, u.username, u.display_name, cm.status, cm.joined_at" + from + where
                        + " ORDER BY cm.joined_at ASC, cm.user_id ASC LIMIT ? OFFSET ?",
                pageArgs.toArray());
        List<Map<String, Object>> items = new ArrayList<>(rows.size());
        for (Map<String, Object> row : rows) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("userId", Db.str(row, "user_id"));
            item.put("username", Db.str(row, "username"));
            item.put("displayName", Db.str(row, "display_name"));
            item.put("status", Db.str(row, "status"));
            item.put("joinedAt", Db.str(row, "joined_at"));
            items.add(item);
        }
        return PageResult.of(items, page.page(), page.pageSize(), total);
    }

    /**
     * C9: remove an ACTIVE STUDENT. The confirmation header was already checked by the
     * controller; the course row is locked before the member row and ownership/status is
     * rechecked under the lock.
     */
    public void removeMember(String courseId, String userId) {
        access.requireTeacher(courseId);
        rateLimiter.acquire("WRITE", AuthContext.userId(), WRITE_LIMIT, WRITE_WINDOW_SECONDS);
        tx.executeWithoutResult(status -> {
            Map<String, Object> lockedCourse = db.one("SELECT * FROM course WHERE id = ? FOR UPDATE", courseId);
            if (lockedCourse == null) throw ApiException.resourceNotFound();
            Map<String, Object> course = access.requireTeacher(courseId);

            Map<String, Object> member = db.one(
                    "SELECT * FROM course_member WHERE course_id = ? AND user_id = ? FOR UPDATE", courseId, userId);
            boolean targetIsTeacher = userId.equals(Db.str(course, "teacher_id"))
                    || (member != null && "TEACHER".equals(member.get("member_role")));
            if (targetIsTeacher) {
                throw ApiException.conflict("CANNOT_REMOVE_COURSE_TEACHER", "不能移除本课教师。");
            }
            if (member == null || !"ACTIVE".equals(member.get("status"))
                    || !"STUDENT".equals(member.get("member_role"))) {
                throw ApiException.notFound("COURSE_MEMBER_NOT_FOUND", "课程成员不存在或不可访问。");
            }

            String now = Times.now();
            String actorId = AuthContext.userId();
            db.update("UPDATE course_member SET status = 'REMOVED', removed_at = ?, removed_by = ?, updated_at = ? "
                    + "WHERE id = ?", now, actorId, now, Db.str(member, "id"));
            Map<String, Object> metadata = new LinkedHashMap<>();
            metadata.put("memberId", Db.str(member, "id"));
            metadata.put("userId", userId);
            audit.success("MEMBER_REMOVED", "COURSE", "COURSE_MEMBER", userId, courseId, metadata);
        });
    }

    private static String escapeLike(String value) {
        StringBuilder sb = new StringBuilder(value.length() + 8);
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c == '!' || c == '%' || c == '_') sb.append('!');
            sb.append(c);
        }
        return sb.toString();
    }
}
