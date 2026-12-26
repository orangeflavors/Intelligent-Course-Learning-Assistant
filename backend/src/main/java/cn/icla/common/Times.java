package cn.icla.common;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;

/** UTC timestamps at millisecond precision, e.g. 2026-12-25T08:00:00.000Z. */
public final class Times {
    private static final DateTimeFormatter FMT =
            DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'").withZone(ZoneOffset.UTC);

    private Times() {}

    public static String now() {
        return format(Instant.now());
    }

    public static String format(Instant instant) {
        return FMT.format(instant == null ? Instant.now() : instant);
    }

    public static Instant parse(String value) {
        if (value == null || value.isBlank()) return null;
        try {
            return Instant.parse(value.trim());
        } catch (DateTimeParseException ignored) {
            try {
                return OffsetDateTime.parse(value.trim(), DateTimeFormatter.ISO_OFFSET_DATE_TIME).toInstant();
            } catch (DateTimeParseException ex) {
                return null;
            }
        }
    }

    public static String parseToIso(String value) {
        Instant i = parse(value);
        return i == null ? null : format(i);
    }
}
