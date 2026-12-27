package cn.icla.admin;

import cn.icla.common.ApiException;
import cn.icla.common.Crypto;
import cn.icla.security.PasswordService;

/**
 * One-time temporary password generation for B2/B5.
 *
 * <p>The password is generated with {@link Crypto#randomPassword(int)} (16 chars, guaranteed at
 * least one letter and one digit) and checked against the P0 password policy before it is
 * hashed with Argon2id through {@link PasswordService}. A generation failure is retried and, if
 * it somehow persists, surfaces as an internal error - never as a 422 password-policy error for
 * a server-generated credential.</p>
 */
final class AdminPasswords {
    static final int LENGTH = 16;
    private static final int MAX_ATTEMPTS = 5;

    private AdminPasswords() {}

    static String generate(PasswordService passwords) {
        for (int attempt = 0; attempt < MAX_ATTEMPTS; attempt++) {
            String candidate = Crypto.randomPassword(LENGTH);
            try {
                passwords.requirePolicy(candidate);
                return candidate;
            } catch (ApiException ignored) {
                // Re-roll; a server-generated credential must never fail the request with 422.
            }
        }
        throw ApiException.internal();
    }

    /** Argon2id hash of a generated or caller-supplied password. */
    static String hash(PasswordService passwords, String rawPassword) {
        return passwords.hash(rawPassword);
    }
}
