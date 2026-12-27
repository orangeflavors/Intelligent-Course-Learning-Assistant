package cn.icla.qa;

import cn.icla.common.Json;
import cn.icla.common.Text;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Shared string constants and small pure helpers for the QA module. */
public final class QaConstants {
    private QaConstants() {}

    public static final Set<String> ACTIVE_STATUSES = Set.of("ACCEPTED", "RETRIEVING", "GENERATING");
    public static final Set<String> TERMINAL_STATUSES = Set.of("COMPLETED", "STOPPED", "FAILED");
    public static final Set<String> TERMINAL_EVENTS = Set.of("attempt.completed", "attempt.stopped", "attempt.failed");
    public static final Set<String> RESULT_TYPES = Set.of(
            "GROUNDED", "PARTIALLY_GROUNDED", "INSUFFICIENT_EVIDENCE", "NEEDS_CLARIFICATION", "CONFLICTING_SOURCES");

    public static final String VISIBLE = "VISIBLE";
    public static final String HIDDEN = "HIDDEN";
    public static final String SOURCE_WITHDRAWN = "SOURCE_WITHDRAWN";
    public static final String SOURCE_DELETED = "SOURCE_DELETED";
    public static final String ACCESS_REVOKED = "ACCESS_REVOKED";
    public static final String USER_STOPPED = "USER_STOPPED";
    public static final String COMPLETED = "COMPLETED";
    public static final String STOPPED = "STOPPED";
    public static final String FAILED = "FAILED";

    public static String streamUrl(String attemptId) {
        return "/api/v1/qa/attempts/" + attemptId + "/stream";
    }

    public static boolean isActiveStatus(String status) {
        return status != null && ACTIVE_STATUSES.contains(status);
    }

    public static boolean isTerminalEvent(String type) {
        return type != null && TERMINAL_EVENTS.contains(type);
    }

    public static List<String> stringList(String json) {
        if (json == null || json.isBlank()) return new ArrayList<>();
        try {
            List<?> raw = Json.mapper().readValue(json,
                    Json.mapper().getTypeFactory().constructCollectionType(List.class, Object.class));
            List<String> out = new ArrayList<>();
            if (raw != null) for (Object o : raw) if (o != null) out.add(String.valueOf(o));
            return out;
        } catch (Exception e) {
            return new ArrayList<>();
        }
    }

    public static String newTitle(String question) {
        String collapsed = Text.collapseWhitespace(question == null ? "" : question);
        if (collapsed == null) collapsed = "";
        if (Text.cpLength(collapsed) <= 24) return collapsed.isEmpty() ? "新会话" : collapsed;
        return Text.cpSubstring(collapsed, 0, 24) + "…";
    }

    /** Safe Chinese messages for persisted failure codes; never includes stack/upstream text. */
    public static String failureMessage(String code) {
        if (code == null) return "回答生成失败，本次回答未完成，请重试。";
        return switch (code) {
            case "TIMEOUT" -> "回答生成超时，本次回答未完成，请重试。";
            case "RETRIEVAL_SERVICE_UNAVAILABLE" -> "检索服务暂时不可用，本次回答未完成，请重试。";
            case "MODEL_SERVICE_UNAVAILABLE" -> "生成服务暂时不可用，本次回答未完成，请重试。";
            case "VERIFICATION_SERVICE_UNAVAILABLE" -> "引用核验服务暂时不可用，本次回答未完成，请重试。";
            case "CITATION_VALIDATION_FAILED" -> "引用校验失败，本次回答未通过核验，可重试。";
            case "INDEX_INCONSISTENT" -> "检索索引与课程资料不一致，本次回答未完成，请稍后重试。";
            case "INTERNAL_ERROR" -> "回答生成过程中出现内部错误，请重试。";
            default -> "回答生成失败，本次回答未完成，请重试。";
        };
    }

    /** Deduplicate a list of UUIDs preserving first occurrence order (already normalized lowercase). */
    public static List<String> dedupe(List<String> ids) {
        return new ArrayList<>(new LinkedHashSet<>(ids));
    }

    public static String str(Map<String, Object> row, String key) {
        if (row == null) return null;
        Object v = row.get(key);
        return v == null ? null : String.valueOf(v);
    }

    public static int integer(Map<String, Object> row, String key, int def) {
        if (row == null) return def;
        Object v = row.get(key);
        if (v instanceof Number n) return n.intValue();
        if (v instanceof Boolean b) return b ? 1 : 0;
        if (v instanceof String s && !s.isBlank()) {
            try {
                return Integer.parseInt(s);
            } catch (NumberFormatException ignored) {
                return def;
            }
        }
        return def;
    }
}
