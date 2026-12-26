package cn.icla.search;

import cn.icla.common.Json;
import com.fasterxml.jackson.databind.JsonNode;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Builds the public {@code Locator} map and the Chinese {@code locatorLabel} from the flat
 * version_chunk columns. The database label written by the ingest pipeline wins; the local
 * derivation is only a defensive fallback for incomplete rows.
 */
public final class ChunkLocators {
    private static final Set<String> KNOWN_TYPES = Set.of("PDF", "DOCX", "PPTX", "TXT", "MARKDOWN");

    private ChunkLocators() {}

    public static Map<String, Object> locator(ChunkRecord c) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("type", locatorType(c));
        putIfNotNull(out, "pageStart", c.pageStart());
        putIfNotNull(out, "pageEnd", c.pageEnd());
        putIfNotNull(out, "paragraphStart", c.paragraphStart());
        putIfNotNull(out, "paragraphEnd", c.paragraphEnd());
        putIfNotNull(out, "slideStart", c.slideStart());
        putIfNotNull(out, "slideEnd", c.slideEnd());
        putIfNotNull(out, "lineStart", c.lineStart());
        putIfNotNull(out, "lineEnd", c.lineEnd());
        List<String> heading = headingPath(c.headingPath());
        if (!heading.isEmpty()) out.put("headingPath", heading);
        return out;
    }

    public static String label(ChunkRecord c) {
        String raw = c.locatorLabel();
        if (raw != null && !raw.isBlank()) return raw;
        String type = locatorType(c);
        String base;
        switch (type) {
            case "PDF" -> base = pageLabel(c.pageStart(), c.pageEnd());
            case "DOCX" -> base = unitLabel("段落 ", c.paragraphStart(), c.paragraphEnd());
            case "PPTX" -> base = unitLabel("幻灯片 ", c.slideStart(), c.slideEnd());
            case "TXT", "MARKDOWN" -> base = lineLabel(c.lineStart(), c.lineEnd());
            default -> base = "";
        }
        List<String> heading = headingPath(c.headingPath());
        if (!heading.isEmpty()) {
            String last = heading.get(heading.size() - 1);
            base = base.isEmpty() ? last : base + " · " + last;
        }
        if (base.isEmpty()) base = type.isEmpty() ? "片段 " + c.chunkNo() : type;
        return base;
    }

    /**
     * heading_path is stored as a JSON array string by the ingest pipeline; accept a plain
     * newline / ">" / arrow separated fallback as well.
     */
    public static List<String> headingPath(String raw) {
        if (raw == null || raw.isBlank()) return List.of();
        String t = raw.trim();
        if (t.startsWith("[")) {
            try {
                JsonNode node = Json.mapper().readTree(t);
                if (node != null && node.isArray()) {
                    List<String> out = new ArrayList<>();
                    for (JsonNode n : node) {
                        if (n == null || n.isNull()) continue;
                        String s = (n.isTextual() ? n.asText() : n.toString()).trim();
                        if (!s.isEmpty()) out.add(s);
                    }
                    return List.copyOf(out);
                }
            } catch (Exception ignored) {
                // fall through to the plain-text split
            }
        }
        List<String> out = new ArrayList<>();
        for (String part : t.split("\\r?\\n|\\s*>\\s*|→")) {
            String s = part.trim();
            if (!s.isEmpty()) out.add(s);
        }
        return List.copyOf(out);
    }

    private static String locatorType(ChunkRecord c) {
        String t = c.locatorType() == null ? "" : c.locatorType().trim().toUpperCase(Locale.ROOT);
        if (KNOWN_TYPES.contains(t)) return t;
        String ft = c.fileType() == null ? "" : c.fileType().trim().toUpperCase(Locale.ROOT);
        if (KNOWN_TYPES.contains(ft)) return ft;
        return t.isEmpty() ? (ft.isEmpty() ? "TXT" : ft) : t;
    }

    private static void putIfNotNull(Map<String, Object> map, String key, Object value) {
        if (value != null) map.put(key, value);
    }

    private static String pageLabel(Integer start, Integer end) {
        if (start == null && end == null) return "";
        int a = start != null ? start : end;
        int b = end != null ? end : a;
        return a == b ? "第 " + a + " 页" : "第 " + a + "–" + b + " 页";
    }

    private static String unitLabel(String prefix, Integer start, Integer end) {
        if (start == null && end == null) return "";
        int a = start != null ? start : end;
        int b = end != null ? end : a;
        return prefix + a + (a == b ? "" : "–" + b);
    }

    private static String lineLabel(Integer start, Integer end) {
        if (start == null && end == null) return "";
        int a = start != null ? start : end;
        int b = end != null ? end : a;
        return a == b ? "第 " + a + " 行" : "第 " + a + "–" + b + " 行";
    }
}
