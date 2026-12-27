package cn.icla.qa;

import cn.icla.common.RequestContext;
import cn.icla.common.Validate;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Service;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * SSE replay/follow for G9. All validation happens before the stream is opened so 401/403/404/
 * 422 can still be JSON error envelopes. Inside the stream every frame is read from the DB event
 * log; terminal frames are rebuilt against current visibility, and old deltas are never replayed
 * for hidden, failed, source-stopped or access-revoked attempts.
 */
@Service
public class QaStreamService {
    private static final Logger log = LoggerFactory.getLogger(QaStreamService.class);
    private static final long HEARTBEAT_MS = 15_000L;
    private static final long POLL_MS = 100L;
    private static final long ACCESS_LOST_WAIT_MS = 2_500L;

    private final QaAccess access;
    private final QaState state;
    private final QaEvents events;

    public QaStreamService(QaAccess access, QaState state, QaEvents events) {
        this.access = access;
        this.state = state;
        this.events = events;
    }

    // ------------------------------------------------------------------ public API

    public ResponseEntity<StreamingResponseBody> open(String attemptId, String afterSeqRaw, String lastEventIdRaw) {
        // Authorization first: non-owner/cross-user always gets the same 404 and never reaches
        // parameter validation or stream establishment.
        QaAccess.AttemptCtx ctx = access.requireAttempt(attemptId);
        long afterSeq = parseAfterSeq(afterSeqRaw);
        long lastEventId = parseLastEventId(lastEventIdRaw);
        long cursor = Math.max(afterSeq, lastEventId);
        StreamRequest req = new StreamRequest(attemptId, ctx.actor().userId(), cursor);

        StreamingResponseBody body = out -> streamLoop(req, out);

        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(new MediaType("text", "event-stream", StandardCharsets.UTF_8));
        headers.setCacheControl("no-cache, no-transform");
        headers.set("X-Accel-Buffering", "no");
        headers.set("Connection", "keep-alive");
        String rid = RequestContext.requestId();
        if (rid != null) headers.set("X-Request-Id", rid);
        return new ResponseEntity<>(body, headers, HttpStatus.OK);
    }

    private long parseAfterSeq(String raw) {
        if (raw == null || raw.isBlank()) return 0L;
        String s = raw.trim();
        if (!s.matches("\\d{1,18}")) throw Validate.fail("afterSeq", "INVALID", "afterSeq 必须为非负整数。");
        try {
            return Long.parseLong(s);
        } catch (NumberFormatException e) {
            throw Validate.fail("afterSeq", "INVALID", "afterSeq 必须为非负整数。");
        }
    }

    /** An invalid Last-Event-ID is not a valid cursor and is ignored; a valid one is max()'d. */
    private long parseLastEventId(String raw) {
        if (raw == null) return 0L;
        String s = raw.trim();
        if (!s.matches("\\d{1,18}")) return 0L;
        try {
            return Long.parseLong(s);
        } catch (NumberFormatException e) {
            return 0L;
        }
    }

    private record StreamRequest(String attemptId, String userId, long afterSeq) {}

    // ------------------------------------------------------------------ stream loop

    private void streamLoop(StreamRequest req, OutputStream rawOut) {
        String attemptId = req.attemptId();
        String userId = req.userId();
        long afterSeq = req.afterSeq();
        long lastSent = afterSeq;
        boolean started = false;
        long lastWrite = System.currentTimeMillis();
        long accessLostSince = -1L;
        OutputStream out = rawOut;
        try {
            while (true) {
                if (Thread.currentThread().isInterrupted()) return;
                long now = System.currentTimeMillis();
                QaAccess.GuardState g = access.inspectAttempt(attemptId, userId);
                if (g.attempt() == null || g.session() == null) return;
                if (g.sessionDeleted() || g.sessionMissing()) return; // deleted: close, no content/event

                if (!g.accessOk()) {
                    // Member removed / course disabled / account disabled: only the content-free
                    // ACCESS_REVOKED terminal may still be delivered; otherwise close immediately.
                    Map<String, Object> terminal = events.terminalEvent(attemptId);
                    if (terminal != null) {
                        if (isAccessRevokedTerminal(terminal)) {
                            out.write(QaEvents.frame(terminal).getBytes(StandardCharsets.UTF_8));
                            out.flush();
                        }
                        return;
                    }
                    if (accessLostSince < 0) accessLostSince = now;
                    if (now - accessLostSince > ACCESS_LOST_WAIT_MS) return;
                    if (now - lastWrite >= HEARTBEAT_MS) {
                        out.write(QaEvents.heartbeatFrame(now).getBytes(StandardCharsets.UTF_8));
                        out.flush();
                        lastWrite = now;
                    }
                    sleepPoll();
                    continue;
                }
                accessLostSince = -1L;

                Map<String, Object> attempt = g.attempt();
                String status = QaConstants.str(attempt, "status");
                QaState.Visibility vis = state.visibility(attempt);
                List<Map<String, Object>> all = events.loadAll(attemptId);
                Map<String, Object> terminal = events.findTerminal(all);
                long terminalSeq = terminal == null ? -1L : asLong(terminal.get("seq"), -1L);
                long lastSeq = 0L;
                for (Map<String, Object> e : all) lastSeq = Math.max(lastSeq, asLong(e.get("seq"), 0L));

                // Terminal + cursor at/after the terminal -> ALREADY_TERMINAL (no business frames).
                if (terminal != null && !started && afterSeq >= terminalSeq) {
                    out.write(QaEvents.resetFrame("ALREADY_TERMINAL").getBytes(StandardCharsets.UTF_8));
                    out.flush();
                    return;
                }

                boolean contentSafe = contentSafe(attempt, vis);
                if (terminal == null) {
                    // A terminal status without a terminal event is an inconsistent log: reset.
                    if (!QaConstants.isActiveStatus(status)) {
                        if (!started) {
                            out.write(QaEvents.resetFrame("EVENTS_EXPIRED").getBytes(StandardCharsets.UTF_8));
                            out.flush();
                        }
                        return;
                    }
                    if (vis.hidden()) {
                        // Source withdrawn/deleted while active: send nothing (no old deltas);
                        // wait for worker/watchdog to persist the hidden stopped terminal.
                        if (!started) {
                            out.write("retry: 3000\n\n".getBytes(StandardCharsets.UTF_8));
                            out.flush();
                            started = true;
                            lastWrite = now;
                        }
                        if (now - lastWrite >= HEARTBEAT_MS) {
                            out.write(QaEvents.heartbeatFrame(now).getBytes(StandardCharsets.UTF_8));
                            out.flush();
                            lastWrite = now;
                        }
                        sleepPoll();
                        continue;
                    }
                    // Active + visible.
                    if (!started) {
                        if (!cursorValidForActive(all, afterSeq, lastSeq)) {
                            out.write(QaEvents.resetFrame("EVENTS_EXPIRED").getBytes(StandardCharsets.UTF_8));
                            out.flush();
                            return;
                        }
                        out.write("retry: 3000\n\n".getBytes(StandardCharsets.UTF_8));
                        out.flush();
                        started = true;
                        lastWrite = now;
                    }
                    for (Map<String, Object> e : all) {
                        long seq = asLong(e.get("seq"), 0L);
                        if (seq <= lastSent) continue;
                        out.write(QaEvents.frame(e).getBytes(StandardCharsets.UTF_8));
                        lastSent = seq;
                        lastWrite = System.currentTimeMillis();
                    }
                    out.flush();
                    if (System.currentTimeMillis() - lastWrite >= HEARTBEAT_MS) {
                        long hb = System.currentTimeMillis();
                        out.write(QaEvents.heartbeatFrame(hb).getBytes(StandardCharsets.UTF_8));
                        out.flush();
                        lastWrite = hb;
                    }
                    sleepPoll();
                    continue;
                }

                // ---- terminal exists ----
                if (!started) {
                    if (contentSafe) {
                        if (!cursorValidForTerminal(all, afterSeq, terminalSeq)) {
                            out.write(QaEvents.resetFrame("EVENTS_EXPIRED").getBytes(StandardCharsets.UTF_8));
                            out.flush();
                            return;
                        }
                        out.write("retry: 3000\n\n".getBytes(StandardCharsets.UTF_8));
                        out.flush();
                        for (Map<String, Object> e : all) {
                            long seq = asLong(e.get("seq"), 0L);
                            if (seq <= afterSeq) continue;
                            Map<String, Object> payload = QaConstants.isTerminalEvent(QaConstants.str(e, "type"))
                                    ? events.rebuildTerminalPayload(e, attemptId) : e;
                            out.write(QaEvents.frame(payload).getBytes(StandardCharsets.UTF_8));
                            lastSent = seq;
                        }
                        out.flush();
                        return;
                    }
                    // Hidden / failed / source-stopped / access-revoked: only the rebuilt,
                    // content-free terminal frame is sent (never old deltas or old payloads).
                    out.write("retry: 3000\n\n".getBytes(StandardCharsets.UTF_8));
                    out.flush();
                    Map<String, Object> payload = events.rebuildTerminalPayload(terminal, attemptId);
                    out.write(QaEvents.frame(payload).getBytes(StandardCharsets.UTF_8));
                    out.flush();
                    return;
                }

                // Streaming already started: the terminal appeared on a later poll.
                if (!contentSafe) {
                    // Source became hidden/attempt hidden while streaming: send only the dynamic
                    // hidden terminal (no content) so the client clears its draft.
                    Map<String, Object> payload = events.rebuildTerminalPayload(terminal, attemptId);
                    out.write(QaEvents.frame(payload).getBytes(StandardCharsets.UTF_8));
                    out.flush();
                    return;
                }
                for (Map<String, Object> e : all) {
                    long seq = asLong(e.get("seq"), 0L);
                    if (seq <= lastSent) continue;
                    Map<String, Object> payload = QaConstants.isTerminalEvent(QaConstants.str(e, "type"))
                            ? events.rebuildTerminalPayload(e, attemptId) : e;
                    out.write(QaEvents.frame(payload).getBytes(StandardCharsets.UTF_8));
                    lastSent = seq;
                }
                out.flush();
                return;
            }
        } catch (IOException ioe) {
            // Client disconnected; nothing to persist, worker continues independently.
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
        } catch (Exception e) {
            log.warn("QA SSE stream ended attemptId={} type={}", attemptId, e.getClass().getSimpleName());
        }
    }

    private static boolean contentSafe(Map<String, Object> attempt, QaState.Visibility vis) {
        if (vis.hidden()) return false;
        String status = QaConstants.str(attempt, "status");
        if (QaConstants.FAILED.equals(status)) return false;
        if (QaConstants.STOPPED.equals(status)) {
            return QaConstants.USER_STOPPED.equals(QaConstants.str(attempt, "stop_reason"));
        }
        return true;
    }

    private static boolean isAccessRevokedTerminal(Map<String, Object> terminal) {
        if (!"attempt.stopped".equals(QaConstants.str(terminal, "type"))) return false;
        Object am = terminal.get("attempt");
        if (!(am instanceof Map<?, ?> attempt)) return false;
        return QaConstants.ACCESS_REVOKED.equals(String.valueOf(attempt.get("stopReason")));
    }

    private static boolean cursorValidForActive(List<Map<String, Object>> events, long afterSeq, long lastSeq) {
        if (afterSeq > lastSeq) return false;
        if (afterSeq == lastSeq) return true;
        return contiguous(events, afterSeq, lastSeq);
    }

    private static boolean cursorValidForTerminal(List<Map<String, Object>> events, long afterSeq, long terminalSeq) {
        if (afterSeq >= terminalSeq) return true; // ALREADY_TERMINAL handled before this call
        return contiguous(events, afterSeq, terminalSeq);
    }

    private static boolean contiguous(List<Map<String, Object>> events, long afterSeq, long targetSeq) {
        Set<Long> present = new HashSet<>();
        for (Map<String, Object> e : events) present.add(asLong(e.get("seq"), 0L));
        for (long s = afterSeq + 1; s <= targetSeq; s++) {
            if (!present.contains(s)) return false;
        }
        return true;
    }

    private static long asLong(Object o, long def) {
        if (o instanceof Number n) return n.longValue();
        if (o instanceof String s) {
            try {
                return Long.parseLong(s);
            } catch (NumberFormatException ignored) {
                return def;
            }
        }
        return def;
    }

    private static void sleepPoll() throws InterruptedException {
        Thread.sleep(POLL_MS);
    }
}
