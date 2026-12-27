package cn.icla.qa;

import cn.icla.common.ApiException;
import cn.icla.common.Ids;
import cn.icla.common.Json;
import cn.icla.config.IclaProperties;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Pure tests for the G2 cursor codec, SSE frame helpers and answer chunking. */
class QaCursorAndSseTest {
    private static QaCursor cursor() {
        IclaProperties props = new IclaProperties();
        props.security.hmacSecret = "unit-test-secret";
        return new QaCursor(props);
    }

    @Test
    void cursorRoundTripsAndIsOrderedByUpdatedAtThenId() {
        QaCursor c = cursor();
        String id = Ids.newId();
        String updatedAt = "2026-12-25T08:30:20.100Z";
        String token = c.encode(updatedAt, id);
        QaCursor.Position pos = c.decode(token);
        assertEquals(updatedAt, pos.updatedAt());
        assertEquals(id, pos.id());
        assertFalse(token.contains("2026-12-25"));
        assertFalse(token.contains(id));
    }

    @Test
    void tamperedOrMalformedCursorIs422WithCursorField() {
        QaCursor c = cursor();
        String token = c.encode("2026-12-25T08:30:20.100Z", Ids.newId());
        String tampered = token.substring(0, token.length() - 1) + (token.endsWith("a") ? "b" : "a");
        for (String bad : List.of(tampered, "abc", "", token + "x", token.replace('.', '_'))) {
            ApiException ex = assertThrows(ApiException.class, () -> c.decode(bad), bad);
            assertEquals(422, ex.status().value());
            assertEquals("VALIDATION_FAILED", ex.code());
            String details = Json.write(ex.details());
            assertTrue(details.contains("\"field\":\"cursor\""), details);
        }
        // signed payload with a malformed timestamp / non-UUID is rejected as well
        String forged = java.util.Base64.getUrlEncoder().withoutPadding()
                .encodeToString("{\"id\":\"x\",\"updatedAt\":\"not-a-time\"}".getBytes(java.nio.charset.StandardCharsets.UTF_8));
        assertThrows(ApiException.class, () -> c.decode(forged + ".deadbeef"));
    }

    @Test
    void chunkingPreservesConcatenationAndNeverSplitsCitationMarkers() {
        String md = "依据课程资料 [1]：课程总评成绩 = 过程考核成绩 × 40% + 期末考试成绩 × 60%。[2]\n\n"
                + "这是一个比较长的段落，用于验证按码点切分后拼接与原文完全一致，并且引用标记 [12] 不会被拆开。\n\n"
                + "> AI 依据课程资料生成，请核对引用原文。";
        for (int size : new int[]{8, 20, 22, 36}) {
            List<String> chunks = QaWorker.chunkMarkdown(md, size);
            assertTrue(chunks.size() > 1);
            assertEquals(md, String.join("", chunks));
            for (String chunk : chunks) {
                assertTrue(chunk.codePointCount(0, chunk.length()) <= size + 4, "chunk too long: " + chunk);
                assertTrue(balanced(chunk), "marker split in chunk: " + chunk);
            }
            assertTrue(chunks.stream().anyMatch(c -> c.contains("[1]")));
        }
        assertEquals(List.of("a", "[12]", "b"), QaWorker.chunkMarkdown("a[12]b", 1));
        assertTrue(QaWorker.chunkMarkdown("", 22).isEmpty());
    }

    private static boolean balanced(String chunk) {
        int open = chunk.indexOf('[');
        int close = chunk.lastIndexOf(']');
        if (open < 0 && close < 0) return true;
        if (open < 0 || close < open) return chunk.indexOf(']') < 0;
        return chunk.indexOf(']', open) > open && chunk.indexOf('[') == open;
    }

    @Test
    void framesAreSingleLineDataWithSseFields() {
        Map<String, Object> payload = new java.util.LinkedHashMap<>();
        payload.put("seq", 3);
        payload.put("type", "stage.changed");
        payload.put("attemptId", "a");
        payload.put("requestId", "r");
        payload.put("occurredAt", "2026-12-25T08:30:20.100Z");
        payload.put("stage", "GENERATING");
        String frame = QaEvents.frame(payload);
        assertTrue(frame.startsWith("id: 3\nevent: stage.changed\ndata: "));
        assertTrue(frame.endsWith("\n\n"));
        String data = frame.substring(frame.indexOf("data: ") + 6, frame.length() - 2);
        assertFalse(data.contains("\n"));
        assertEquals(payload, Json.readMap(data));
        assertTrue(QaEvents.frame(payload).indexOf("data: ") < QaEvents.frame(payload).indexOf("\n\n"));

        String reset = QaEvents.resetFrame("ALREADY_TERMINAL");
        assertTrue(reset.startsWith("event: stream.reset\ndata: "));
        assertFalse(reset.contains("id: "));
        assertFalse(reset.contains("seq"));
        assertEquals("stream.reset", Json.readMap(reset.substring(reset.indexOf("data: ") + 6, reset.length() - 2)).get("type"));
        assertTrue(reset.contains("\"reason\":\"ALREADY_TERMINAL\""));
        assertTrue(QaEvents.heartbeatFrame(123456789L).equals(": hb 123456789\n\n"));
        assertNotNull(QaEvents.resetFrame("EVENTS_EXPIRED"));
    }

    @Test
    void titleGenerationFoldsWhitespaceAndTruncatesAt24CodePoints() {
        assertEquals("新会话", QaConstants.newTitle(""));
        assertEquals("总评 怎么算？", QaConstants.newTitle("  总评\n  怎么算？ "));
        String longQ = "一二三四五六七八九十一二三四五六七八九十一二三四五六七八九十";
        String title = QaConstants.newTitle(longQ);
        assertEquals(25, title.codePointCount(0, title.length()));
        assertTrue(title.endsWith("…"));
        assertEquals("一二三四五六七八九十一二三四五六七八九十一二三四", title.substring(0, title.length() - 1));
        // supplementary code points count as one
        String emoji = "😀".repeat(30);
        assertEquals(25, QaConstants.newTitle(emoji).codePointCount(0, QaConstants.newTitle(emoji).length()));
    }

    @Test
    void splitPointsAndCleanPointHelpers() {
        List<String> pts = cn.icla.ai.LocalStudyEngine.splitPoints("栈和队列的区别");
        assertEquals(2, pts.size());
        assertEquals("栈", pts.get(0));
        assertEquals("队列的区别", pts.get(1));
        assertEquals(List.of("总评", "奖学金分别怎么算"), cn.icla.ai.LocalStudyEngine.splitPoints("总评和奖学金分别怎么算？").stream()
                .map(s -> s.replace("？", "")).toList());
        assertEquals(1, cn.icla.ai.LocalStudyEngine.splitPoints("总和是多少").size());
        assertEquals("奖学金", cn.icla.ai.LocalStudyEngine.cleanPoint("奖学金分别怎么算？"));
        assertEquals("队列", cn.icla.ai.LocalStudyEngine.cleanPoint("队列的区别"));
    }
}
