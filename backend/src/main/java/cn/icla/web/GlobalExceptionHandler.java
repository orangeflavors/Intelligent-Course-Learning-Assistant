package cn.icla.web;

import cn.icla.common.ApiError;
import cn.icla.common.ApiException;
import cn.icla.common.Ids;
import cn.icla.common.RequestContext;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.multipart.MultipartException;
import org.springframework.web.multipart.support.MissingServletRequestPartException;
import org.springframework.web.servlet.NoHandlerFoundException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@RestControllerAdvice
public class GlobalExceptionHandler {
    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    @ExceptionHandler(ApiException.class)
    public ResponseEntity<ApiError> handleApi(ApiException ex, HttpServletRequest request) {
        return build(ex.status(), ex.code(), ex.getMessage(), ex.details(), ex.retryable(), ex.retryAfterSeconds());
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<ApiError> malformed(HttpMessageNotReadableException ex) {
        return build(HttpStatus.BAD_REQUEST, "BAD_REQUEST", "请求体不是合法的 JSON。", null, false, null);
    }

    @ExceptionHandler(HttpMediaTypeNotSupportedException.class)
    public ResponseEntity<ApiError> mediaType(HttpMediaTypeNotSupportedException ex) {
        return build(HttpStatus.BAD_REQUEST, "BAD_REQUEST", "Content-Type 不符合接口要求。", null, false, null);
    }

    @ExceptionHandler({MissingServletRequestPartException.class, MissingServletRequestParameterException.class,
            MethodArgumentTypeMismatchException.class})
    public ResponseEntity<ApiError> missing(Exception ex) {
        String field = "request";
        if (ex instanceof MissingServletRequestParameterException m) field = m.getParameterName();
        else if (ex instanceof MissingServletRequestPartException m) field = m.getRequestPartName();
        else if (ex instanceof MethodArgumentTypeMismatchException m) field = m.getName();
        Map<String, Object> issue = new LinkedHashMap<>();
        issue.put("field", field);
        issue.put("code", "REQUIRED");
        issue.put("message", "缺少必需的请求参数或格式错误。");
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("fields", List.of(issue));
        return build(HttpStatus.UNPROCESSABLE_ENTITY, "VALIDATION_FAILED", "请求参数校验失败，请检查后重试。", details, false, null);
    }

    @ExceptionHandler(MaxUploadSizeExceededException.class)
    public ResponseEntity<ApiError> tooLarge(MaxUploadSizeExceededException ex) {
        return build(HttpStatus.PAYLOAD_TOO_LARGE, "FILE_TOO_LARGE", "文件超过 50 MiB 限制。", null, false, null);
    }

    @ExceptionHandler(MultipartException.class)
    public ResponseEntity<ApiError> multipart(MultipartException ex) {
        return build(HttpStatus.BAD_REQUEST, "BAD_REQUEST", "上传请求格式不正确。", null, false, null);
    }

    @ExceptionHandler({NoResourceFoundException.class, NoHandlerFoundException.class,
            HttpRequestMethodNotSupportedException.class})
    public ResponseEntity<ApiError> notFound(Exception ex) {
        return build(HttpStatus.NOT_FOUND, "RESOURCE_NOT_FOUND", "资源不存在或不可访问。", null, false, null);
    }

    @ExceptionHandler(DataAccessException.class)
    public ResponseEntity<ApiError> dataAccess(DataAccessException ex) {
        String requestId = requestId();
        log.error("Database failure requestId={} type={}", requestId, ex.getClass().getSimpleName());
        return build(HttpStatus.SERVICE_UNAVAILABLE, "SERVICE_UNAVAILABLE", "服务暂时不可用，请稍后重试。", null, true, 3);
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<ApiError> generic(Exception ex) {
        String requestId = requestId();
        log.error("Unhandled failure requestId={} type={}", requestId, ex.getClass().getName(), ex);
        return build(HttpStatus.INTERNAL_SERVER_ERROR, "INTERNAL_ERROR", "服务处理失败，请稍后重试。", null, true, null);
    }

    private static String requestId() {
        String id = RequestContext.requestId();
        return id == null ? Ids.newId() : id;
    }

    private static ResponseEntity<ApiError> build(HttpStatus status, String code, String message,
                                                 Object details, boolean retryable, Integer retryAfter) {
        String rid = requestId();
        ResponseEntity.BodyBuilder b = ResponseEntity.status(status)
                .contentType(MediaType.APPLICATION_JSON)
                .header("X-Request-Id", rid)
                .header("Cache-Control", "no-store");
        if (retryAfter != null) b.header("Retry-After", String.valueOf(Math.max(1, retryAfter)));
        if (status == HttpStatus.UNAUTHORIZED) b.header("WWW-Authenticate", "Bearer");
        return b.body(new ApiError(rid, code, message, details, retryable));
    }
}
