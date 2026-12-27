package cn.icla.course;

import cn.icla.idempotency.Idempotent;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * C7 lives on its own exact path so it can never be captured by the
 * /api/v1/courses/{courseId}/... route family.
 */
@RestController
@RequestMapping("/api/v1/course-invitations")
public class CourseInvitationController {
    private final InviteService inviteService;

    public CourseInvitationController(InviteService inviteService) {
        this.inviteService = inviteService;
    }

    /** C7. */
    @PostMapping("/redeem")
    @Idempotent
    public ResponseEntity<Map<String, Object>> redeem(@RequestBody Map<String, Object> body) {
        InviteService.RedeemOutcome outcome = inviteService.redeem(body);
        return ResponseEntity.status(outcome.status()).body(outcome.body());
    }
}
