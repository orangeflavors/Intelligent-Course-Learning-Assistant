package cn.icla.course;

import cn.icla.common.ApiException;
import org.springframework.http.HttpStatus;

import java.util.LinkedHashMap;
import java.util.Map;

/** Server-side delete confirmation header check (X-Confirm-Resource === target resource id). */
final class Confirmations {
    private Confirmations() {}

    static void require(String headerValue, String expected) {
        if (headerValue == null || !headerValue.equals(expected)) {
            Map<String, Object> details = new LinkedHashMap<>();
            details.put("header", "X-Confirm-Resource");
            throw new ApiException(HttpStatus.BAD_REQUEST, "CONFIRMATION_REQUIRED",
                    "缺少或无效的 X-Confirm-Resource 确认头。", details, false, null);
        }
    }
}
