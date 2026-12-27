package cn.icla.qa;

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
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

import java.net.URI;
import java.util.Map;

/** G1–G12 QA HTTP surface. Thin controller: validation, authorization and state live in services. */
@RestController
@RequestMapping("/api/v1")
public class QaController {
    private final QaSessionService sessions;
    private final QaAttemptService attempts;
    private final QaStreamService stream;

    public QaController(QaSessionService sessions, QaAttemptService attempts, QaStreamService stream) {
        this.sessions = sessions;
        this.attempts = attempts;
        this.stream = stream;
    }

    // G1
    @Idempotent
    @PostMapping("/courses/{courseId}/qa/sessions")
    public ResponseEntity<Map<String, Object>> createSession(@PathVariable String courseId,
                                                             @RequestBody(required = false) Map<String, Object> body) {
        Map<String, Object> created = sessions.createSession(courseId, body);
        String id = QaConstants.str(created, "id");
        return ResponseEntity.status(HttpStatus.CREATED)
                .location(URI.create("/api/v1/qa/sessions/" + id))
                .body(created);
    }

    // G2
    @GetMapping("/courses/{courseId}/qa/sessions")
    public Map<String, Object> listSessions(@PathVariable String courseId,
                                            @RequestParam Map<String, String> params) {
        return sessions.listSessions(courseId, params);
    }

    // G3
    @GetMapping("/qa/sessions/{sessionId}")
    public Map<String, Object> getSession(@PathVariable String sessionId) {
        return sessions.getSession(sessionId);
    }

    // G4
    @GetMapping("/qa/sessions/{sessionId}/turns")
    public Map<String, Object> listTurns(@PathVariable String sessionId,
                                         @RequestParam Map<String, String> params) {
        return sessions.listTurns(sessionId, params);
    }

    // G5
    @Idempotent
    @PatchMapping("/qa/sessions/{sessionId}")
    public Map<String, Object> updateTitle(@PathVariable String sessionId,
                                           @RequestBody(required = false) Map<String, Object> body) {
        return sessions.updateTitle(sessionId, body);
    }

    // G6
    @Idempotent
    @DeleteMapping("/qa/sessions/{sessionId}")
    public ResponseEntity<Void> deleteSession(@PathVariable String sessionId,
                                              @RequestHeader(value = "X-Confirm-Resource", required = false) String confirm) {
        sessions.deleteSession(sessionId, confirm);
        return ResponseEntity.noContent().build();
    }

    // G7
    @Idempotent
    @PostMapping("/qa/sessions/{sessionId}/turns")
    public ResponseEntity<Map<String, Object>> ask(@PathVariable String sessionId,
                                                   @RequestBody(required = false) Map<String, Object> body) {
        Map<String, Object> accepted = sessions.ask(sessionId, body);
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(accepted);
    }

    // G8
    @GetMapping("/qa/attempts/{attemptId}")
    public Map<String, Object> attempt(@PathVariable String attemptId) {
        return attempts.attempt(attemptId);
    }

    // G9
    @GetMapping("/qa/attempts/{attemptId}/stream")
    public ResponseEntity<StreamingResponseBody> stream(@PathVariable String attemptId,
                                                        @RequestParam(value = "afterSeq", required = false) String afterSeq,
                                                        @RequestHeader(value = "Last-Event-ID", required = false) String lastEventId) {
        return stream.open(attemptId, afterSeq, lastEventId);
    }

    // G10 (optional Idempotency-Key; naturally idempotent under the row lock)
    @Idempotent(required = false)
    @PostMapping("/qa/attempts/{attemptId}/stop")
    public Map<String, Object> stop(@PathVariable String attemptId) {
        return attempts.stop(attemptId);
    }

    // G11
    @Idempotent
    @PostMapping("/qa/turns/{turnId}/retry")
    public ResponseEntity<Map<String, Object>> retry(@PathVariable String turnId,
                                                     @RequestBody(required = false) Map<String, Object> body) {
        Map<String, Object> accepted = sessions.retry(turnId, body);
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(accepted);
    }

    // G12
    @GetMapping("/citations/{citationId}")
    public Map<String, Object> citation(@PathVariable String citationId) {
        return attempts.citation(citationId);
    }
}
