package cn.icla.security;

import cn.icla.common.ApiException;
import cn.icla.common.Text;
import org.springframework.security.crypto.argon2.Argon2PasswordEncoder;
import org.springframework.stereotype.Service;

/**
 * Argon2id password hashing and P0 password policy:
 * 8-64 code points, at least one letter and one digit, no control characters.
 */
@Service
public class PasswordService {
    private final Argon2PasswordEncoder encoder = Argon2PasswordEncoder.defaultsForSpringSecurity_v5_8();
    private volatile String dummyHash;

    public String hash(String rawPassword) {
        return encoder.encode(rawPassword);
    }

    public boolean matches(String rawPassword, String encoded) {
        if (rawPassword == null || encoded == null || encoded.isBlank()) return false;
        try {
            return encoder.matches(rawPassword, encoded);
        } catch (RuntimeException e) {
            return false;
        }
    }

    /** Equalises the cost of unknown-account and wrong-password login attempts. */
    public void fakeVerify(String rawPassword) {
        String h = dummyHash;
        if (h == null) {
            synchronized (this) {
                if (dummyHash == null) dummyHash = encoder.encode("IclaDummyPassword2026");
                h = dummyHash;
            }
        }
        try {
            encoder.matches(rawPassword == null ? "x" : rawPassword, h);
        } catch (RuntimeException ignored) {
        }
    }

    /** Throws 422 PASSWORD_POLICY_VIOLATION for policy breaches. */
    public void requirePolicy(String password) {
        if (password == null) {
            throw ApiException.validationField("password", "REQUIRED", "密码为必填项。");
        }
        int cp = Text.cpLength(password);
        if (cp < 8 || cp > 64) {
            throw ApiException.unprocessable("PASSWORD_POLICY_VIOLATION", "密码长度须为 8–64 个字符。");
        }
        if (Text.hasForbiddenControl(password, false)) {
            throw ApiException.unprocessable("PASSWORD_POLICY_VIOLATION", "密码包含不允许的控制字符。");
        }
        boolean hasLetter = false;
        boolean hasDigit = false;
        for (int i = 0; i < password.length(); ) {
            int c = password.codePointAt(i);
            i += Character.charCount(c);
            if (Character.isLetter(c)) hasLetter = true;
            if (Character.isDigit(c)) hasDigit = true;
        }
        if (!hasLetter || !hasDigit) {
            throw ApiException.unprocessable("PASSWORD_POLICY_VIOLATION", "密码须至少包含一个字母和一个数字。");
        }
    }
}
