package cn.icla.course;

import cn.icla.common.Crypto;

/**
 * Crockford Base32 invite-code helpers: generation, normalization, formatting, masking and
 * keyed digesting. Only the HMAC digest and the last four characters are ever persisted.
 */
public final class InviteCodes {
    public static final int LENGTH = 12;
    public static final String ALPHABET = "0123456789ABCDEFGHJKMNPQRSTVWXYZ";
    private static final String MASK_PREFIX = "••••-••••-••";

    private InviteCodes() {}

    /** Generates a fresh 12-character normalized code (no hyphens). */
    public static String generate() {
        return Crypto.randomCrockford(LENGTH);
    }

    /**
     * Normalizes user input: removes whitespace and hyphens, upper-cases the remaining
     * characters and maps the Crockford look-alikes I/L to 1 and O to 0. Returns null when
     * the input is null; the result is not guaranteed to be a valid code.
     */
    public static String normalize(String raw) {
        if (raw == null) return null;
        StringBuilder sb = new StringBuilder(raw.length());
        for (int i = 0; i < raw.length(); ) {
            int cp = raw.codePointAt(i);
            i += Character.charCount(cp);
            if (cp == '-' || Character.isWhitespace(cp) || Character.isSpaceChar(cp)) continue;
            if (cp > 0x7f) {
                sb.appendCodePoint(cp);
                continue;
            }
            char c = Character.toUpperCase((char) cp);
            if (c == 'I' || c == 'L') c = '1';
            else if (c == 'O') c = '0';
            sb.append(c);
        }
        return sb.toString();
    }

    /** True when the value (already expected to be normalized) is exactly 12 Crockford chars. */
    public static boolean isValidNormalized(String normalized) {
        if (normalized == null || normalized.length() != LENGTH) return false;
        for (int i = 0; i < normalized.length(); i++) {
            if (ALPHABET.indexOf(normalized.charAt(i)) < 0) return false;
        }
        return true;
    }

    /** Returns the normalized code, or null when normalization does not produce a valid code. */
    public static String normalizeOrNull(String raw) {
        String normalized = normalize(raw);
        return isValidNormalized(normalized) ? normalized : null;
    }

    /** Formats a normalized 12-character code as XXXX-XXXX-XXXX. */
    public static String format(String normalized) {
        if (normalized == null || normalized.length() != LENGTH) return normalized;
        return normalized.substring(0, 4) + "-" + normalized.substring(4, 8) + "-" + normalized.substring(8);
    }

    /** Last four characters of a normalized code. */
    public static String last4(String normalized) {
        if (normalized == null) return null;
        return normalized.length() <= 4 ? normalized : normalized.substring(normalized.length() - 4);
    }

    /**
     * Display-only hint: the last four characters stay visible while the rest is masked.
     * Matches the contract example "••••-••••-••7K2Q".
     */
    public static String maskedFromLast4(String last4) {
        return MASK_PREFIX + (last4 == null ? "" : last4);
    }

    public static String masked(String normalized) {
        return maskedFromLast4(last4(normalized));
    }

    /** HMAC-SHA-256 hex digest of a normalized invite code. */
    public static String hash(String hmacSecret, String normalized) {
        return Crypto.hmacSha256Hex(hmacSecret, normalized);
    }
}
