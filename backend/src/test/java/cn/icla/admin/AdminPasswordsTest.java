package cn.icla.admin;

import cn.icla.common.ApiException;
import cn.icla.security.PasswordService;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

import java.util.HashSet;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Pure unit tests for the one-time temporary password policy (B2/B5). */
class AdminPasswordsTest {
    private final PasswordService passwords = new PasswordService();

    @Test
    void temporaryPasswordIsSixteenRandomCharsSatisfyingThePasswordPolicy() {
        Set<String> seen = new HashSet<>();
        for (int i = 0; i < 20; i++) {
            String pw = AdminPasswords.generate(passwords);
            assertEquals(16, pw.length(), "raw length must be 16");
            assertEquals(16, pw.codePointCount(0, pw.length()), "code-point length must be 16");
            assertTrue(pw.chars().anyMatch(Character::isLetter), "must contain a letter");
            assertTrue(pw.chars().anyMatch(c -> c >= '0' && c <= '9'), "must contain a digit");
            assertDoesNotThrow(() -> passwords.requirePolicy(pw));
            assertTrue(seen.add(pw), "generated passwords must not repeat");
        }
    }

    @Test
    void temporaryPasswordIsPersistedOnlyAsAnArgon2idHash() {
        String raw = AdminPasswords.generate(passwords);
        String hash = AdminPasswords.hash(passwords, raw);
        assertNotEquals(raw, hash);
        assertTrue(hash.startsWith("$argon2id$"), "hash must be Argon2id: " + hash);
        assertFalse(hash.contains(raw), "hash must not contain the plaintext");
        assertTrue(passwords.matches(raw, hash));
        assertFalse(passwords.matches(raw + "x", hash));
        assertFalse(passwords.matches("", hash));
    }

    @Test
    void generationRetriesTransientPolicyFailureAndReturnsAValidPassword() {
        int[] calls = {0};
        PasswordService flaky = new PasswordService() {
            @Override
            public void requirePolicy(String password) {
                calls[0]++;
                if (calls[0] <= 2) {
                    throw ApiException.unprocessable("PASSWORD_POLICY_VIOLATION", "transient");
                }
                super.requirePolicy(password);
            }
        };
        String pw = AdminPasswords.generate(flaky);
        assertEquals(3, calls[0], "must re-roll instead of surfacing the policy failure");
        assertEquals(16, pw.length());
        assertDoesNotThrow(() -> passwords.requirePolicy(pw));
    }

    @Test
    void persistentGenerationFailureIsInternalErrorNotPasswordPolicyViolation() {
        PasswordService alwaysFails = new PasswordService() {
            @Override
            public void requirePolicy(String password) {
                throw ApiException.unprocessable("PASSWORD_POLICY_VIOLATION", "never valid");
            }
        };
        ApiException ex = assertThrows(ApiException.class, () -> AdminPasswords.generate(alwaysFails));
        assertEquals(HttpStatus.INTERNAL_SERVER_ERROR, ex.status());
        assertEquals("INTERNAL_ERROR", ex.code());
        assertNotEquals("PASSWORD_POLICY_VIOLATION", ex.code());
    }
}
