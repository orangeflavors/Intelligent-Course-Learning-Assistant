package cn.icla.content;

import cn.icla.common.ApiException;
import cn.icla.common.Validate;
import org.springframework.http.HttpStatus;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Stable enums, error codes and helpers shared by the content module. */
public final class ContentConstants {
    private ContentConstants() {}

    public static final String EMBEDDING_SPACE_ID = "local-hash-1024";

    public static final Set<String> FILE_TYPES = Set.of("PDF", "DOCX", "PPTX", "TXT", "MARKDOWN");

    public static final Set<String> ACTIVE_DRAFT_STATUSES = Set.of("PENDING", "PROCESSING", "PENDING_PUBLISH");
    public static final Set<String> REUSABLE_STATUSES = Set.of("PUBLISHED", "PENDING", "PROCESSING", "PENDING_PUBLISH");
    public static final Set<String> UNPUBLISHED_DRAFT_STATUSES = Set.of("PENDING", "PROCESSING", "PENDING_PUBLISH");
    public static final Set<String> CANCELLABLE_VERSION_STATUSES = Set.of("PENDING", "PROCESSING", "PENDING_PUBLISH", "FAILED");
    public static final Set<String> DELETABLE_VERSION_STATUSES = Set.of("PENDING", "PROCESSING", "PENDING_PUBLISH", "FAILED", "CANCELLED");
    public static final Set<String> DRAFT_DISPLAY_STATUSES = Set.of("PENDING", "PROCESSING", "PENDING_PUBLISH", "FAILED");
    public static final Set<String> TEACHER_MATERIAL_FILTERS = Set.of("UNPUBLISHED", "PUBLISHED", "WITHDRAWN");

    public static final Set<String> TASK_STATUSES = Set.of("QUEUED", "RUNNING", "SUCCEEDED", "FAILED", "CANCELLED");
    public static final Set<String> TASK_STAGES = Set.of("QUEUED", "PARSING", "EMBEDDING", "INDEXING", "DONE");

    public static final Set<String> NON_RETRYABLE_FAILURES =
            Set.of("NO_EXTRACTABLE_TEXT", "FILE_DECODE_FAILED", "DOCUMENT_PARSE_FAILED");

    public static String failureMessage(String code) {
        if (code == null) return "入库处理失败，请稍后重试。";
        return switch (code) {
            case "NO_EXTRACTABLE_TEXT" -> "未从文档中提取到可入库的文本内容，请检查文件后重新上传。";
            case "FILE_DECODE_FAILED" -> "文件文本解码失败，请确认文件编码后重新上传。";
            case "DOCUMENT_PARSE_FAILED" -> "文档解析失败，请检查文件完整性后重新上传。";
            case "STORAGE_FAILED" -> "原始文件暂时无法读取，请稍后重试。";
            case "INTERNAL_ERROR" -> "入库处理发生内部错误，请稍后重试。";
            default -> "入库处理失败，请稍后重试。";
        };
    }

    public static boolean failureRetryable(String code) {
        return code != null && !NON_RETRYABLE_FAILURES.contains(code);
    }

    /** 400 VALIDATION_FAILED for protocol headers (If-Match), with details.fields. */
    public static ApiException badHeaderField(String field, String fieldCode, String message) {
        Map<String, Object> issue = Validate.issue(field, fieldCode, message);
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("fields", List.of(issue));
        return new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_FAILED",
                "请求头校验失败，请检查后重试。", details, false, null);
    }

    /** 400 CONFIRMATION_REQUIRED for missing/mismatched X-Confirm-Resource (never echoes the target). */
    public static ApiException confirmationRequired() {
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("header", "X-Confirm-Resource");
        return new ApiException(HttpStatus.BAD_REQUEST, "CONFIRMATION_REQUIRED",
                "缺少或无效的删除确认请求头。", details, false, null);
    }

    public static ApiException materialNotFound() {
        return ApiException.notFound("MATERIAL_NOT_FOUND", "资料不存在或不可访问。");
    }

    public static ApiException versionNotFound() {
        return ApiException.notFound("VERSION_NOT_FOUND", "版本不存在或不可访问。");
    }

    public static ApiException taskNotFound() {
        return ApiException.notFound("TASK_NOT_FOUND", "任务不存在或不可访问。");
    }

    public static ApiException kbNotFound() {
        return ApiException.notFound("KB_NOT_FOUND", "知识库不存在或不可访问。");
    }
}
