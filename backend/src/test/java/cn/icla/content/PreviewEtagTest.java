package cn.icla.content;

import cn.icla.common.ApiException;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PreviewEtagTest {
    private static final String VERSION = "0194f0c2-7a10-7b2e-9a31-000000000321";
    private static final String CONTENT = "a".repeat(64);
    private static final String WARNINGS = "b".repeat(64);
    private static final String EFFECTIVE = "0194f0c2-7a10-7b2e-9a31-000000000311";

    private static String expected(String version, String content, int revision, String warnings,
                                   String effective, String status) throws Exception {
        String input = "ICLA-PREVIEW-V1|" + version + "|" + content + "|" + revision + "|" + warnings
                + "|" + effective + "|" + status;
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        byte[] digest = md.digest(input.getBytes(StandardCharsets.UTF_8));
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 16; i++) sb.append(String.format("%02x", digest[i]));
        return "\"pv1-" + sb + "\"";
    }

    @Test
    void etagMatchesTheDocumentedFormula() throws Exception {
        String quoted = PreviewEtag.quoted(VERSION, CONTENT, 1, WARNINGS, EFFECTIVE, "PUBLISHED");
        assertEquals(expected(VERSION, CONTENT, 1, WARNINGS, EFFECTIVE, "PUBLISHED"), quoted);
        assertTrue(quoted.matches("^\"pv1-[0-9a-f]{32}\"$"), "must be a strong ETag with 32 lowercase hex chars");
        assertEquals(38, quoted.length());
        assertEquals(PreviewEtag.unquoted(VERSION, CONTENT, 1, WARNINGS, EFFECTIVE, "PUBLISHED"),
                quoted.substring(1, quoted.length() - 1));
        assertEquals(expected(VERSION, CONTENT, 1, "", "-", "UNPUBLISHED"),
                PreviewEtag.quoted(VERSION, CONTENT, 1, "", null, "UNPUBLISHED"));
        assertEquals(PreviewEtag.quoted(VERSION, CONTENT, 1, WARNINGS, EFFECTIVE, "PUBLISHED"),
                PreviewEtag.quoted(VERSION, CONTENT, 1, WARNINGS, EFFECTIVE, "PUBLISHED"));
    }

    @Test
    void everyInputChangesTheEtag() {
        String base = PreviewEtag.quoted(VERSION, CONTENT, 1, WARNINGS, EFFECTIVE, "PUBLISHED");
        assertNotEquals(base, PreviewEtag.quoted("0194f0c2-7a10-7b2e-9a31-000000000322", CONTENT, 1, WARNINGS, EFFECTIVE, "PUBLISHED"));
        assertNotEquals(base, PreviewEtag.quoted(VERSION, "c".repeat(64), 1, WARNINGS, EFFECTIVE, "PUBLISHED"));
        assertNotEquals(base, PreviewEtag.quoted(VERSION, CONTENT, 2, WARNINGS, EFFECTIVE, "PUBLISHED"));
        assertNotEquals(base, PreviewEtag.quoted(VERSION, CONTENT, 1, "d".repeat(64), EFFECTIVE, "PUBLISHED"));
        assertNotEquals(base, PreviewEtag.quoted(VERSION, CONTENT, 1, WARNINGS, null, "PUBLISHED"));
        assertNotEquals(base, PreviewEtag.quoted(VERSION, CONTENT, 1, WARNINGS, "0194f0c2-7a10-7b2e-9a31-000000000399", "PUBLISHED"));
        assertNotEquals(base, PreviewEtag.quoted(VERSION, CONTENT, 1, WARNINGS, EFFECTIVE, "WITHDRAWN"));
        assertNotEquals(base, PreviewEtag.quoted(VERSION, CONTENT, 1, "", EFFECTIVE, "PUBLISHED"));
    }

    @Test
    void ifMatchAcceptsOnlyAConcreteStrongPreviewEtag() {
        String valid = PreviewEtag.quoted(VERSION, CONTENT, 1, WARNINGS, EFFECTIVE, "PUBLISHED");
        assertTrue(PreviewEtag.validIfMatch(valid));
        // Weak tags, wildcard, lists, surrounding whitespace, uppercase hex and wrong lengths are all invalid.
        assertFalse(PreviewEtag.validIfMatch(null));
        assertFalse(PreviewEtag.validIfMatch(""));
        assertFalse(PreviewEtag.validIfMatch("*"));
        assertFalse(PreviewEtag.validIfMatch("W/" + valid));
        assertFalse(PreviewEtag.validIfMatch(valid.substring(1, valid.length() - 1)));
        assertFalse(PreviewEtag.validIfMatch(valid + "," + valid));
        assertFalse(PreviewEtag.validIfMatch("\"" + "pv1-" + "A".repeat(32) + "\""));
        assertFalse(PreviewEtag.validIfMatch("\"pv1-" + "a".repeat(31) + "\""));
        assertFalse(PreviewEtag.validIfMatch("\"pv2-" + "a".repeat(32) + "\""));
        assertFalse(PreviewEtag.validIfMatch(" " + valid + " "));

        ApiException missing = PreviewEtag.missingIfMatch();
        assertEquals(400, missing.status().value());
        assertEquals("VALIDATION_FAILED", missing.code());
        assertTrue(missing.details().toString().contains("If-Match"));
        ApiException invalid = PreviewEtag.invalidIfMatch();
        assertEquals(400, invalid.status().value());
        assertEquals("VALIDATION_FAILED", invalid.code());
    }

    @Test
    void headerValidationHelperUses400AndFieldDetails() {
        ApiException ex = ContentConstants.badHeaderField("If-Match", "REQUIRED", "缺少 If-Match 请求头。");
        assertEquals(400, ex.status().value());
        assertEquals("VALIDATION_FAILED", ex.code());
        assertTrue(ex.details().toString().contains("fields"));
        ApiException confirm = ContentConstants.confirmationRequired();
        assertEquals(400, confirm.status().value());
        assertEquals("CONFIRMATION_REQUIRED", confirm.code());
        assertFalse(confirm.details().toString().contains("VERSION"), "must not echo the target resource id");
    }
}
