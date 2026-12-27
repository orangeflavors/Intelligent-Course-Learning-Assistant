package cn.icla.idempotency;

import cn.icla.common.ApiException;
import cn.icla.common.AuthContext;
import cn.icla.common.Db;
import cn.icla.common.Ids;
import cn.icla.common.Json;
import cn.icla.common.Times;
import cn.icla.web.ResponseCaptureFilter;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Component;
import org.springframework.util.StreamUtils;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.multipart.MultipartHttpServletRequest;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.HandlerMapping;
import org.springframework.web.util.ContentCachingResponseWrapper;
import org.springframework.web.util.WebUtils;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Pattern;

/**
 * Database-backed idempotency for annotated write endpoints. Only 2xx results are stored;
 * failed attempts release the key. One-time secrets are stripped from the stored snapshot.
 */
@Component
public class IdempotencyInterceptor implements HandlerInterceptor {
    private static final Logger log = LoggerFactory.getLogger(IdempotencyInterceptor.class);
    private static final Pattern KEY = Pattern.compile("[A-Za-z0-9._:-]{8,128}");
    private static final String RECORD_ATTR = "icla.idem.recordId";
    private static final String REPLAY_ATTR = "icla.idem.replayed";
    private static final long RETENTION_MS = 24L * 3600 * 1000;
    private static final long STALE_IN_PROGRESS_MS = 120_000L;

    private final Db db;
    private final ReplayAccessGuard replayGuard;

    public IdempotencyInterceptor(Db db, ReplayAccessGuard replayGuard) {
        this.db = db;
        this.replayGuard = replayGuard;
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) throws Exception {
        if (!(handler instanceof HandlerMethod hm)) return true;
        Idempotent ann = hm.getMethodAnnotation(Idempotent.class);
        if (ann == null) return true;
        String rawKey = request.getHeader("Idempotency-Key");
        if (rawKey == null || rawKey.isEmpty()) {
            if (ann.required()) throw ApiException.badRequest("IDEMPOTENCY_KEY_REQUIRED", "缺少 Idempotency-Key 请求头。");
            return true;
        }
        if (!KEY.matcher(rawKey).matches()) {
            throw ApiException.badRequest("IDEMPOTENCY_KEY_INVALID", "Idempotency-Key 格式不合法。");
        }
        AuthContext.AuthUser user = AuthContext.current();
        if (user == null) return true; // AuthFilter rejects unauthenticated calls before this interceptor.

        String method = request.getMethod().toUpperCase();
        String pattern = String.valueOf(request.getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE));
        String scope = method + " " + pattern;
        Map<String, String> vars = vars(request);
        String fingerprint = fingerprint(request, method);
        String now = Times.now();
        String expires = Times.format(Instant.now().plusMillis(RETENTION_MS));

        Map<String, Object> existing = find(user.userId(), scope, rawKey);
        if (existing != null && expired(existing, now)) {
            db.update("DELETE FROM idempotency_record WHERE id = ?", existing.get("id"));
            existing = null;
        }
        if (existing != null) {
            if ("IN_PROGRESS".equals(existing.get("state")) && stale(existing, now)) {
                db.update("DELETE FROM idempotency_record WHERE id = ?", existing.get("id"));
                existing = null;
            }
        }
        if (existing != null) {
            return handleExisting(existing, fingerprint, request, response, method, vars);
        }
        String rid = Ids.newId();
        try {
            db.insert("INSERT INTO idempotency_record (id,user_id,scope,idempotency_key,request_hash,state,created_at,expires_at) "
                            + "VALUES (?,?,?,?,?,'IN_PROGRESS',?,?)",
                    rid, user.userId(), scope, rawKey, fingerprint, now, expires);
            request.setAttribute(RECORD_ATTR, rid);
            return true;
        } catch (DuplicateKeyException race) {
            existing = find(user.userId(), scope, rawKey);
            if (existing == null) {
                // Extremely narrow race with a failed request releasing the key: retry as a fresh request.
                return preHandle(request, response, handler);
            }
            return handleExisting(existing, fingerprint, request, response, method, vars);
        }
    }

    private boolean handleExisting(Map<String, Object> rec, String fingerprint, HttpServletRequest request,
                                   HttpServletResponse response, String method, Map<String, String> vars) throws Exception {
        if (!fingerprint.equals(rec.get("request_hash"))) {
            throw ApiException.conflict("IDEMPOTENCY_KEY_REUSED", "同一个幂等键不能用于不同的请求。");
        }
        if ("IN_PROGRESS".equals(rec.get("state"))) {
            throw ApiException.conflictRetryable("IDEMPOTENCY_IN_PROGRESS", "相同请求正在处理中，请稍后重试。", 1);
        }
        int originalStatus = rec.get("response_status") instanceof Number n ? n.intValue() : 200;
        replayGuard.check(method, request.getRequestURI(), vars, originalStatus);
        request.setAttribute(REPLAY_ATTR, Boolean.TRUE);
        if (originalStatus == 204) {
            response.setStatus(204);
            response.setHeader("Idempotency-Replayed", "true");
            return false;
        }
        int replayStatus = originalStatus == 201 ? 200 : originalStatus;
        response.setStatus(replayStatus);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.setContentType("application/json;charset=UTF-8");
        response.setHeader("Cache-Control", "no-store");
        response.setHeader("Idempotency-Replayed", "true");
        String headersJson = Db.str(rec, "response_headers_json");
        if (headersJson != null) {
            Map<String, Object> headers = Json.readMap(headersJson);
            Object loc = headers.get("Location");
            if (loc instanceof String s && !s.isBlank()) response.setHeader("Location", s);
        }
        String body = Db.str(rec, "response_body_json");
        if (body != null) response.getWriter().write(body);
        return false;
    }

    @Override
    public void afterCompletion(HttpServletRequest request, HttpServletResponse response, Object handler, Exception ex) {
        Object rid = request.getAttribute(RECORD_ATTR);
        if (rid == null || Boolean.TRUE.equals(request.getAttribute(REPLAY_ATTR))) return;
        try {
            int status = response.getStatus();
            if (status >= 200 && status < 300) {
                Object wrapperObj = request.getAttribute(ResponseCaptureFilter.WRAPPER_ATTR);
                String rawBody = null;
                if (wrapperObj instanceof ContentCachingResponseWrapper wrapper) {
                    byte[] bytes = wrapper.getContentAsByteArray();
                    if (bytes.length > 0) rawBody = new String(bytes, StandardCharsets.UTF_8);
                }
                String sanitized = sanitize(rawBody);
                String location = response.getHeader("Location");
                String headersJson = null;
                if (location != null) {
                    Map<String, Object> h = new LinkedHashMap<>();
                    h.put("Location", location);
                    headersJson = Json.write(h);
                }
                String now = Times.now();
                String expires = Times.format(Instant.now().plusMillis(RETENTION_MS));
                db.update("UPDATE idempotency_record SET state='COMPLETED', response_status=?, response_body_json=?, "
                                + "response_headers_json=?, completed_at=?, expires_at=? WHERE id=? AND state='IN_PROGRESS'",
                        status, sanitized, headersJson, now, expires, rid);
            } else {
                db.update("DELETE FROM idempotency_record WHERE id = ?", rid);
            }
        } catch (Exception e) {
            log.warn("Idempotency completion failed for request {}: {}", request.getRequestURI(), e.getClass().getSimpleName());
        }
    }

    private String sanitize(String body) {
        if (body == null || body.isEmpty()) return null;
        try {
            JsonNode node = Json.mapper().readTree(body);
            if (node instanceof ObjectNode obj) {
                obj.remove("temporaryPassword");
                obj.remove("code");
                return Json.write(obj);
            }
        } catch (Exception ignored) {
            // Not JSON: keep nothing that could contain a one-time secret.
            return null;
        }
        return body;
    }

    private Map<String, Object> find(String userId, String scope, String key) {
        return db.one("SELECT * FROM idempotency_record WHERE user_id=? AND scope=? AND idempotency_key=?", userId, scope, key);
    }

    private boolean expired(Map<String, Object> rec, String now) {
        String exp = Db.str(rec, "expires_at");
        return exp != null && exp.compareTo(now) <= 0;
    }

    private boolean stale(Map<String, Object> rec, String now) {
        Instant created = Times.parse(Db.str(rec, "created_at"));
        return created != null && created.plusMillis(STALE_IN_PROGRESS_MS).isBefore(Instant.now());
    }

    @SuppressWarnings("unchecked")
    private static Map<String, String> vars(HttpServletRequest request) {
        Object v = request.getAttribute(HandlerMapping.URI_TEMPLATE_VARIABLES_ATTRIBUTE);
        if (v instanceof Map<?, ?> map) {
            Map<String, String> out = new LinkedHashMap<>();
            map.forEach((k, val) -> out.put(String.valueOf(k), val == null ? null : String.valueOf(val)));
            return out;
        }
        return Collections.emptyMap();
    }

    private String fingerprint(HttpServletRequest request, String method) throws Exception {
        StringBuilder sb = new StringBuilder();
        sb.append(method).append('\n');
        sb.append(request.getRequestURI()).append('\n');
        sb.append(request.getQueryString() == null ? "" : request.getQueryString()).append('\n');
        sb.append(request.getHeader("If-Match") == null ? "" : request.getHeader("If-Match")).append('\n');
        sb.append(request.getHeader("X-Confirm-Resource") == null ? "" : request.getHeader("X-Confirm-Resource")).append('\n');
        String ct = request.getContentType();
        if (ct != null && ct.toLowerCase().startsWith("multipart/")) {
            MultipartHttpServletRequest mr = WebUtils.getNativeRequest(request, MultipartHttpServletRequest.class);
            if (mr == null && request instanceof MultipartHttpServletRequest m) mr = m;
            TreeMap<String, List<String>> params = new TreeMap<>();
            for (Map.Entry<String, String[]> e : request.getParameterMap().entrySet()) {
                params.put(e.getKey(), e.getValue() == null ? List.of() : List.of(e.getValue()));
            }
            sb.append("fields=").append(Json.canonical(params)).append('\n');
            TreeMap<String, MultipartFile> files = new TreeMap<>();
            if (mr != null) files.putAll(mr.getFileMap());
            sb.append("files=");
            for (Map.Entry<String, MultipartFile> e : files.entrySet()) {
                MultipartFile f = e.getValue();
                sb.append(e.getKey()).append(':').append(f.getOriginalFilename()).append(':')
                        .append(f.getSize()).append(':');
                try (InputStream in = f.getInputStream()) {
                    sb.append(sha256(in));
                }
                sb.append(';');
            }
        } else {
            byte[] bytes = request.getInputStream().readAllBytes();
            String bodyText = new String(bytes, StandardCharsets.UTF_8).trim();
            if (bodyText.isEmpty()) {
                sb.append("");
            } else {
                try {
                    sb.append(Json.canonical(Json.mapper().readTree(bodyText)));
                } catch (Exception e) {
                    sb.append(bodyText);
                }
            }
        }
        return Json.sha256Hex(sb.toString());
    }

    private static String sha256(InputStream in) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) md.update(buf, 0, n);
        StringBuilder sb = new StringBuilder(64);
        for (byte b : md.digest()) sb.append(String.format("%02x", b));
        return sb.toString();
    }
}
