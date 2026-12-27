package cn.icla.security;

import cn.icla.common.ApiException;
import cn.icla.config.IclaProperties;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.stereotype.Component;

import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

/** Same-origin guard for cookie / credential endpoints (A2, A3, A4). */
@Component
public class OriginGuard {
    private final IclaProperties props;

    public OriginGuard(IclaProperties props) {
        this.props = props;
    }

    public void require(HttpServletRequest request) {
        String origin = request.getHeader("Origin");
        if (origin == null || origin.isBlank() || "null".equals(origin)) {
            throw ApiException.forbidden("请求来源校验失败。");
        }
        String normalized = normalize(origin);
        Set<String> allowed = new HashSet<>();
        for (String o : props.allowedOrigins) {
            if (o != null && !o.isBlank()) allowed.add(normalize(o));
        }
        String forwardedProto = request.getHeader("X-Forwarded-Proto");
        String proto = forwardedProto == null || forwardedProto.isBlank() ? request.getScheme() : forwardedProto.split(",")[0].trim();
        String forwardedHost = request.getHeader("X-Forwarded-Host");
        String host = forwardedHost == null || forwardedHost.isBlank()
                ? request.getHeader("Host")
                : forwardedHost.split(",")[0].trim();
        if (host == null || host.isBlank()) {
            host = request.getServerName() + (request.getServerPort() > 0 ? ":" + request.getServerPort() : "");
        }
        allowed.add(normalize(proto + "://" + host));
        if (!allowed.contains(normalized)) {
            throw ApiException.forbidden("请求来源校验失败。");
        }
    }

    private static String normalize(String origin) {
        String o = origin.trim();
        while (o.endsWith("/")) o = o.substring(0, o.length() - 1);
        return o.toLowerCase(Locale.ROOT);
    }
}
