package cn.icla.auth;

import cn.icla.common.ApiException;
import cn.icla.common.Json;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.InvalidMediaTypeException;
import org.springframework.http.MediaType;

import java.io.IOException;
import java.util.Map;

/**
 * Strict JSON object reader used by the auth controller. It is read manually (instead of via
 * {@code @RequestBody}) so that A2/A3/A4 can call OriginGuard before the body is parsed, and so
 * that duplicate keys, invalid UTF-8 and non-object roots are rejected as 400 BAD_REQUEST.
 * Unknown fields are ignored, which is what A1 requires for client-supplied role fields.
 */
final class AuthJsonBody {
    private static final ObjectMapper STRICT_READER = Json.mapper().copy()
            .enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION);
    private static final TypeReference<Map<String, Object>> MAP_TYPE = new TypeReference<>() {};

    private AuthJsonBody() {}

    static Map<String, Object> read(HttpServletRequest request) {
        MediaType mediaType = null;
        String contentType = request.getContentType();
        if (contentType != null && !contentType.isBlank()) {
            try {
                mediaType = MediaType.parseMediaType(contentType);
            } catch (InvalidMediaTypeException ignored) {
                mediaType = null;
            }
        }
        if (mediaType == null
                || !"application".equalsIgnoreCase(mediaType.getType())
                || !"json".equalsIgnoreCase(mediaType.getSubtype())) {
            throw ApiException.badRequest("BAD_REQUEST", "Content-Type 不符合接口要求。");
        }
        byte[] bytes;
        try {
            bytes = request.getInputStream().readAllBytes();
        } catch (IOException e) {
            throw ApiException.badRequest("BAD_REQUEST", "请求体读取失败。");
        }
        if (bytes.length == 0) {
            throw ApiException.badRequest("BAD_REQUEST", "请求体不能为空。");
        }
        try {
            Map<String, Object> body = STRICT_READER.readValue(bytes, MAP_TYPE);
            if (body == null) throw ApiException.badRequest("BAD_REQUEST", "请求体必须为 JSON 对象。");
            return body;
        } catch (JsonProcessingException e) {
            throw ApiException.badRequest("BAD_REQUEST", "请求体不是合法的 JSON。");
        } catch (IOException e) {
            throw ApiException.badRequest("BAD_REQUEST", "请求体不是合法的 JSON。");
        }
    }
}
