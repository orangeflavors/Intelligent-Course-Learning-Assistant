package cn.icla.parser;

import java.util.LinkedHashMap;
import java.util.Map;

/** Non-fatal extraction limitation shown to the teacher in preview and publish checks. */
public record ParseWarning(String code, String message, Locator locator, String locatorLabel, Integer affectedCount) {

    public Map<String, Object> toMap() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("code", code);
        m.put("message", message);
        if (locator != null) m.put("locator", locator.toMap());
        if (locatorLabel != null) m.put("locatorLabel", locatorLabel);
        if (affectedCount != null) m.put("affectedCount", affectedCount);
        return m;
    }
}
