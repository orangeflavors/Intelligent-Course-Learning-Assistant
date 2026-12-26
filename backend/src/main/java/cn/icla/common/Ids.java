package cn.icla.common;

import java.security.SecureRandom;
import java.util.UUID;

/** Server-generated UUIDv7 identifiers (lower-case, 36 chars). */
public final class Ids {
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final char[] HEX = "0123456789abcdef".toCharArray();

    private Ids() {}

    public static String newId() {
        byte[] b = new byte[16];
        RANDOM.nextBytes(b);
        long ms = System.currentTimeMillis();
        b[0] = (byte) (ms >>> 40);
        b[1] = (byte) (ms >>> 32);
        b[2] = (byte) (ms >>> 24);
        b[3] = (byte) (ms >>> 16);
        b[4] = (byte) (ms >>> 8);
        b[5] = (byte) ms;
        // version 7
        b[6] = (byte) ((b[6] & 0x0f) | 0x70);
        // RFC 4122 / 9562 variant
        b[8] = (byte) ((b[8] & 0x3f) | 0x80);
        char[] out = new char[36];
        int p = 0;
        for (int i = 0; i < 16; i++) {
            if (i == 4 || i == 6 || i == 8 || i == 10) out[p++] = '-';
            out[p++] = HEX[(b[i] >>> 4) & 0x0f];
            out[p++] = HEX[b[i] & 0x0f];
        }
        return new String(out);
    }

    public static boolean isUuid(String value) {
        if (value == null || value.length() != 36) return false;
        try {
            UUID u = UUID.fromString(value);
            return u.toString().equalsIgnoreCase(value);
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    /** Returns lower-case canonical UUID or null. */
    public static String uuidOrNull(String value) {
        if (!isUuid(value)) return null;
        return UUID.fromString(value).toString();
    }
}
