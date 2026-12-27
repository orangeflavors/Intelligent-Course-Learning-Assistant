package cn.icla.auth;

import cn.icla.common.ApiException;
import cn.icla.common.RequestContext;
import cn.icla.config.IclaProperties;
import cn.icla.security.OriginGuard;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * A1-A6 endpoints. Authentication, forced-password-change and admin boundaries are enforced
 * by {@code AuthFilter}; this controller adds the cookie-endpoint Origin guard (must be the
 * very first check for A2/A3/A4) and maps refresh outcomes to HTTP.
 */
@RestController
@RequestMapping("/api/v1/auth")
public class AuthController {
    private static final String TOKEN_TYPE = "Bearer";
    private static final String NO_STORE = "no-store";

    private final AuthService auth;
    private final AuthCookies cookies;
    private final OriginGuard originGuard;
    private final IclaProperties props;

    public AuthController(AuthService auth, AuthCookies cookies, OriginGuard originGuard, IclaProperties props) {
        this.auth = auth;
        this.cookies = cookies;
        this.originGuard = originGuard;
        this.props = props;
    }

    /** A1: public student self-registration; never signs the caller in. */
    @PostMapping("/register")
    public ResponseEntity<AuthDtos.RegisterResponse> register(HttpServletRequest request) {
        AuthDtos.UserSummary user = auth.register(AuthJsonBody.read(request), RequestContext.clientIp());
        return ResponseEntity.status(HttpStatus.CREATED)
                .header(HttpHeaders.CACHE_CONTROL, NO_STORE)
                .body(new AuthDtos.RegisterResponse(user));
    }

    /** A2: login; returns a 15-minute RS256 access token and sets the HttpOnly refresh cookie. */
    @PostMapping("/login")
    public ResponseEntity<AuthDtos.LoginResponse> login(HttpServletRequest request) {
        // Must be first: a missing/cross-site Origin is 403 before body parsing or any credential work.
        originGuard.require(request);
        AuthService.LoginResult result = auth.login(AuthJsonBody.read(request), RequestContext.clientIp());
        return ResponseEntity.ok()
                .header(HttpHeaders.SET_COOKIE, cookies.issue(result.refreshToken()).toString())
                .header(HttpHeaders.CACHE_CONTROL, NO_STORE)
                .body(new AuthDtos.LoginResponse(
                        result.accessToken(), TOKEN_TYPE, expiresIn(), result.user(),
                        result.user().mustChangePassword()));
    }

    /** A3: rotate the refresh cookie and issue a fresh access token. */
    @PostMapping("/refresh")
    public ResponseEntity<AuthDtos.TokenResponse> refresh(HttpServletRequest request, HttpServletResponse response) {
        // Must be first: Origin is checked before the refresh cookie is even read.
        originGuard.require(request);
        AuthService.RefreshOutcome outcome = auth.refresh(cookies.read(request));
        switch (outcome.kind()) {
            case SUCCESS:
                return ResponseEntity.ok()
                        .header(HttpHeaders.SET_COOKIE, cookies.issue(outcome.refreshToken()).toString())
                        .header(HttpHeaders.CACHE_CONTROL, NO_STORE)
                        .body(new AuthDtos.TokenResponse(outcome.accessToken(), TOKEN_TYPE, expiresIn()));
            case RACE:
                // 409 retryable=true, Retry-After: 1. No Set-Cookie: the winner keeps the new cookie.
                throw ApiException.conflictRetryable("REFRESH_RACE", "刷新令牌正在轮换，请稍后重试。", 1);
            case INVALID:
                addClearCookie(response);
                throw ApiException.unauthorized("REFRESH_TOKEN_INVALID", "登录状态已失效，请重新登录。");
            case REVOKED:
                addClearCookie(response);
                throw ApiException.unauthorized("AUTH_SESSION_REVOKED", "登录会话已失效，请重新登录。");
            default:
                throw ApiException.internal();
        }
    }

    /** A4: idempotent logout; revokes only the current session and always clears the cookie. */
    @PostMapping("/logout")
    public ResponseEntity<Void> logout(HttpServletRequest request) {
        // Must be first: a cross-site request must not revoke anything.
        originGuard.require(request);
        auth.logout(cookies.read(request));
        return ResponseEntity.noContent()
                .header(HttpHeaders.SET_COOKIE, cookies.clear().toString())
                .build();
    }

    /** A5: the currently authenticated account (AuthFilter has already validated the Bearer). */
    @GetMapping("/me")
    public ResponseEntity<AuthDtos.UserSummary> me() {
        return ResponseEntity.ok()
                .header(HttpHeaders.CACHE_CONTROL, NO_STORE)
                .body(auth.me());
    }

    /** A6: change own password; bumps auth_version, revokes every session of the user, clears cookie. */
    @PutMapping("/password")
    public ResponseEntity<Void> changePassword(HttpServletRequest request) {
        auth.changePassword(AuthJsonBody.read(request), RequestContext.clientIp());
        return ResponseEntity.noContent()
                .header(HttpHeaders.SET_COOKIE, cookies.clear().toString())
                .build();
    }

    private int expiresIn() {
        return (int) props.jwt.accessTtlSeconds;
    }

    /**
     * Adds Set-Cookie directly on the servlet response so the clearing attribute is present
     * even though the error body itself is produced by GlobalExceptionHandler.
     */
    private void addClearCookie(HttpServletResponse response) {
        response.addHeader(HttpHeaders.SET_COOKIE, cookies.clear().toString());
    }
}
