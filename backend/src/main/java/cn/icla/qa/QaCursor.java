package cn.icla.qa;

import cn.icla.common.Crypto;
import cn.icla.common.Ids;
import cn.icla.common.Json;
import cn.icla.common.Times;
import cn.icla.common.Validate;
import cn.icla.config.IclaProperties;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Opaque, tamper-evident cursor for G2: base64url(JSON {updatedAt,id}) plus an HMAC-SHA256
 * signature. Any decoding, signature, shape, timestamp or UUID failure is reported as
 * 422 VALIDATION_FAILED (field {@code cursor}).
 */
@Component
public class QaCursor {
    private static final int MAX_LENGTH = 600;

    private final String secret;

    public QaCursor(IclaProperties props) {
        String base = props == null || props.security == null || props.security.hmacSecret == null
                ? "icla-local-development-hmac-secret-change-in-production" : props.security.hmacSecret;
        this.secret = base + "|icla-qa-cursor-v1";
    }

    public record Position(String updatedAt, String id) {}

    public String encode(String updatedAt, String id) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("updatedAt", updatedAt);
        payload.put("id", id);
        String body = Base64.getUrlEncoder().withoutPadding()
                .encodeToString(Json.canonical(payload).getBytes(StandardCharsets.UTF_8));
        String sig = Crypto.hmacSha256Hex(secret, body);
        return body + "." + sig;
    }

    public Position decode(String token) {
        if (token == null || token.length() > MAX_LENGTH) throw invalid();
        int dot = token.indexOf('.');
        if (dot <= 0 || dot != token.lastIndexOf('.') || dot == token.length() - 1) throw invalid();
        String body = token.substring(0, dot);
        String sig = token.substring(dot + 1);
        String expected = Crypto.hmacSha256Hex(secret, body);
        if (!Crypto.constantTimeEquals(sig, expected)) throw invalid();
        try {
            byte[] bytes = Base64.getUrlDecoder().decode(body);
            Map<?, ?> map = Json.mapper().readValue(bytes, Map.class);
            if (map == null) throw invalid();
            Object ua = map.get("updatedAt");
            Object id = map.get("id");
            if (!(ua instanceof String updatedAt) || !(id instanceof String idValue)) throw invalid();
            Instant parsed = Times.parse(updatedAt);
            if (parsed == null) throw invalid();
            String canonical = Times.format(parsed);
            if (!canonical.equals(updatedAt)) throw invalid();
            String uuid = Ids.uuidOrNull(idValue);
            if (uuid == null) throw invalid();
            return new Position(updatedAt, uuid);
        } catch (cn.icla.common.ApiException e) {
            throw e;
        } catch (Exception e) {
            throw invalid();
        }
    }

    private static cn.icla.common.ApiException invalid() {
        return Validate.fail("cursor", "INVALID", "分页游标无效或已损坏。");
    }
}
