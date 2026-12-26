package cn.icla.qa;

import cn.icla.common.Db;
import cn.icla.common.Json;
import cn.icla.common.Times;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Durable attempt event log helper. Events are always appended inside the caller's transaction
 * while holding the session -> attempt row locks, so seq is contiguous and a terminal event is
 * committed atomically with the final state. SSE replay reads only these rows.
 */
@Component
public class QaEvents {
    private final Db db;
    private final QaViews views;

    public QaEvents(Db db, QaViews views) {
        this.db = db;
        this.views = views;
    }

    /** Must be called inside the transaction that already holds the session and attempt row locks. */
    public Map<String, Object> append(String attemptId, String type, Map<String, Object> extra) {
        Map<String, Object> attempt = db.one("SELECT request_id FROM qa_attempt WHERE id = ?", attemptId);
        String requestId = attempt == null ? null : QaConstants.str(attempt, "request_id");
        int next = Db.integer(db.one("SELECT COALESCE(MAX(seq), 0) AS max_seq FROM qa_attempt_event WHERE attempt_id = ?", attemptId),
                "max_seq", 0) + 1;
        String now = Times.now();
        Map<String, Object> payload = new LinkedHashMap<>();
        if (extra != null) payload.putAll(extra);
        payload.put("seq", next);
        payload.put("type", type);
        payload.put("attemptId", attemptId);
        payload.put("requestId", requestId);
        payload.put("occurredAt", now);
        db.insert("INSERT INTO qa_attempt_event (attempt_id, seq, event_type, payload_json, created_at) VALUES (?,?,?,?,?)",
                attemptId, next, type, Json.write(payload), now);
        return payload;
    }

    public List<Map<String, Object>> loadAll(String attemptId) {
        return fromRows(db.list("SELECT * FROM qa_attempt_event WHERE attempt_id = ? ORDER BY seq ASC", attemptId));
    }

    public List<Map<String, Object>> loadAfter(String attemptId, int afterSeq) {
        return fromRows(db.list("SELECT * FROM qa_attempt_event WHERE attempt_id = ? AND seq > ? ORDER BY seq ASC",
                attemptId, afterSeq));
    }

    private List<Map<String, Object>> fromRows(List<Map<String, Object>> rows) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> row : rows) out.add(payloadOf(row));
        return out;
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> payloadOf(Map<String, Object> row) {
        Map<String, Object> payload = Json.readMap(QaConstants.str(row, "payload_json"));
        if (payload == null) payload = new LinkedHashMap<>();
        // Never trust row columns over the persisted JSON; only fill fields if the payload is unusable.
        payload.putIfAbsent("seq", QaConstants.integer(row, "seq", 0));
        payload.putIfAbsent("type", QaConstants.str(row, "event_type"));
        payload.putIfAbsent("attemptId", QaConstants.str(row, "attempt_id"));
        return payload;
    }

    public Map<String, Object> findTerminal(List<Map<String, Object>> events) {
        Map<String, Object> terminal = null;
        for (Map<String, Object> e : events) {
            if (QaConstants.isTerminalEvent(QaConstants.str(e, "type"))) terminal = e;
        }
        return terminal;
    }

    public Map<String, Object> terminalEvent(String attemptId) {
        return findTerminal(loadAll(attemptId));
    }

    /**
     * Rebuilds a terminal frame against the current DB state: the envelope (seq/type/requestId/
     * occurredAt) is kept, but the {@code attempt} field is the dynamically computed
     * AttemptDetail so a withdrawn/deleted source can never be replayed from an old payload.
     * ACCESS_REVOKED's minimal terminal payload is kept verbatim (it never contained content).
     */
    public Map<String, Object> rebuildTerminalPayload(Map<String, Object> stored, String attemptId) {
        if (stored == null) return null;
        String type = QaConstants.str(stored, "type");
        if (!QaConstants.isTerminalEvent(type)) return stored;
        Object attemptObj = stored.get("attempt");
        if ("attempt.stopped".equals(type) && attemptObj instanceof Map<?, ?> am
                && QaConstants.ACCESS_REVOKED.equals(String.valueOf(am.get("stopReason")))
                && !am.containsKey("visibility")) {
            return stored;
        }
        Map<String, Object> attemptRow = db.one("SELECT * FROM qa_attempt WHERE id = ?", attemptId);
        if (attemptRow == null) return stored;
        Map<String, Object> out = new LinkedHashMap<>(stored);
        out.put("attempt", views.attemptDetail(attemptRow));
        return out;
    }

    public static String frame(Map<String, Object> payload) {
        return "id: " + payload.get("seq") + "\nevent: " + payload.get("type") + "\ndata: " + Json.write(payload) + "\n\n";
    }

    public static String resetFrame(String reason) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("type", "stream.reset");
        payload.put("reason", reason);
        return "event: stream.reset\ndata: " + Json.write(payload) + "\n\n";
    }

    public static String heartbeatFrame(long epochMs) {
        return ": hb " + epochMs + "\n\n";
    }
}
