package cn.icla.course;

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
import org.springframework.web.bind.annotation.RestController;

import java.net.URI;
import java.util.Map;

/** D1-D4: knowledge-base listing, creation, update and empty-KB deletion. */
@RestController
@RequestMapping("/api/v1")
public class KnowledgeBaseController {
    private final KnowledgeBaseService knowledgeBaseService;

    public KnowledgeBaseController(KnowledgeBaseService knowledgeBaseService) {
        this.knowledgeBaseService = knowledgeBaseService;
    }

    /** D1. */
    @GetMapping("/courses/{courseId}/knowledge-bases")
    public Map<String, Object> list(@PathVariable String courseId) {
        return knowledgeBaseService.list(courseId);
    }

    /** D2. */
    @PostMapping("/courses/{courseId}/knowledge-bases")
    @Idempotent
    public ResponseEntity<Map<String, Object>> create(@PathVariable String courseId,
                                                      @RequestBody Map<String, Object> body) {
        Map<String, Object> kb = knowledgeBaseService.create(courseId, body);
        return ResponseEntity.status(HttpStatus.CREATED)
                .location(URI.create("/api/v1/courses/" + courseId + "/knowledge-bases"))
                .body(kb);
    }

    /** D3. */
    @PatchMapping("/knowledge-bases/{kbId}")
    @Idempotent
    public Map<String, Object> update(@PathVariable String kbId, @RequestBody Map<String, Object> body) {
        return knowledgeBaseService.update(kbId, body);
    }

    /** D4. The confirmation header is validated before any resource lookup or business logic. */
    @DeleteMapping("/knowledge-bases/{kbId}")
    @Idempotent
    public ResponseEntity<Void> delete(@PathVariable String kbId,
                                       @RequestHeader(value = "X-Confirm-Resource", required = false) String confirm) {
        Confirmations.require(confirm, kbId);
        knowledgeBaseService.delete(kbId);
        return ResponseEntity.noContent().build();
    }
}
