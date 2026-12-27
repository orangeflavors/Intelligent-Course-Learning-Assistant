package cn.icla.web;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.util.ContentCachingResponseWrapper;

import java.io.IOException;

/**
 * Buffers ordinary JSON responses so completed idempotent responses can be snapshotted.
 * SSE streams are deliberately excluded: they must flush incrementally to the browser.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 5)
public class ResponseCaptureFilter extends OncePerRequestFilter {
    public static final String WRAPPER_ATTR = "icla.responseWrapper";

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String uri = request.getRequestURI();
        return uri == null || !uri.startsWith("/api/v1/") || uri.endsWith("/stream");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        ContentCachingResponseWrapper wrapper = new ContentCachingResponseWrapper(response);
        request.setAttribute(WRAPPER_ATTR, wrapper);
        try {
            chain.doFilter(request, wrapper);
        } finally {
            try {
                // JSON is always UTF-8; make the charset explicit for CLI clients and proxies.
                String contentType = wrapper.getContentType();
                if (contentType != null && contentType.toLowerCase().startsWith("application/json")
                        && !contentType.toLowerCase().contains("charset=")) {
                    wrapper.setContentType("application/json; charset=utf-8");
                }
                wrapper.copyBodyToResponse();
            } catch (IllegalStateException ignored) {
                // Response may already be committed by an error path; nothing more to copy.
            }
        }
    }
}
