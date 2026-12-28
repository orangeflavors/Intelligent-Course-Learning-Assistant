package cn.icla.content;

import cn.icla.common.Db;
import cn.icla.common.Json;
import cn.icla.common.Text;
import cn.icla.common.Times;
import com.fasterxml.jackson.core.type.TypeReference;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Assembles API views (MaterialSummary / VersionDetail / IngestTask / ChunkPreview) from rows.
 * Role-specific fields are never leaked across views: students get no draft/versionCount and
 * admin task views carry no material relation or title.
 */
@Component
public class ContentViews {
    private final Db db;

    public ContentViews(Db db) {
        this.db = db;
    }

    public record Publishability(boolean canPublish, List<Map<String, Object>> blockingReasons) {}

    // ------------------------------------------------------------------ publishability

    public boolean hasActiveTask(String versionId) {
        return db.count("SELECT COUNT(*) FROM ingest_task WHERE version_id = ? AND status IN ('QUEUED','RUNNING')",
                versionId) > 0;
    }

    public String activeEmbeddingSpaceId() {
        Map<String, Object> row = db.one(
                "SELECT id FROM embedding_space WHERE status = 'ACTIVE' ORDER BY activated_at DESC, id DESC LIMIT 1");
        return row == null ? null : Db.str(row, "id");
    }

    public Publishability publishability(Map<String, Object> version, Map<String, Object> material,
                                         String courseStatus) {
        List<Map<String, Object>> reasons = new ArrayList<>();
        String status = Db.str(version, "status");
        if (!"PENDING_PUBLISH".equals(status)) {
            reasons.add(reason("VERSION_NOT_PENDING_PUBLISH", "版本尚未完成入库或当前状态不可发布。"));
        }
        if (material == null || material.get("deleted_at") != null || "DELETED".equals(material.get("status"))) {
            reasons.add(reason("MATERIAL_DELETED", "资料已删除，无法发布。"));
        } else if ("WITHDRAWN".equals(material.get("status"))) {
            reasons.add(reason("MATERIAL_WITHDRAWN", "资料已撤回，恢复后方可发布。"));
        }
        if (courseStatus != null && !"ACTIVE".equals(courseStatus)) {
            reasons.add(reason("COURSE_DISABLED", "课程已停用，暂不可发布。"));
        }
        if (hasActiveTask(Db.str(version, "id"))) {
            reasons.add(reason("INGEST_TASK_ACTIVE", "版本仍有进行中的入库任务。"));
        }
        if ("PENDING_PUBLISH".equals(status)) {
            String activeSpace = activeEmbeddingSpaceId();
            String space = Db.str(version, "embedding_space_id");
            if (space == null || activeSpace == null || !space.equals(activeSpace)) {
                reasons.add(reason("EMBEDDING_SPACE_MISMATCH", "索引空间需要重建或校验后才能发布。"));
            }
        }
        return new Publishability(reasons.isEmpty(), reasons);
    }

    private static Map<String, Object> reason(String code, String message) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("code", code);
        m.put("message", message);
        return m;
    }

    // ------------------------------------------------------------------ material summaries

    public Map<String, Object> materialSummary(Map<String, Object> material, boolean teacher) {
        return materialSummaries(List.of(material), teacher).get(0);
    }

    public List<Map<String, Object>> materialSummaries(List<Map<String, Object>> materials, boolean teacher) {
        if (materials.isEmpty()) return List.of();
        List<String> ids = new ArrayList<>();
        Set<String> kbIds = new LinkedHashSet<>();
        for (Map<String, Object> m : materials) {
            ids.add(Db.str(m, "id"));
            String kbId = Db.str(m, "kb_id");
            if (kbId != null) kbIds.add(kbId);
        }
        String placeholders = String.join(",", Collections.nCopies(ids.size(), "?"));
        List<Map<String, Object>> versions = db.list(
                "SELECT * FROM material_version WHERE material_id IN (" + placeholders
                        + ") ORDER BY version_no DESC, id DESC", ids.toArray());
        Map<String, List<Map<String, Object>>> byMaterial = new HashMap<>();
        for (Map<String, Object> v : versions) {
            byMaterial.computeIfAbsent(Db.str(v, "material_id"), k -> new ArrayList<>()).add(v);
        }
        Map<String, String> kbNames = new HashMap<>();
        if (!kbIds.isEmpty()) {
            String kbPlaceholders = String.join(",", Collections.nCopies(kbIds.size(), "?"));
            for (Map<String, Object> kb : db.list(
                    "SELECT id, name FROM knowledge_base WHERE id IN (" + kbPlaceholders + ")", kbIds.toArray())) {
                kbNames.put(Db.str(kb, "id"), Db.str(kb, "name"));
            }
        }
        List<Map<String, Object>> out = new ArrayList<>(materials.size());
        for (Map<String, Object> m : materials) {
            out.add(buildMaterialSummary(m, teacher, byMaterial.getOrDefault(Db.str(m, "id"), List.of()),
                    kbNames.get(Db.str(m, "kb_id"))));
        }
        return out;
    }

    private Map<String, Object> buildMaterialSummary(Map<String, Object> material, boolean teacher,
                                                     List<Map<String, Object>> versions, String kbName) {
        String effectiveId = Db.str(material, "effective_version_id");
        Map<String, Object> effective = null;
        for (Map<String, Object> v : versions) {
            if (Objects.equals(effectiveId, Db.str(v, "id"))) {
                effective = v;
                break;
            }
        }
        String fileType = effective == null ? null : Db.str(effective, "file_type");
        if (fileType == null) {
            for (Map<String, Object> v : versions) {
                if (v.get("deleted_at") == null) {
                    fileType = Db.str(v, "file_type");
                    break;
                }
            }
        }
        if (fileType == null) {
            for (Map<String, Object> v : versions) {
                fileType = Db.str(v, "file_type");
                if (fileType != null) break;
            }
        }
        Map<String, Object> effectiveView = null;
        if (effective != null) {
            effectiveView = new LinkedHashMap<>();
            effectiveView.put("id", effective.get("id"));
            effectiveView.put("versionNo", Db.integer(effective, "version_no", 0));
            effectiveView.put("publishedAt", effective.get("published_at"));
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", material.get("id"));
        out.put("courseId", material.get("course_id"));
        out.put("kbId", material.get("kb_id"));
        out.put("kbName", kbName == null ? "" : kbName);
        out.put("title", material.get("title"));
        out.put("fileType", fileType);
        out.put("status", material.get("status"));
        out.put("effectiveVersion", effectiveView);
        if (teacher) {
            Map<String, Object> draft = null;
            for (Map<String, Object> v : versions) {
                if (v.get("deleted_at") != null) continue;
                if (Objects.equals(effectiveId, Db.str(v, "id"))) continue;
                if (ContentConstants.DRAFT_DISPLAY_STATUSES.contains(Db.str(v, "status"))) {
                    draft = v;
                    break;
                }
            }
            Map<String, Object> draftView = null;
            if (draft != null) {
                draftView = new LinkedHashMap<>();
                draftView.put("id", draft.get("id"));
                draftView.put("versionNo", Db.integer(draft, "version_no", 0));
                draftView.put("status", draft.get("status"));
            }
            out.put("draftVersion", draftView);
            int versionCount = 0;
            for (Map<String, Object> v : versions) {
                if (v.get("deleted_at") == null) versionCount++;
            }
            out.put("versionCount", versionCount);
        }
        out.put("createdAt", material.get("created_at"));
        out.put("updatedAt", material.get("updated_at"));
        return out;
    }

    // ------------------------------------------------------------------ version details

    public Map<String, Object> versionDetail(Map<String, Object> version, Map<String, Object> material,
                                             String courseStatus) {
        return versionDetail(version, material, courseStatus, publishability(version, material, courseStatus));
    }

    public Map<String, Object> versionDetail(Map<String, Object> version, Map<String, Object> material,
                                             String courseStatus, Publishability publishability) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", version.get("id"));
        out.put("materialId", version.get("material_id"));
        out.put("courseId", material.get("course_id"));
        out.put("materialTitle", material.get("title"));
        out.put("kbId", material.get("kb_id"));
        out.put("versionNo", Db.integer(version, "version_no", 0));
        out.put("status", version.get("status"));
        out.put("fileType", version.get("file_type"));
        out.put("originalFilename", version.get("original_filename"));
        out.put("sizeBytes", Db.longVal(version, "size_bytes"));
        out.put("pageCount", nullableInt(version, "page_count"));
        out.put("slideCount", nullableInt(version, "slide_count"));
        out.put("extractedCharCount", Db.integer(version, "extracted_char_count", 0));
        out.put("chunkCount", Db.integer(version, "chunk_count", 0));
        out.put("warningCount", Db.integer(version, "warning_count", 0));
        out.put("failureCode", version.get("failure_code"));
        out.put("failureStage", version.get("failure_stage"));
        out.put("retryable", Db.bool(version, "retryable"));
        out.put("canPublish", publishability.canPublish());
        out.put("isEffective", Objects.equals(version.get("id"), material.get("effective_version_id")));
        out.put("createdAt", version.get("created_at"));
        out.put("processingStartedAt", version.get("processing_started_at"));
        out.put("processedAt", version.get("processed_at"));
        out.put("publishedBy", version.get("published_by"));
        out.put("publishedAt", version.get("published_at"));
        out.put("supersededAt", version.get("superseded_at"));
        out.put("cancelledAt", version.get("cancelled_at"));
        out.put("warnings", warnings(version));
        out.put("previewRevision", Db.integer(version, "preview_revision", 1));
        return out;
    }

    public List<Map<String, Object>> warnings(Map<String, Object> version) {
        return Json.readMapList(Db.str(version, "warnings_json"));
    }

    // ------------------------------------------------------------------ tasks

    public Map<String, Object> teacherTaskView(Map<String, Object> row) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", row.get("id"));
        out.put("versionId", row.get("version_id"));
        out.put("materialId", row.get("material_id"));
        out.put("materialTitle", row.get("material_title"));
        out.put("versionNo", nullableInt(row, "version_no"));
        out.put("courseId", row.get("course_id"));
        appendTaskCommon(out, row);
        return out;
    }

    public Map<String, Object> adminTaskView(Map<String, Object> row) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", row.get("id"));
        out.put("courseId", row.get("course_id"));
        out.put("versionId", row.get("version_id"));
        appendTaskCommon(out, row);
        return out;
    }

    private static void appendTaskCommon(Map<String, Object> out, Map<String, Object> row) {
        out.put("attemptNo", Db.integer(row, "attempt_no", 1));
        out.put("status", row.get("status"));
        out.put("stage", row.get("stage"));
        out.put("progress", Db.integer(row, "progress", 0));
        out.put("errorCode", row.get("error_code"));
        out.put("errorMessage", row.get("error_detail"));
        out.put("retryable", Db.bool(row, "retryable"));
        out.put("requestId", row.get("request_id"));
        out.put("createdAt", row.get("created_at"));
        out.put("startedAt", row.get("started_at"));
        out.put("finishedAt", row.get("finished_at"));
        out.put("durationMs", durationMs(row));
    }

    private static Integer durationMs(Map<String, Object> row) {
        Instant started = Times.parse(Db.str(row, "started_at"));
        Instant finished = Times.parse(Db.str(row, "finished_at"));
        if (started == null || finished == null) return null;
        long ms = Math.max(0L, Duration.between(started, finished).toMillis());
        return ms > Integer.MAX_VALUE ? Integer.MAX_VALUE : (int) ms;
    }

    // ------------------------------------------------------------------ chunk previews

    public Map<String, Object> chunkPreview(Map<String, Object> row) {
        String text = Db.str(row, "text");
        List<String> heading = headingPath(row);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("chunkId", row.get("id"));
        out.put("chunkNo", Db.integer(row, "chunk_no", 0));
        out.put("text", text == null ? "" : text);
        out.put("locator", chunkLocator(row, heading));
        out.put("locatorLabel", row.get("locator_label"));
        if (!heading.isEmpty()) out.put("headingPath", heading);
        out.put("charCount", Text.cpLength(text == null ? "" : text));
        return out;
    }

    private static Map<String, Object> chunkLocator(Map<String, Object> row, List<String> heading) {
        String type = Db.str(row, "locator_type");
        Map<String, Object> loc = new LinkedHashMap<>();
        loc.put("type", type);
        switch (type == null ? "" : type) {
            case "PDF" -> {
                loc.put("pageStart", nullableInt(row, "page_start"));
                loc.put("pageEnd", nullableInt(row, "page_end"));
            }
            case "DOCX" -> {
                loc.put("paragraphStart", nullableInt(row, "paragraph_start"));
                loc.put("paragraphEnd", nullableInt(row, "paragraph_end"));
            }
            case "PPTX" -> {
                loc.put("slideStart", nullableInt(row, "slide_start"));
                loc.put("slideEnd", nullableInt(row, "slide_end"));
            }
            case "TXT", "MARKDOWN" -> {
                loc.put("lineStart", nullableInt(row, "line_start"));
                loc.put("lineEnd", nullableInt(row, "line_end"));
            }
            default -> {
                // Only the type marker for unexpected locator types.
            }
        }
        if (!heading.isEmpty()) loc.put("headingPath", heading);
        return loc;
    }

    private static List<String> headingPath(Map<String, Object> row) {
        return readStringList(Db.str(row, "heading_path"));
    }

    public static List<String> readStringList(String json) {
        if (json == null || json.isBlank()) return List.of();
        try {
            List<String> parsed = Json.mapper().readValue(json, new TypeReference<List<String>>() {});
            return parsed == null ? List.of() : parsed;
        } catch (Exception e) {
            return List.of();
        }
    }

    private static Integer nullableInt(Map<String, Object> row, String key) {
        if (row == null || row.get(key) == null) return null;
        return Db.integer(row, key, 0);
    }
}
