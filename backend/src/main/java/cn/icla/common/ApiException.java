package cn.icla.common;

import org.springframework.http.HttpStatus;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Stable, client-safe error raised by application services. */
public class ApiException extends RuntimeException {
    private final HttpStatus status;
    private final String code;
    private final Object details;
    private final boolean retryable;
    private final Integer retryAfterSeconds;

    public ApiException(HttpStatus status, String code, String message, Object details,
                        boolean retryable, Integer retryAfterSeconds) {
        super(message, null, false, false);
        this.status = status;
        this.code = code;
        this.details = details;
        this.retryable = retryable;
        this.retryAfterSeconds = retryAfterSeconds;
    }

    public HttpStatus status() { return status; }
    public String code() { return code; }
    public Object details() { return details; }
    public boolean retryable() { return retryable; }
    public Integer retryAfterSeconds() { return retryAfterSeconds; }

    public static ApiException badRequest(String code, String message) {
        return new ApiException(HttpStatus.BAD_REQUEST, code, message, null, false, null);
    }

    public static ApiException badRequest(String message) {
        return badRequest("BAD_REQUEST", message);
    }

    public static ApiException validationField(String field, String fieldCode, String message) {
        Map<String, Object> issue = new LinkedHashMap<>();
        issue.put("field", field);
        issue.put("code", fieldCode);
        issue.put("message", message);
        return validationFields(List.of(issue));
    }

    public static ApiException validationFields(List<? extends Map<String, Object>> fields) {
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("fields", fields);
        return new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "VALIDATION_FAILED",
                "请求参数校验失败，请检查后重试。", details, false, null);
    }

    public static ApiException unprocessable(String code, String message) {
        return new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, code, message, null, false, null);
    }

    public static ApiException unprocessable(String code, String message, Object details) {
        return new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, code, message, details, false, null);
    }

    public static ApiException unauthorized(String code, String message) {
        return new ApiException(HttpStatus.UNAUTHORIZED, code, message, null, false, null);
    }

    public static ApiException forbidden() {
        return new ApiException(HttpStatus.FORBIDDEN, "FORBIDDEN", "你没有执行该操作的权限。", null, false, null);
    }

    public static ApiException forbidden(String message) {
        return new ApiException(HttpStatus.FORBIDDEN, "FORBIDDEN", message, null, false, null);
    }

    public static ApiException courseDisabled() {
        return new ApiException(HttpStatus.FORBIDDEN, "COURSE_DISABLED", "当前课程已停用，暂不可访问课程内容。", null, false, null);
    }

    public static ApiException passwordChangeRequired() {
        return new ApiException(HttpStatus.FORBIDDEN, "PASSWORD_CHANGE_REQUIRED", "首次登录或密码被重置后须先修改密码。", null, false, null);
    }

    public static ApiException notFound(String code, String message) {
        return new ApiException(HttpStatus.NOT_FOUND, code, message, null, false, null);
    }

    public static ApiException resourceNotFound() {
        return notFound("RESOURCE_NOT_FOUND", "资源不存在或不可访问。");
    }

    public static ApiException gone(String code, String message) {
        return new ApiException(HttpStatus.GONE, code, message, null, false, null);
    }

    public static ApiException conflict(String code, String message) {
        return new ApiException(HttpStatus.CONFLICT, code, message, null, false, null);
    }

    public static ApiException conflict(String code, String message, Object details) {
        return new ApiException(HttpStatus.CONFLICT, code, message, details, false, null);
    }

    public static ApiException conflictRetryable(String code, String message, int retryAfterSeconds) {
        return new ApiException(HttpStatus.CONFLICT, code, message, null, true, retryAfterSeconds);
    }

    public static ApiException tooLarge(String code, String message) {
        return new ApiException(HttpStatus.PAYLOAD_TOO_LARGE, code, message, null, false, null);
    }

    public static ApiException unsupportedMedia(String code, String message) {
        return new ApiException(HttpStatus.UNSUPPORTED_MEDIA_TYPE, code, message, null, false, null);
    }

    public static ApiException rateLimited(int retryAfterSeconds) {
        return new ApiException(HttpStatus.TOO_MANY_REQUESTS, "RATE_LIMITED",
                "操作过于频繁，请稍后再试。", null, true, Math.max(1, retryAfterSeconds));
    }

    public static ApiException unavailable() {
        return new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "SERVICE_UNAVAILABLE",
                "服务暂时不可用，请稍后重试。", null, true, 3);
    }

    public static ApiException unavailable(String code, String message, int retryAfterSeconds) {
        return new ApiException(HttpStatus.SERVICE_UNAVAILABLE, code, message, null, true, retryAfterSeconds);
    }

    public static ApiException internal() {
        return new ApiException(HttpStatus.INTERNAL_SERVER_ERROR, "INTERNAL_ERROR",
                "服务处理失败，请稍后重试。", null, true, null);
    }
}
