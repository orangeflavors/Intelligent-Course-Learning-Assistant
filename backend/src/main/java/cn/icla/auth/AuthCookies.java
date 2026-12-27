package cn.icla.auth;

import cn.icla.config.IclaProperties;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.ResponseCookie;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.Enumeration;

/**
 * The refresh token lives only in an HttpOnly, SameSite=Strict cookie scoped to
 * {@code /api/v1/auth}. It is never readable by scripts, never sent to business endpoints,
 * and never logged.
 */
@Component
public class AuthCookies {
    public static final String REFRESH_COOKIE = "icla_refresh";
    public static final String COOKIE_PATH = "/api/v1/auth";

    private final IclaProperties props;

    public AuthCookies(IclaProperties props) {
        this.props = props;
    }

    /** Set-Cookie for a freshly issued refresh token (7 days by default, matches session expiry). */
    public ResponseCookie issue(String rawToken) {
        return base(rawToken)
                .maxAge(Duration.ofSeconds(Math.max(1, props.jwt.refreshTtlDays) * 86_400L))
                .build();
    }

    /** Set-Cookie that clears the refresh cookie (Max-Age=0) using the same scope and flags. */
    public ResponseCookie clear() {
        return base("")
                .maxAge(Duration.ZERO)
                .build();
    }

    private ResponseCookie.ResponseCookieBuilder base(String value) {
        return ResponseCookie.from(REFRESH_COOKIE, value)
                .httpOnly(true)
                .secure(props.cookieSecure)
                .sameSite("Strict")
                .path(COOKIE_PATH);
    }

    /**
     * Reads the refresh token from the raw Cookie header (falling back to parsed cookies).
     * Returns null when absent/blank. The value is treated as opaque and never logged.
     */
    public String read(HttpServletRequest request) {
        Enumeration<String> headers = request.getHeaders("Cookie");
        if (headers != null) {
            while (headers.hasMoreElements()) {
                String header = headers.nextElement();
                if (header == null || header.isEmpty()) continue;
                for (String part : header.split(";")) {
                    int eq = part.indexOf('=');
                    if (eq <= 0) continue;
                    if (!REFRESH_COOKIE.equals(part.substring(0, eq).trim())) continue;
                    String value = unquote(part.substring(eq + 1).trim());
                    if (!value.isEmpty()) return value;
                }
            }
        }
        Cookie[] cookies = request.getCookies();
        if (cookies != null) {
            for (Cookie cookie : cookies) {
                if (cookie != null && REFRESH_COOKIE.equals(cookie.getName())) {
                    String value = cookie.getValue();
                    if (value != null && !value.isBlank()) return unquote(value.trim());
                }
            }
        }
        return null;
    }

    private static String unquote(String value) {
        if (value.length() >= 2 && value.startsWith("\"") && value.endsWith("\"")) {
            return value.substring(1, value.length() - 1);
        }
        return value;
    }
}
