package cn.icla.auth;

import cn.icla.audit.AuditService;
import cn.icla.common.ApiException;
import cn.icla.common.Db;
import cn.icla.config.IclaProperties;
import cn.icla.security.PasswordService;
import cn.icla.security.RateLimiter;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionStatus;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Pure unit tests for the non-obvious login failure rules (no Spring context, no Mockito, no
 * real Argon2 work): unknown accounts must still pay the fake Argon2id cost, failure audit
 * metadata must be HMAC-only, and an exhausted failure window must reject before any
 * credential processing. Hand-written fakes keep the test runnable on any JDK.
 */
class AuthServiceUnitTest {
    /** Fails loudly if the tested code path unexpectedly opens a transaction. */
    private static final PlatformTransactionManager NO_TX = new PlatformTransactionManager() {
        @Override
        public TransactionStatus getTransaction(TransactionDefinition definition) {
            throw new IllegalStateException("unexpected transaction in unit test");
        }

        @Override
        public void commit(TransactionStatus status) {
            throw new IllegalStateException("unexpected transaction in unit test");
        }

        @Override
        public void rollback(TransactionStatus status) {
            throw new IllegalStateException("unexpected transaction in unit test");
        }
    };

    private static final class FakeDb extends Db {
        final List<String> calls = new ArrayList<>();
        final Map<String, Map<String, Object>> users = new HashMap<>();

        FakeDb() {
            super(null);
        }

        @Override
        public Map<String, Object> one(String sql, Object... args) {
            calls.add(sql);
            if (sql.startsWith("SELECT * FROM app_user WHERE username_normalized")) {
                return args.length > 0 ? users.get(String.valueOf(args[0])) : null;
            }
            return null;
        }

        @Override
        public long count(String sql, Object... args) {
            calls.add(sql);
            return 0;
        }

        @Override
        public int update(String sql, Object... args) {
            calls.add(sql);
            return 0;
        }

        @Override
        public int insert(String sql, Object... args) {
            calls.add(sql);
            return 0;
        }
    }

    private static final class FakePasswordService extends PasswordService {
        final List<String> fakeVerified = new ArrayList<>();
        final List<String> matched = new ArrayList<>();
        final List<String> hashed = new ArrayList<>();

        @Override
        public void fakeVerify(String rawPassword) {
            fakeVerified.add(rawPassword);
        }

        @Override
        public boolean matches(String rawPassword, String encoded) {
            matched.add(rawPassword);
            return false;
        }

        @Override
        public String hash(String rawPassword) {
            hashed.add(rawPassword);
            return "$argon2id$fake";
        }
    }

    private static final class FakeRateLimiter extends RateLimiter {
        final List<String> events = new ArrayList<>();
        RuntimeException failCheck;

        @Override
        public void check(String category, String subject, int limit, int windowSeconds) {
            events.add("check:" + category + ":" + subject + ":" + limit + ":" + windowSeconds);
            if (failCheck != null) throw failCheck;
        }

        @Override
        public void record(String category, String subject, int windowSeconds) {
            events.add("record:" + category + ":" + subject + ":" + windowSeconds);
        }

        @Override
        public void reset(String category, String subject) {
            events.add("reset:" + category + ":" + subject);
        }

        @Override
        public void acquire(String category, String subject, int limit, int windowSeconds) {
            events.add("acquire:" + category + ":" + subject + ":" + limit + ":" + windowSeconds);
        }
    }

    private static final class FakeAudit extends AuditService {
        record Anonymous(String action, String actorUserId, String actorRole, String result,
                         String errorCategory, Map<String, Object> metadata) {}

        final List<Anonymous> anonymous = new ArrayList<>();

        FakeAudit() {
            super(null);
        }

        @Override
        public void anonymous(String action, String actorUserId, String actorRole, String result,
                              String errorCategory, Map<String, Object> metadata) {
            anonymous.add(new Anonymous(action, actorUserId, actorRole, result, errorCategory, metadata));
        }
    }

    private record Harness(FakeDb db, FakePasswordService passwords, FakeRateLimiter limiter,
                           FakeAudit audit, AuthService service) {}

    private static Harness harness() {
        FakeDb db = new FakeDb();
        FakePasswordService passwords = new FakePasswordService();
        FakeRateLimiter limiter = new FakeRateLimiter();
        FakeAudit audit = new FakeAudit();
        // JwtService is null on purpose: the rejected paths must not reach token issuance.
        AuthService service = new AuthService(db, passwords, null, limiter, audit,
                new IclaProperties(), NO_TX);
        return new Harness(db, passwords, limiter, audit, service);
    }

    @Test
    void unknownAccountPaysFakeArgon2CostAndAuditNeverContainsTheRawUsername() {
        Harness h = harness();

        ApiException ex = assertThrows(ApiException.class, () -> h.service.login(
                Map.of("username", "Ghost_User", "password", "WrongPass123"), "203.0.113.9"));

        assertEquals(HttpStatus.UNAUTHORIZED, ex.status());
        assertEquals("AUTH_INVALID_CREDENTIALS", ex.code());
        assertFalse(ex.retryable());
        assertNull(ex.details());
        assertEquals("用户名或密码不正确。", ex.getMessage());

        // Unknown account: fake Argon2id verification runs, the real matcher does not.
        assertEquals(List.of("WrongPass123"), h.passwords.fakeVerified);
        assertTrue(h.passwords.matched.isEmpty());
        assertTrue(h.passwords.hashed.isEmpty());
        assertEquals(List.of(
                        "check:LOGIN_ACCOUNT:203.0.113.9|ghost_user:5:900",
                        "check:LOGIN_IP:203.0.113.9:30:900",
                        "record:LOGIN_ACCOUNT:203.0.113.9|ghost_user:900",
                        "record:LOGIN_IP:203.0.113.9:900"),
                h.limiter.events, "only the failure quota is touched; the account bucket is never reset");
        assertEquals(List.of("SELECT * FROM app_user WHERE username_normalized = ?"), h.db.calls,
                "an unknown account must not trigger any write");

        assertEquals(1, h.audit.anonymous.size());
        FakeAudit.Anonymous row = h.audit.anonymous.get(0);
        assertEquals("AUTH_LOGIN_FAILED", row.action());
        assertNull(row.actorUserId());
        assertNull(row.actorRole());
        assertEquals("FAILED", row.result());
        assertEquals("AUTH_INVALID_CREDENTIALS", row.errorCategory());
        Map<String, Object> meta = row.metadata();
        assertEquals("UNKNOWN_ACCOUNT", meta.get("reason"));
        assertTrue(meta.containsKey("usernameHmac"));
        assertFalse(meta.containsKey("username"));
        assertFalse(meta.containsKey("password"));
        assertFalse(meta.containsKey("ip"));
        assertFalse(meta.values().stream().map(String::valueOf)
                .anyMatch(v -> v.toLowerCase().contains("ghost")));
    }

    @Test
    void exhaustedFailureWindowReturns429BeforeAnyCredentialWork() {
        Harness h = harness();
        h.limiter.failCheck = ApiException.rateLimited(123);

        ApiException ex = assertThrows(ApiException.class, () -> h.service.login(
                Map.of("username", "Ghost_User", "password", "WrongPass123"), "203.0.113.9"));

        assertEquals(HttpStatus.TOO_MANY_REQUESTS, ex.status());
        assertEquals("RATE_LIMITED", ex.code());
        assertEquals(123, ex.retryAfterSeconds());
        assertTrue(ex.retryable());
        assertEquals(List.of("check:LOGIN_ACCOUNT:203.0.113.9|ghost_user:5:900"), h.limiter.events,
                "the limiter must throw before the password check or any failure record");
        assertTrue(h.db.calls.isEmpty(), "no user lookup may happen after the account bucket is exhausted");
        assertTrue(h.passwords.fakeVerified.isEmpty());
        assertTrue(h.passwords.matched.isEmpty());
        assertTrue(h.audit.anonymous.isEmpty(), "a rate-limited request is not a credential attempt");
    }

    @Test
    void outOfRangePasswordOnLoginIsAUniform401WithFakeVerify() {
        Harness h = harness();
        h.db.users.put("bob_login", Map.of(
                "id", "0194f0c2-0000-7000-8000-000000000001",
                "username_normalized", "bob_login",
                "password_hash", "$argon2id$fake",
                "status", "ACTIVE",
                "auth_version", 1));

        // The submitted password is outside the 8-64 policy range: treat it as invalid credentials
        // (401) and never feed an oversized/invalid string to the real Argon2id matcher.
        ApiException ex = assertThrows(ApiException.class, () -> h.service.login(
                Map.of("username", "bob_login", "password", "short"), "203.0.113.10"));
        assertEquals("AUTH_INVALID_CREDENTIALS", ex.code());
        assertEquals(List.of("short"), h.passwords.fakeVerified);
        assertTrue(h.passwords.matched.isEmpty());
        assertTrue(h.limiter.events.contains("record:LOGIN_ACCOUNT:203.0.113.10|bob_login:900"));
        assertTrue(h.limiter.events.contains("record:LOGIN_IP:203.0.113.10:900"));
        assertEquals("INVALID_PASSWORD_LENGTH", h.audit.anonymous.get(0).metadata().get("reason"));
    }

    @Test
    void registerRejectsPasswordPolicyBreachBeforeTouchingTheDatabase() {
        FakeDb db = new FakeDb();
        FakeRateLimiter limiter = new FakeRateLimiter();
        FakeAudit audit = new FakeAudit();
        AuthService service = new AuthService(db, new PasswordService(), null, limiter, audit,
                new IclaProperties(), NO_TX);

        ApiException ex = assertThrows(ApiException.class, () -> service.register(
                Map.of("username", "valid_name", "displayName", "名称", "password", "onlyletters"),
                "203.0.113.11"));
        assertEquals(HttpStatus.UNPROCESSABLE_ENTITY, ex.status());
        assertEquals("PASSWORD_POLICY_VIOLATION", ex.code());
        assertTrue(db.calls.isEmpty(), "a policy breach must not reach username lookup, quota or insert");
        assertTrue(limiter.events.isEmpty());
        assertTrue(audit.anonymous.isEmpty());
    }
}
