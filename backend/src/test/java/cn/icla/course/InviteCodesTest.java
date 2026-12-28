package cn.icla.course;

import cn.icla.common.Crypto;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class InviteCodesTest {

    @Test
    void normalizesWhitespaceHyphensCaseAndCrockfordLookAlikes() {
        assertEquals("ABCDEFGHJK2M", InviteCodes.normalize("  abcd-efgh-jk2m  "));
        assertEquals("ABCDEFGHJK2M", InviteCodes.normalize("A B C D E F G H J K 2 M"));
        assertEquals("ABCDEFGHJK2M", InviteCodes.normalize("abcd\tefgh\njk2m"));
        // I/L are read as 1, O as 0 (Crockford Base32 ambiguity folding).
        assertEquals("110", InviteCodes.normalize("i l o"));
        assertEquals("0123416789AB", InviteCodes.normalize("oI2-34L-6789AB"));
        assertNull(InviteCodes.normalize(null));
    }

    @Test
    void acceptsOnlyTwelveCharsFromTheCrockfordAlphabet() {
        assertTrue(InviteCodes.isValidNormalized("ABCDEFGHJK2M"));
        assertTrue(InviteCodes.isValidNormalized("0123456789AB"));
        assertFalse(InviteCodes.isValidNormalized("ABCDEFGHJK2"));   // 11 chars
        assertFalse(InviteCodes.isValidNormalized("ABCDEFGHJK2MM")); // 13 chars
        assertFalse(InviteCodes.isValidNormalized("ABCDEFGHJK2U"));  // U is not in Crockford
        assertFalse(InviteCodes.isValidNormalized("ABCDEFGHJK2-"));
        assertFalse(InviteCodes.isValidNormalized("ABCDEFGHJK2I"));  // must already be folded to 1
        assertFalse(InviteCodes.isValidNormalized("ＡＢＣＤＥＦＧＨＪＫ２Ｍ"));
        assertNull(InviteCodes.normalizeOrNull("not-a-code"));
        assertNull(InviteCodes.normalizeOrNull("ABCD-EFGH-JK2U"));
        assertEquals("ABCDEFGHJK2M", InviteCodes.normalizeOrNull(" abcd efgh jk2m "));
    }

    @Test
    void formatsMasksAndHashesConsistently() {
        String code = InviteCodes.normalize("ABCD-EFGH-JK2M");
        assertEquals("ABCD-EFGH-JK2M", InviteCodes.format(code));
        assertEquals("JK2M", InviteCodes.last4(code));
        // Contract samples show the last four characters kept visible after the masked prefix.
        assertEquals("••••-••••-••JK2M", InviteCodes.masked(code));
        assertEquals("••••-••••-••7K2Q", InviteCodes.maskedFromLast4("7K2Q"));
        assertEquals("••••-••••-••JK2M", InviteCodes.maskedFromLast4(InviteCodes.last4(code)));

        String digest = InviteCodes.hash("unit-test-secret", code);
        assertEquals(Crypto.hmacSha256Hex("unit-test-secret", "ABCDEFGHJK2M"), digest);
        assertEquals(64, digest.length());
        assertNotEquals(digest, InviteCodes.hash("unit-test-secret", "ABCDEFGHJK2N"));
        assertNotEquals(digest, InviteCodes.hash("another-secret", code));
        // The displayed hyphenated form hashes identically once normalized.
        assertEquals(digest, InviteCodes.hash("unit-test-secret", InviteCodes.normalize("abcd-efgh-jk2m")));
    }

    @Test
    void generatedCodesAreAlwaysValidTwelveCharCrockford() {
        for (int i = 0; i < 500; i++) {
            String code = InviteCodes.generate();
            assertEquals(12, code.length());
            assertTrue(InviteCodes.isValidNormalized(code), () -> "invalid generated code: " + code);
            assertEquals(12, InviteCodes.format(code).replace("-", "").length());
        }
    }
}
