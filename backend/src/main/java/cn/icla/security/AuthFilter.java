package cn.icla.security;

import cn.icla.common.ApiException;
import cn.icla.common.AuthContext;
import cn.icla.common.Db;
import cn.icla.common.Ids;
import cn.icla.common.RequestContext;
import cn.icla.common.Times;
import cn.icla.config.IclaProperties;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.time.Instant;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * One request-id / authentication / role-boundary chain for every /api/v1 request.
 * Resource-level course authorization is performed by AccessService inside the application.
 */
@Component
@Order(Ordered.LOWEST_PRECEDENCE - 100)
public class AuthFilter extends OncePerRequestFilter {
    private static final Pattern REQUEST_ID = Pattern.compile("[A-Za-z0-9_-]{8,64}");
    private static final Set<String> PUBLIC = Set.of(
            "/api/v1/auth/register", "/api/v1/auth/login", "/api/v1/auth/refresh", "/api/v1/auth/logout");
    private static final Set<String> PASSWORD_CHANGE_ALLOWED = Set.of(
            "/api/v1/auth/me", "/api/v1/auth/password", "/api/v1/auth/logout", "/api/v1/auth/refresh");

    private final JwtService jwt;
    private final Db db;
    private final ApiErrors errors;

    public AuthFilter(JwtService jwt, Db db, ApiErrors errors) {
        this.jwt = jwt;
        this.db = db;
        this.errors = errors;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String uri = request.getRequestURI();
        return uri == null || !(uri.equals("/api/v1") || uri.startsWith("/api/v1/"));
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String supplied = request.getHeader("X-Request-Id");
        String requestId = supplied != null && REQUEST_ID.matcher(supplied).matches() ? supplied : Ids.newId();
        response.setHeader("X-Request-Id", requestId);
        response.setHeader("X-Content-Type-Options", "nosniff");
        response.setHeader("X-Frame-Options", "DENY");
        response.setHeader("Referrer-Policy", "no-referrer");
        response.setHeader("Permissions-Policy", "camera=(), microphone=(), geolocation=()");
        String uri = request.getRequestURI();
        if (!uri.endsWith("/stream")) response.setHeader("Cache-Control", "no-store");

        String ip = clientIp(request);
        RequestContext.Data data = new RequestContext.Data(
                requestId, request.getMethod(), uri, ip, request.getHeader("Origin"));
        RequestContext.set(data);
        try {
            boolean isPublic = PUBLIC.contains(uri);
            String authz = request.getHeader("Authorization");
            if (!isPublic) {
                if (authz == null || !authz.regionMatches(true, 0, "Bearer ", 0, 7)) {
                    throw ApiException.unauthorized("TOKEN_INVALID", "登录状态无效，请重新登录。");
                }
                authenticate(authz.substring(7).trim(), request, uri);
            } else if (authz != null && authz.regionMatches(true, 0, "Bearer ", 0, 7)) {
                // A4 may optionally carry a Bearer token; invalid tokens are simply ignored there.
                try {
                    authenticate(authz.substring(7).trim(), request, uri);
                } catch (ApiException ignored) {
                    AuthContext.clear();
                }
            }
            enforceBoundaries(request, uri);
            chain.doFilter(request, response);
        } catch (ApiException ex) {
            errors.write(response, requestId, ex);
        } finally {
            AuthContext.clear();
            RequestContext.clear();
        }
    }

    private void authenticate(String token, HttpServletRequest request, String uri) {
        JwtService.AccessClaims claims = jwt.parseAccessToken(token);
        Map<String, Object> session = db.one("SELECT * FROM auth_session WHERE id = ?", claims.sessionId());
        if (session == null || !"ACTIVE".equals(session.get("status"))) {
            throw ApiException.unauthorized("AUTH_SESSION_REVOKED", "登录会话已失效，请重新登录。");
        }
        Instant exp = Times.parse(Db.str(session, "refresh_expires_at"));
        if (exp == null || exp.isBefore(Instant.now())) {
            throw ApiException.unauthorized("AUTH_SESSION_REVOKED", "登录会话已失效，请重新登录。");
        }
        Map<String, Object> user = db.one("SELECT * FROM app_user WHERE id = ?", claims.userId());
        if (user == null || !"ACTIVE".equals(user.get("status"))) {
            throw ApiException.unauthorized("AUTH_SESSION_REVOKED", "登录会话已失效，请重新登录。");
        }
        if (Db.integer(user, "auth_version", -1) != claims.authVersion()) {
            throw ApiException.unauthorized("AUTH_SESSION_REVOKED", "登录会话已失效，请重新登录。");
        }
        AuthContext.set(new AuthContext.AuthUser(
                Db.str(user, "id"), Db.str(user, "username"), Db.str(user, "display_name"),
                Db.str(user, "platform_role"), claims.sessionId(), claims.authVersion(),
                Db.bool(user, "must_change_password")));
        request.setAttribute("icla.userId", Db.str(user, "id"));
    }

    private void enforceBoundaries(HttpServletRequest request, String uri) {
        AuthContext.AuthUser user = AuthContext.current();
        if (user == null) return;
        if (user.mustChangePassword() && !PASSWORD_CHANGE_ALLOWED.contains(uri)) {
            throw ApiException.passwordChangeRequired();
        }
        if (user.isAdmin()) {
            boolean adminArea = uri.startsWith("/api/v1/admin/");
            boolean authArea = uri.startsWith("/api/v1/auth/");
            boolean taskDetail = "GET".equalsIgnoreCase(request.getMethod())
                    && uri.matches("/api/v1/tasks/[0-9a-fA-F-]{36}");
            if (!adminArea && !authArea && !taskDetail) {
                throw ApiException.forbidden("管理员仅可访问管理端元数据接口。");
            }
        }
    }

    public static String clientIp(HttpServletRequest request) {
        String forwarded = request.getHeader("X-Forwarded-For");
        if (forwarded != null && !forwarded.isBlank()) return forwarded.split(",")[0].trim();
        return request.getRemoteAddr() == null ? "unknown" : request.getRemoteAddr();
    }
}
