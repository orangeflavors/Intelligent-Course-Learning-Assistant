package cn.icla.course;

import cn.icla.common.PageResult;
import cn.icla.idempotency.Idempotent;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/** C1-C6, C8, C9: course, invite-code generation and roster endpoints. */
@RestController
@RequestMapping("/api/v1/courses")
public class CourseController {
    private final CourseService courseService;
    private final InviteService inviteService;
    private final MemberService memberService;

    public CourseController(CourseService courseService, InviteService inviteService, MemberService memberService) {
        this.courseService = courseService;
        this.inviteService = inviteService;
        this.memberService = memberService;
    }

    /** C1. */
    @GetMapping
    public PageResult<Map<String, Object>> list(@RequestParam Map<String, String> params) {
        return courseService.listMyCourses(params);
    }

    /** C2. */
    @PostMapping
    @Idempotent
    public ResponseEntity<Map<String, Object>> create(@RequestBody Map<String, Object> body) {
        return ResponseEntity.status(HttpStatus.CREATED).body(courseService.createCourse(body));
    }

    /** C3. */
    @GetMapping("/{courseId}")
    public Map<String, Object> summary(@PathVariable String courseId) {
        return courseService.getCourse(courseId);
    }

    /** C4. */
    @PatchMapping("/{courseId}")
    @Idempotent
    public Map<String, Object> update(@PathVariable String courseId, @RequestBody Map<String, Object> body) {
        return courseService.updateCourse(courseId, body);
    }

    /** C5. */
    @GetMapping("/{courseId}/invite-code")
    public Map<String, Object> currentInvite(@PathVariable String courseId) {
        return inviteService.currentInvite(courseId);
    }

    /** C6. */
    @PostMapping("/{courseId}/invite-code")
    @Idempotent
    public ResponseEntity<Map<String, Object>> rotateInvite(@PathVariable String courseId) {
        return ResponseEntity.status(HttpStatus.CREATED).body(inviteService.rotate(courseId));
    }

    /** C8. */
    @GetMapping("/{courseId}/members")
    public PageResult<Map<String, Object>> members(@PathVariable String courseId,
                                                   @RequestParam Map<String, String> params) {
        return memberService.listMembers(courseId, params);
    }

    /** C9. The confirmation header is validated before any resource lookup or business logic. */
    @DeleteMapping("/{courseId}/members/{userId}")
    @Idempotent
    public ResponseEntity<Void> removeMember(@PathVariable String courseId, @PathVariable String userId,
                                             @RequestHeader(value = "X-Confirm-Resource", required = false) String confirm) {
        Confirmations.require(confirm, userId);
        memberService.removeMember(courseId, userId);
        return ResponseEntity.noContent().build();
    }
}
