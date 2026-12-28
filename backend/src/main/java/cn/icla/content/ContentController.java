package cn.icla.content;

import cn.icla.common.PageResult;
import cn.icla.idempotency.Idempotent;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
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
import org.springframework.web.multipart.MultipartHttpServletRequest;

import java.net.URI;
import java.util.Map;

/** E1–E17: materials, uploads, versions, preview/publish, tasks and course audit. */
@RestController
@RequestMapping("/api/v1")
public class ContentController {
    private final ContentQueryService queries;
    private final MaterialService materials;

    public ContentController(ContentQueryService queries, MaterialService materials) {
        this.queries = queries;
        this.materials = materials;
    }

    // ------------------------------------------------------------------ E1

    @GetMapping("/courses/{courseId}/materials")
    public PageResult<Map<String, Object>> listMaterials(@PathVariable String courseId,
                                                         @RequestParam Map<String, String> params) {
        return queries.listMaterials(courseId, params);
    }

    // ------------------------------------------------------------------ E2

    @PostMapping(value = "/courses/{courseId}/materials", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @Idempotent
    public ResponseEntity<Map<String, Object>> createMaterial(@PathVariable String courseId,
                                                              MultipartHttpServletRequest request) {
        Map<String, Object> out = materials.createMaterial(courseId, request);
        String id = nestedId(out.get("material"));
        return ResponseEntity.status(HttpStatus.CREATED)
                .location(URI.create("/api/v1/materials/" + id))
                .body(out);
    }

    // ------------------------------------------------------------------ E3

    @GetMapping("/materials/{materialId}")
    public Map<String, Object> materialDetail(@PathVariable String materialId) {
        return queries.materialDetail(materialId);
    }

    // ------------------------------------------------------------------ E4

    @PatchMapping("/materials/{materialId}")
    @Idempotent
    public ResponseEntity<Map<String, Object>> renameMaterial(@PathVariable String materialId,
                                                              @RequestBody Map<String, Object> body) {
        return ResponseEntity.ok(materials.renameMaterial(materialId, body));
    }

    // ------------------------------------------------------------------ E5

    @GetMapping("/materials/{materialId}/versions")
    public Map<String, Object> materialVersions(@PathVariable String materialId) {
        return queries.materialVersions(materialId);
    }

    // ------------------------------------------------------------------ E6

    @PostMapping(value = "/materials/{materialId}/versions", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @Idempotent
    public ResponseEntity<Map<String, Object>> createVersion(@PathVariable String materialId,
                                                             MultipartHttpServletRequest request) {
        Map<String, Object> out = materials.createVersion(materialId, request);
        if (Boolean.TRUE.equals(out.get("reused"))) {
            return ResponseEntity.ok(out);
        }
        String id = nestedId(out.get("version"));
        return ResponseEntity.status(HttpStatus.CREATED)
                .location(URI.create("/api/v1/versions/" + id))
                .body(out);
    }

    // ------------------------------------------------------------------ E7

    @GetMapping("/versions/{versionId}")
    public Map<String, Object> versionDetail(@PathVariable String versionId) {
        return queries.versionDetail(versionId);
    }

    // ------------------------------------------------------------------ E8

    @GetMapping("/versions/{versionId}/preview")
    public ResponseEntity<Map<String, Object>> preview(@PathVariable String versionId,
                                                       @RequestParam Map<String, String> params) {
        return queries.preview(versionId, params);
    }

    // ------------------------------------------------------------------ E9

    @PostMapping("/versions/{versionId}/publish")
    @Idempotent
    public ResponseEntity<Map<String, Object>> publish(@PathVariable String versionId,
                                                       @RequestHeader(value = "If-Match", required = false) String ifMatch,
                                                       @RequestBody(required = false) Map<String, Object> body) {
        return ResponseEntity.ok()
                .header("Cache-Control", "no-store")
                .body(materials.publish(versionId, ifMatch, body));
    }

    // ------------------------------------------------------------------ E10

    @PostMapping("/versions/{versionId}/retry")
    @Idempotent
    public ResponseEntity<Map<String, Object>> retryVersion(@PathVariable String versionId) {
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(materials.retryVersion(versionId));
    }

    // ------------------------------------------------------------------ E11

    @DeleteMapping("/versions/{versionId}")
    @Idempotent
    public ResponseEntity<Void> deleteVersion(@PathVariable String versionId,
                                              @RequestHeader(value = "X-Confirm-Resource", required = false) String confirm) {
        materials.deleteVersion(versionId, confirm);
        return ResponseEntity.noContent().build();
    }

    // ------------------------------------------------------------------ E12

    @PostMapping("/materials/{materialId}/withdraw")
    @Idempotent
    public ResponseEntity<Map<String, Object>> withdraw(@PathVariable String materialId) {
        return ResponseEntity.ok(materials.withdraw(materialId));
    }

    // ------------------------------------------------------------------ E13

    @PostMapping("/materials/{materialId}/restore")
    @Idempotent
    public ResponseEntity<Map<String, Object>> restore(@PathVariable String materialId) {
        return ResponseEntity.ok(materials.restore(materialId));
    }

    // ------------------------------------------------------------------ E14

    @DeleteMapping("/materials/{materialId}")
    @Idempotent
    public ResponseEntity<Void> deleteMaterial(@PathVariable String materialId,
                                               @RequestHeader(value = "X-Confirm-Resource", required = false) String confirm) {
        materials.deleteMaterial(materialId, confirm);
        return ResponseEntity.noContent().build();
    }

    // ------------------------------------------------------------------ E15

    @GetMapping("/courses/{courseId}/tasks")
    public PageResult<Map<String, Object>> listTasks(@PathVariable String courseId,
                                                     @RequestParam Map<String, String> params) {
        return queries.listTasks(courseId, params);
    }

    // ------------------------------------------------------------------ E16

    @GetMapping("/tasks/{taskId}")
    public Map<String, Object> taskDetail(@PathVariable String taskId) {
        return queries.taskDetail(taskId);
    }

    // ------------------------------------------------------------------ E17

    @GetMapping("/courses/{courseId}/audit-events")
    public PageResult<Map<String, Object>> auditEvents(@PathVariable String courseId,
                                                       @RequestParam Map<String, String> params) {
        return queries.auditEvents(courseId, params);
    }

    private static String nestedId(Object value) {
        if (value instanceof Map<?, ?> map) {
            Object id = map.get("id");
            if (id != null) return String.valueOf(id);
        }
        return "";
    }
}
