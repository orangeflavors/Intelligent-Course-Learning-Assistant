package cn.icla.security;

import cn.icla.common.ApiError;
import cn.icla.common.ApiException;
import cn.icla.common.Json;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

@Component
public class ApiErrors {
    public void write(HttpServletResponse response, String requestId, ApiException ex) throws IOException {
        write(response, requestId, ex.status().value(), ex.code(), ex.getMessage(), ex.details(),
                ex.retryable(), ex.retryAfterSeconds());
    }

    public void write(HttpServletResponse response, String requestId, int status, String code, String message,
                      Object details, boolean retryable, Integer retryAfterSeconds) throws IOException {
        if (response.isCommitted()) return;
        response.resetBuffer();
        response.setStatus(status);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE + ";charset=UTF-8");
        response.setHeader("Cache-Control", "no-store");
        response.setHeader("X-Request-Id", requestId);
        if (retryAfterSeconds != null) response.setHeader("Retry-After", String.valueOf(Math.max(1, retryAfterSeconds)));
        if (status == 401) response.setHeader("WWW-Authenticate", "Bearer");
        ApiError body = new ApiError(requestId, code, message, details, retryable);
        response.getWriter().write(Json.write(body));
        response.flushBuffer();
    }
}
