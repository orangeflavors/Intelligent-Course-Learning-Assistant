package cn.icla.auth;

import cn.icla.audit.AuditService;
import cn.icla.common.ApiException;
import cn.icla.common.AuthContext;
import cn.icla.common.Crypto;
import cn.icla.common.Db;
import cn.icla.common.Ids;
import cn.icla.common.Json;
import cn.icla.common.Text;
import cn.icla.common.Times;
import cn.icla.common.Validate;
import cn.icla.config.IclaProperties;
import cn.icla.security.JwtService;
import cn.icla.security.PasswordService;
import cn.icla.security.RateLimiter;
import jakarta.annotation.PostConstruct;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A1-A6 authentication and self-account business logic.
 *
 * <p>Security invariants implemented here:</p>
 * <ul>
 *   <li>Passwords are only ever handled as Argon2id hashes; no response, audit row or log line
 *       contains a password, access token or refresh token.</li>
 *   <li>Refresh tokens are 256-bit random values plus a non-secret {@code .<authVersion>}
 *       suffix. Only their SHA-256 digest is persisted ({@code auth_refresh_token.token_hash}).
 *       The suffix lets a refresh prove that the session was issued under the user's current
 *       {@code auth_version}; it cannot be stripped or forged because the digest covers the
 *       whole value.</li>
 *   <li>Every refresh rotates the token. The {@code auth_session} row is the serialisation
 *       point ({@code SELECT ... FOR UPDATE}) so two concurrent refreshes with the same token
 *       produce exactly one winner; the loser sees {@code used_at} inside the grace window and
 *       receives 409 REFRESH_RACE. A replay after the grace window revokes the whole family.</li>
 *   <li>Side effects that must survive a 4xx outcome (failed-login audits, replay revocation)
 *       are committed before the controller raises the exception.</li>
 * </ul>
 */
@Service
public class AuthService {
    static final String REGISTER_IP = "REGISTER_IP";
    static final String LOGIN_ACCOUNT = "LOGIN_ACCOUNT";
    static final String LOGIN_IP = "LOGIN_IP";
    private static final int REGISTER_WINDOW_SECONDS = 3600;
    private static final Pattern USERNAME_PATTERN = Pattern.compile("[A-Za-z0-9_.-]{4,32}");
    private static final Pattern TOKEN_WITH_VERSION =
            Pattern.compile("[A-Za-z0-9_-]{16,128}\\.(\\d{1,9})");
    private static final String SESSION_ACTIVE = "ACTIVE";
    private static final String USER_ACTIVE = "ACTIVE";

    private final Db db;
    private final PasswordService passwords;
    private final JwtService jwt;
    private final RateLimiter limiter;
    private final AuditService audit;
    private final IclaProperties props;
    private final TransactionTemplate tx;

    public AuthService(Db db, PasswordService passwords, JwtService jwt, RateLimiter limiter,
                       AuditService audit, IclaProperties props, PlatformTransactionManager txManager) {
        this.db = db;
        this.passwords = passwords;
        this.jwt = jwt;
        this.limiter = limiter;
        this.audit = audit;
        this.props = props;
        this.tx = new TransactionTemplate(txManager);
    }

    /**
     * Build the fixed dummy Argon2 digest during startup so the first unknown-account login is
     * not measurably slower than a wrong-password login for an existing account.
     */
    @PostConstruct
    void warmUpFakeHash() {
        passwords.fakeVerify("IclaStartupWarmup2026");
    }

    // ------------------------------------------------------------------ A1 register

    public AuthDtos.UserSummary register(Map<String, Object> body, String ip) {
        String username = AuthValidation.username(body);
        String displayName = AuthValidation.displayName(body);
        String password = AuthValidation.requiredString(body, "password", "密码");
        AuthValidation.passwordPolicy(password, passwords);
        String normalized = AuthValidation.normalizeUsername(username);

        // A conflict is decided before the quota is touched: "注册冲突不延长窗口", and the
        // duplicate lookup is cheap enough not to need Argon2 protection.
        if (db.count("SELECT COUNT(*) FROM app_user WHERE username_normalized = ?", normalized) > 0) {
            throw usernameUnavailable();
        }
        limiter.acquire(REGISTER_IP, ip, props.security.registerLimitPerHour, REGISTER_WINDOW_SECONDS);

        String passwordHash = passwords.hash(password);
        String userId = Ids.newId();
        String now = Times.now();
        try {
            tx.executeWithoutResult(status -> {
                db.insert("INSERT INTO app_user (id,username,username_normalized,display_name,password_hash,"
                                + "platform_role,status,auth_version,must_change_password,created_at,updated_at) "
                                + "VALUES (?,?,?,?,?,?,?,?,?,?,?)",
                        userId, username, normalized, displayName, passwordHash, "STUDENT", "ACTIVE", 1, 0, now, now);
                Map<String, Object> metadata = new LinkedHashMap<>();
                metadata.put("platformRole", "STUDENT");
                metadata.put("status", "ACTIVE");
                // Self-registration is an anonymous PLATFORM event attributed to the new account.
                audit.anonymous("AUTH_REGISTERED", userId, "STUDENT", "SUCCESS", null, metadata);
            });
        } catch (DuplicateKeyException race) {
            // Two concurrent registrations for the same normalized name: unique constraint wins.
            throw usernameUnavailable();
        }
        return new AuthDtos.UserSummary(userId, username, displayName, "STUDENT", "ACTIVE", false, now);
    }

    // ------------------------------------------------------------------ A2 login

    public LoginResult login(Map<String, Object> body, String ip) {
        String rawUsername = AuthValidation.requiredString(body, "username", "用户名");
        String rawPassword = AuthValidation.requiredString(body, "password", "密码");
        String username = rawUsername.trim();
        if (username.isEmpty()) throw Validate.fail("username", "REQUIRED", "用户名为必填项。");

        String normalized = AuthValidation.normalizeUsername(username);
        String accountKey = accountKey(ip, normalized);
        int window = props.security.loginWindowSeconds;
        // Both failure windows are checked first: once either is exhausted, even the correct
        // password gets 429 and no user-existence signal is produced.
        limiter.check(LOGIN_ACCOUNT, accountKey, props.security.loginAccountLimit, window);
        limiter.check(LOGIN_IP, ip, props.security.loginIpLimit, window);

        boolean wellFormedName = USERNAME_PATTERN.matcher(username).matches();
        Map<String, Object> user = wellFormedName
                ? db.one("SELECT * FROM app_user WHERE username_normalized = ?", normalized)
                : null;

        int passwordCp = Text.cpLength(rawPassword);
        boolean verifiableLength = passwordCp >= 8 && passwordCp <= 64;
        boolean passwordMatches;
        if (user == null || !verifiableLength) {
            // Equalise the Argon2id cost for unknown accounts and structurally invalid passwords.
            passwords.fakeVerify(rawPassword.length() <= 1024 ? rawPassword : "x");
            passwordMatches = false;
        } else {
            passwordMatches = passwords.matches(rawPassword, Db.str(user, "password_hash"));
        }
        boolean active = user != null && USER_ACTIVE.equals(Db.str(user, "status"));
        if (user == null || !passwordMatches || !active) {
            String reason;
            if (!wellFormedName) reason = "INVALID_USERNAME";
            else if (!verifiableLength) reason = "INVALID_PASSWORD_LENGTH";
            else if (user == null) reason = "UNKNOWN_ACCOUNT";
            else if (!active) reason = "ACCOUNT_DISABLED";
            else reason = "BAD_PASSWORD";
            limiter.record(LOGIN_ACCOUNT, accountKey, window);
            limiter.record(LOGIN_IP, ip, window);
            // Failure audit is written now (auto-commit) so it survives the 401 that follows.
            audit.anonymous("AUTH_LOGIN_FAILED", null, null, "FAILED", "AUTH_INVALID_CREDENTIALS",
                    loginFailureMetadata(normalized, reason));
            throw invalidCredentials();
        }

        String userId = Db.str(user, "id");
        int expectedVersion = Db.integer(user, "auth_version", -1);
        LoginResult result = tx.execute(status -> {
            Map<String, Object> locked = db.one("SELECT * FROM app_user WHERE id = ? FOR UPDATE", userId);
            if (locked == null || !USER_ACTIVE.equals(Db.str(locked, "status"))
                    || Db.integer(locked, "auth_version", -1) != expectedVersion) {
                // Account disabled or credentials rotated between password check and session insert.
                return null;
            }
            Instant now = Instant.now();
            String nowIso = Times.format(now);
            String sessionId = Ids.newId();
            String refreshExpiresAt = Times.format(now.plus(Duration.ofDays(props.jwt.refreshTtlDays)));
            // family_id == session id: one login creates one session family (rotations live
            // under the same session row; revoking the family revokes the session + its tokens).
            db.insert("INSERT INTO auth_session (id,user_id,family_id,status,refresh_expires_at,"
                            + "last_refreshed_at,revoked_at,revoke_reason,created_at,updated_at) "
                            + "VALUES (?,?,?,?,?,?,?,?,?,?)",
                    sessionId, userId, sessionId, SESSION_ACTIVE, refreshExpiresAt, null, null, null, nowIso, nowIso);
            String rawRefreshToken = issueRefreshToken(expectedVersion);
            db.insert("INSERT INTO auth_refresh_token (id,session_id,token_hash,expires_at,used_at,"
                            + "replaced_by_id,revoked_at,created_at) VALUES (?,?,?,?,?,?,?,?)",
                    Ids.newId(), sessionId, tokenHash(rawRefreshToken), refreshExpiresAt, null, null, null, nowIso);
            String accessToken = jwt.issueAccessToken(userId, sessionId, expectedVersion, now);
            Map<String, Object> metadata = new LinkedHashMap<>();
            metadata.put("sessionId", sessionId);
            metadata.put("mustChangePassword", Db.bool(locked, "must_change_password"));
            audit.anonymous("AUTH_LOGIN_SUCCEEDED", userId, Db.str(locked, "platform_role"), "SUCCESS", null, metadata);
            return new LoginResult(accessToken, rawRefreshToken, toSummary(locked));
        });
        if (result == null) {
            limiter.record(LOGIN_ACCOUNT, accountKey, window);
            limiter.record(LOGIN_IP, ip, window);
            audit.anonymous("AUTH_LOGIN_FAILED", null, null, "FAILED", "AUTH_INVALID_CREDENTIALS",
                    loginFailureMetadata(normalized, "ACCOUNT_CHANGED"));
            throw invalidCredentials();
        }
        // A successful login clears only the (IP, normalized username) bucket; the IP bucket
        // keeps counting failures across accounts inside its own window.
        limiter.reset(LOGIN_ACCOUNT, accountKey);
        return result;
    }

    // ------------------------------------------------------------------ A3 refresh

    /**
     * Rotates a refresh token or rejects it according to the refresh table in 2.2.
     * Every outcome with persistent side effects is committed before this method returns, so
     * the controller can safely turn non-success outcomes into ApiExceptions afterwards.
     */
    public RefreshOutcome refresh(String rawRefreshToken) {
        if (rawRefreshToken == null || rawRefreshToken.isBlank() || rawRefreshToken.length() > 512) {
            return RefreshOutcome.invalid();
        }
        String hash = tokenHash(rawRefreshToken);
        // Resolve the session first; the session row is then locked to serialise refreshes of
        // this family. Lock order is always session -> refresh tokens.
        Map<String, Object> tokenRef = db.one("SELECT session_id FROM auth_refresh_token WHERE token_hash = ?", hash);
        if (tokenRef == null) return RefreshOutcome.invalid();
        String sessionId = Db.str(tokenRef, "session_id");
        if (sessionId == null || sessionId.isBlank()) return RefreshOutcome.invalid();
        RefreshOutcome outcome = tx.execute(status -> rotateOrReject(sessionId, hash, rawRefreshToken));
        return outcome == null ? RefreshOutcome.invalid() : outcome;
    }

    private RefreshOutcome rotateOrReject(String sessionId, String tokenHash, String rawToken) {
        Instant now = Instant.now();
        String nowIso = Times.format(now);
        Map<String, Object> session = db.one("SELECT * FROM auth_session WHERE id = ? FOR UPDATE", sessionId);
        if (session == null) return RefreshOutcome.revoked();
        // Re-read the token under the session lock with a locking read; the previous statement
        // may belong to a concurrent winner that has just committed its used_at/replaced_by_id.
        // (FOR UPDATE also guarantees a fresh read under MySQL's REPEATABLE READ isolation.)
        Map<String, Object> token =
                db.one("SELECT * FROM auth_refresh_token WHERE token_hash = ? FOR UPDATE", tokenHash);
        if (token == null || !sessionId.equals(Db.str(token, "session_id"))) return RefreshOutcome.invalid();

        if (!SESSION_ACTIVE.equals(Db.str(session, "status"))) {
            // Already-revoked family: clear any straggling token and report session revocation.
            revokeRemainingTokens(sessionId, nowIso);
            return RefreshOutcome.revoked();
        }

        Instant tokenExpiresAt = Times.parse(Db.str(token, "expires_at"));
        if (tokenExpiresAt == null || !tokenExpiresAt.isAfter(now)) {
            // Missing / older than 7 days: REFRESH_TOKEN_INVALID, and the still-ACTIVE family
            // is revoked defensively (design 5.1.2).
            revokeFamilyForRefresh(session, null, "TOKEN_EXPIRED", "REFRESH_EXPIRED", nowIso);
            return RefreshOutcome.invalid();
        }
        Instant sessionExpiresAt = Times.parse(Db.str(session, "refresh_expires_at"));
        if (sessionExpiresAt == null || !sessionExpiresAt.isAfter(now)) {
            revokeFamilyForRefresh(session, null, "SESSION_EXPIRED", "SESSION_EXPIRED", nowIso);
            return RefreshOutcome.revoked();
        }

        Map<String, Object> user = db.one("SELECT * FROM app_user WHERE id = ?", Db.str(session, "user_id"));
        if (user == null || !USER_ACTIVE.equals(Db.str(user, "status"))) {
            revokeFamilyForRefresh(session, user, "ACCOUNT_DISABLED", "ACCOUNT_DISABLED", nowIso);
            return RefreshOutcome.revoked();
        }
        int currentVersion = Db.integer(user, "auth_version", -1);
        Integer presentedVersion = authVersionFromToken(rawToken);
        if (presentedVersion != null && presentedVersion != currentVersion) {
            revokeFamilyForRefresh(session, user, "AUTH_VERSION_MISMATCH", "AUTH_VERSION_MISMATCH", nowIso);
            return RefreshOutcome.revoked();
        }
        if (Db.str(token, "revoked_at") != null) {
            // A revoked token under an ACTIVE session is inconsistent; close the family.
            revokeFamilyForRefresh(session, user, "TOKEN_REVOKED", "TOKEN_REVOKED", nowIso);
            return RefreshOutcome.revoked();
        }

        if (Db.str(token, "used_at") != null) {
            Instant usedAt = Times.parse(Db.str(token, "used_at"));
            long graceMs = Math.max(0, props.security.refreshGraceSeconds) * 1000L;
            if (usedAt != null && !now.isAfter(usedAt.plusMillis(graceMs))) {
                // In-grace replay: concurrent race or retry. Do not revoke and do not reissue.
                return RefreshOutcome.race();
            }
            // Beyond grace: treat as leaked and revoke the whole family before answering 401.
            revokeFamilyForRefresh(session, user, "REFRESH_REPLAY", "REFRESH_REPLAY", nowIso);
            return RefreshOutcome.invalid();
        }

        // ACTIVE token under an ACTIVE session: rotate atomically.
        String newRawToken = issueRefreshToken(currentVersion);
        String newTokenId = Ids.newId();
        int markedUsed = db.update("UPDATE auth_refresh_token SET used_at = ?, replaced_by_id = ? "
                        + "WHERE id = ? AND used_at IS NULL AND revoked_at IS NULL",
                nowIso, newTokenId, Db.str(token, "id"));
        if (markedUsed != 1) {
            // Defensive: with the session row lock this cannot happen; behave like a lost race.
            return RefreshOutcome.race();
        }
        db.insert("INSERT INTO auth_refresh_token (id,session_id,token_hash,expires_at,used_at,"
                        + "replaced_by_id,revoked_at,created_at) VALUES (?,?,?,?,?,?,?,?)",
                newTokenId, sessionId, tokenHash(newRawToken), Db.str(session, "refresh_expires_at"),
                null, null, null, nowIso);
        db.update("UPDATE auth_session SET last_refreshed_at = ?, updated_at = ? WHERE id = ?",
                nowIso, nowIso, sessionId);
        String accessToken = jwt.issueAccessToken(Db.str(user, "id"), sessionId, currentVersion, now);
        return RefreshOutcome.success(accessToken, newRawToken);
    }

    private void revokeFamilyForRefresh(Map<String, Object> session, Map<String, Object> user,
                                        String revokeReason, String auditReason, String nowIso) {
        String sessionId = Db.str(session, "id");
        String userId = Db.str(session, "user_id");
        int revokedTokens = db.update(
                "UPDATE auth_refresh_token SET revoked_at = ? WHERE session_id = ? AND revoked_at IS NULL",
                nowIso, sessionId);
        db.update("UPDATE auth_session SET status = 'REVOKED', revoked_at = ?, revoke_reason = ?, updated_at = ? "
                + "WHERE id = ? AND status = 'ACTIVE'", nowIso, revokeReason, nowIso, sessionId);
        String role = user == null ? null : Db.str(user, "platform_role");
        if (role == null) {
            Map<String, Object> row = db.one("SELECT platform_role FROM app_user WHERE id = ?", userId);
            role = row == null ? null : Db.str(row, "platform_role");
        }
        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put("reason", auditReason);
        metadata.put("sessionId", sessionId);
        metadata.put("revokedTokens", revokedTokens);
        audit.log("AUTH_SESSION_REVOKED", "PLATFORM", "SESSION", sessionId, null, userId, role,
                "SUCCESS", null, null, metadata);
    }

    private void revokeRemainingTokens(String sessionId, String nowIso) {
        db.update("UPDATE auth_refresh_token SET revoked_at = ? WHERE session_id = ? AND revoked_at IS NULL",
                nowIso, sessionId);
    }

    // ------------------------------------------------------------------ A4 logout

    /**
     * Revokes the current session (located by the validated Bearer first, then by refresh
     * cookie) and all its refresh tokens. Missing/unknown credentials are a silent no-op:
     * the caller still returns 204 and clears the cookie. Only the current session is touched.
     */
    public void logout(String rawRefreshToken) {
        AuthContext.AuthUser actor = AuthContext.current();
        String sessionId = actor == null ? null : actor.sessionId();
        if (sessionId == null && rawRefreshToken != null && !rawRefreshToken.isBlank()) {
            Map<String, Object> token =
                    db.one("SELECT session_id FROM auth_refresh_token WHERE token_hash = ?", tokenHash(rawRefreshToken));
            if (token != null) sessionId = Db.str(token, "session_id");
        }
        if (sessionId == null || sessionId.isBlank()) return;
        final String sid = sessionId;
        tx.executeWithoutResult(status -> {
            Map<String, Object> session = db.one("SELECT * FROM auth_session WHERE id = ? FOR UPDATE", sid);
            if (session == null || !SESSION_ACTIVE.equals(Db.str(session, "status"))) return;
            String userId = Db.str(session, "user_id");
            Map<String, Object> user = db.one("SELECT platform_role FROM app_user WHERE id = ?", userId);
            String role = user == null ? null : Db.str(user, "platform_role");
            Instant now = Instant.now();
            String nowIso = Times.format(now);
            db.update("UPDATE auth_refresh_token SET revoked_at = ? WHERE session_id = ? AND revoked_at IS NULL",
                    nowIso, sid);
            db.update("UPDATE auth_session SET status = 'REVOKED', revoked_at = ?, revoke_reason = 'LOGOUT', updated_at = ? "
                    + "WHERE id = ? AND status = 'ACTIVE'", nowIso, nowIso, sid);
            Map<String, Object> metadata = new LinkedHashMap<>();
            metadata.put("reason", "LOGOUT");
            metadata.put("sessionId", sid);
            audit.log("AUTH_LOGOUT", "PLATFORM", "SESSION", sid, null, userId, role,
                    "SUCCESS", null, null, metadata);
        });
    }

    // ------------------------------------------------------------------ A5 me

    public AuthDtos.UserSummary me() {
        AuthContext.AuthUser actor = AuthContext.require();
        Map<String, Object> row = db.one("SELECT * FROM app_user WHERE id = ?", actor.userId());
        if (row == null || !USER_ACTIVE.equals(Db.str(row, "status"))
                || Db.integer(row, "auth_version", -1) != actor.authVersion()) {
            throw ApiException.unauthorized("AUTH_SESSION_REVOKED", "登录会话已失效，请重新登录。");
        }
        return toSummary(row);
    }

    // ------------------------------------------------------------------ A6 change password

    public void changePassword(Map<String, Object> body, String ip) {
        AuthContext.AuthUser actor = AuthContext.require();
        String currentPassword = AuthValidation.requiredString(body, "currentPassword", "当前密码");
        String newPassword = AuthValidation.requiredString(body, "newPassword", "新密码");
        String accountKey = accountKey(ip, AuthValidation.normalizeUsername(actor.username()));
        int window = props.security.loginWindowSeconds;
        // A6 current-password failures share the (IP, normalized username) login-failure bucket.
        limiter.check(LOGIN_ACCOUNT, accountKey, props.security.loginAccountLimit, window);

        Map<String, Object> user = db.one("SELECT * FROM app_user WHERE id = ?", actor.userId());
        if (user == null || !USER_ACTIVE.equals(Db.str(user, "status"))
                || Db.integer(user, "auth_version", -1) != actor.authVersion()) {
            throw ApiException.unauthorized("AUTH_SESSION_REVOKED", "登录会话已失效，请重新登录。");
        }
        String currentHash = Db.str(user, "password_hash");
        boolean currentOk = currentPassword.length() <= 1024 && passwords.matches(currentPassword, currentHash);
        if (!currentOk) {
            limiter.record(LOGIN_ACCOUNT, accountKey, window);
            throw ApiException.unprocessable("CURRENT_PASSWORD_INCORRECT", "当前密码不正确。");
        }
        AuthValidation.passwordPolicy(newPassword, passwords);
        if (newPassword.equals(currentPassword)) {
            throw ApiException.unprocessable("PASSWORD_POLICY_VIOLATION", "新密码不得与当前密码相同。");
        }
        // Hash outside the row lock so the lock is held for the shortest possible time.
        String newHash = passwords.hash(newPassword);

        tx.executeWithoutResult(status -> {
            Map<String, Object> locked = db.one("SELECT * FROM app_user WHERE id = ? FOR UPDATE", actor.userId());
            if (locked == null || !USER_ACTIVE.equals(Db.str(locked, "status"))
                    || Db.integer(locked, "auth_version", -1) != actor.authVersion()) {
                throw ApiException.unauthorized("AUTH_SESSION_REVOKED", "登录会话已失效，请重新登录。");
            }
            if (!currentHash.equals(Db.str(locked, "password_hash"))) {
                throw ApiException.unprocessable("CURRENT_PASSWORD_INCORRECT", "当前密码不正确。");
            }
            boolean clearedMustChange = Db.bool(locked, "must_change_password");
            Instant now = Instant.now();
            String nowIso = Times.format(now);
            // Lock order: app_user -> auth_session rows -> auth_refresh_token rows (same order
            // as refresh/logout; no transaction takes these locks in the opposite order).
            // Lock the session rows first; the following token UPDATE only touches rows whose
            // session has already been locked above.
            db.list("SELECT id FROM auth_session WHERE user_id = ? AND status = 'ACTIVE' ORDER BY id FOR UPDATE",
                    actor.userId());
            int revokedTokens = db.update(
                    "UPDATE auth_refresh_token SET revoked_at = ? WHERE revoked_at IS NULL "
                            + "AND session_id IN (SELECT id FROM auth_session WHERE user_id = ?)",
                    nowIso, actor.userId());
            int revokedSessions = db.update(
                    "UPDATE auth_session SET status = 'REVOKED', revoked_at = ?, revoke_reason = 'PASSWORD_CHANGED', "
                            + "updated_at = ? WHERE user_id = ? AND status = 'ACTIVE'",
                    nowIso, nowIso, actor.userId());
            int updated = db.update(
                    "UPDATE app_user SET password_hash = ?, auth_version = auth_version + 1, must_change_password = 0, "
                            + "updated_at = ? WHERE id = ? AND auth_version = ?",
                    newHash, nowIso, actor.userId(), actor.authVersion());
            if (updated != 1) {
                // Roll back everything (including audits) if the version moved underneath us.
                throw ApiException.unauthorized("AUTH_SESSION_REVOKED", "登录会话已失效，请重新登录。");
            }
            Map<String, Object> changed = new LinkedHashMap<>();
            changed.put("reason", "PASSWORD_CHANGED");
            changed.put("sessionsRevoked", revokedSessions);
            changed.put("tokensRevoked", revokedTokens);
            changed.put("mustChangePasswordCleared", clearedMustChange);
            audit.log("AUTH_PASSWORD_CHANGED", "PLATFORM", "USER", actor.userId(), null,
                    actor.userId(), actor.platformRole(), "SUCCESS", null, null, changed);
            Map<String, Object> revoked = new LinkedHashMap<>();
            revoked.put("reason", "PASSWORD_CHANGED");
            revoked.put("sessionsRevoked", revokedSessions);
            revoked.put("tokensRevoked", revokedTokens);
            audit.log("AUTH_SESSION_REVOKED", "PLATFORM", "USER", actor.userId(), null,
                    actor.userId(), actor.platformRole(), "SUCCESS", null, null, revoked);
        });
        limiter.reset(LOGIN_ACCOUNT, accountKey);
    }

    // ------------------------------------------------------------------ helpers

    /** {accessToken, refreshToken, user}; the refresh token is only placed in a Set-Cookie. */
    public record LoginResult(String accessToken, String refreshToken, AuthDtos.UserSummary user) {}

    /**
     * Controller-facing outcome of A3. INVALID / REVOKED require a cleared cookie; RACE keeps
     * the cookie untouched (the browser may already hold the winner's cookie).
     */
    public record RefreshOutcome(Kind kind, String accessToken, String refreshToken) {
        public enum Kind { SUCCESS, RACE, INVALID, REVOKED }

        static RefreshOutcome success(String accessToken, String refreshToken) {
            return new RefreshOutcome(Kind.SUCCESS, accessToken, refreshToken);
        }

        static RefreshOutcome race() {
            return new RefreshOutcome(Kind.RACE, null, null);
        }

        static RefreshOutcome invalid() {
            return new RefreshOutcome(Kind.INVALID, null, null);
        }

        static RefreshOutcome revoked() {
            return new RefreshOutcome(Kind.REVOKED, null, null);
        }
    }

    private static String accountKey(String ip, String normalizedUsername) {
        return ip + "|" + (normalizedUsername == null ? "" : normalizedUsername);
    }

    private static String issueRefreshToken(int authVersion) {
        // 256 bits of randomness, plus the auth_version needed to detect stale-token reuse
        // without storing the version in a schema that has no column for it.
        return Crypto.randomToken(32) + "." + authVersion;
    }

    private static String tokenHash(String rawToken) {
        return Json.sha256Hex(rawToken);
    }

    private static Integer authVersionFromToken(String rawToken) {
        if (rawToken == null) return null;
        Matcher m = TOKEN_WITH_VERSION.matcher(rawToken);
        if (!m.matches()) return null;
        try {
            return Integer.parseInt(m.group(1));
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private Map<String, Object> loginFailureMetadata(String normalizedUsername, String reason) {
        Map<String, Object> metadata = new LinkedHashMap<>();
        // Only an HMAC of the normalized login name plus a failure category — never the raw
        // username, password, IP, remaining attempts or any cookie/token value.
        metadata.put("usernameHmac", Crypto.hmacSha256Hex(props.security.hmacSecret,
                normalizedUsername == null ? "" : normalizedUsername));
        metadata.put("reason", reason);
        return metadata;
    }

    private static AuthDtos.UserSummary toSummary(Map<String, Object> row) {
        return new AuthDtos.UserSummary(
                Db.str(row, "id"),
                Db.str(row, "username"),
                Db.str(row, "display_name"),
                Db.str(row, "platform_role"),
                Db.str(row, "status"),
                Db.bool(row, "must_change_password"),
                Db.str(row, "created_at"));
    }

    private static ApiException usernameUnavailable() {
        return ApiException.conflict("USERNAME_UNAVAILABLE", "该用户名不可用，请更换后重试。");
    }

    private static ApiException invalidCredentials() {
        return ApiException.unauthorized("AUTH_INVALID_CREDENTIALS", "用户名或密码不正确。");
    }
}
