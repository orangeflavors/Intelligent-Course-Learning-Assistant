package cn.icla.auth;

import cn.icla.common.Db;
import cn.icla.common.Json;
import cn.icla.common.Times;
import cn.icla.config.IclaProperties;
import cn.icla.security.AuthFilter;
import cn.icla.security.RateLimiter;
import cn.icla.web.CachedBodyFilter;
import cn.icla.web.GlobalExceptionHandler;
import cn.icla.web.ResponseCaptureFilter;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.Import;
import org.springframework.core.env.MapPropertySource;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockServletContext;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.support.AnnotationConfigWebApplicationContext;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

/**
 * A1-A6 integration tests against an isolated H2 in-memory database, with Flyway creating the
 * real schema. The test application imports only the auth/security/common/audit beans and the
 * global exception handler, so unrelated feature modules cannot affect these tests.
 *
 * <p>The minimal Spring context is booted directly in {@link #bootContext()} instead of via
 * {@code @SpringBootTest}: Spring Boot's test-context Mockito listener cannot self-attach on
 * the JDK used by this environment, and these tests need no mocking at all.</p>
 */
class AuthFlowIntegrationTest {
    private static final String ORIGIN = "http://localhost";
    private static final String PASSWORD = "Passw0rd!23";
    private static final String TOKEN_TYPE = "Bearer";

    @Configuration
    @EnableAutoConfiguration
    @EnableConfigurationProperties(IclaProperties.class)
    @ComponentScan(basePackages = {"cn.icla.auth", "cn.icla.security", "cn.icla.common", "cn.icla.audit"})
    @Import({GlobalExceptionHandler.class, CachedBodyFilter.class, ResponseCaptureFilter.class})
    static class AuthTestApp {
    }

    private static AnnotationConfigWebApplicationContext context;
    private static MockMvc mvc;
    private static Db db;
    private static AuthService authService;
    private static RateLimiter rateLimiter;
    private static IclaProperties props;
    private static int ipCounter;

    @BeforeAll
    static void bootContext() {
        AnnotationConfigWebApplicationContext ctx = new AnnotationConfigWebApplicationContext();
        ctx.setServletContext(new MockServletContext());
        Map<String, Object> properties = new LinkedHashMap<>();
        properties.put("spring.datasource.url",
                "jdbc:h2:mem:icla_auth_flow_20261225;MODE=MySQL;DATABASE_TO_LOWER=TRUE;"
                        + "CASE_INSENSITIVE_IDENTIFIERS=TRUE;DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=10000");
        properties.put("spring.datasource.driver-class-name", "org.h2.Driver");
        properties.put("spring.datasource.username", "sa");
        properties.put("spring.datasource.password", "");
        properties.put("spring.datasource.hikari.maximum-pool-size", "12");
        properties.put("spring.flyway.enabled", "true");
        properties.put("icla.data-dir", "target/test-data-auth");
        properties.put("icla.demo.enabled", "false");
        properties.put("icla.cookie-secure", "false");
        properties.put("icla.allowed-origins", "http://localhost,http://localhost:80");
        ctx.getEnvironment().getPropertySources().addFirst(new MapPropertySource("authTest", properties));
        ctx.register(AuthTestApp.class);
        ctx.refresh();
        context = ctx;
        db = ctx.getBean(Db.class);
        authService = ctx.getBean(AuthService.class);
        rateLimiter = ctx.getBean(RateLimiter.class);
        props = ctx.getBean(IclaProperties.class);
        mvc = MockMvcBuilders.webAppContextSetup(ctx)
                // Same filter chain shape as production: cached body -> response capture -> auth.
                .addFilters(ctx.getBean(CachedBodyFilter.class), ctx.getBean(ResponseCaptureFilter.class),
                        ctx.getBean(AuthFilter.class))
                .build();
    }

    @AfterAll
    static void shutdownContext() {
        if (context != null) {
            context.close();
            context = null;
        }
    }

    // ------------------------------------------------------------------ helpers

    private String nextIp() {
        ipCounter++;
        return "10.77." + ((ipCounter / 200) % 250) + "." + (ipCounter % 200 + 1);
    }

    private static String body(MvcResult result) throws Exception {
        return result.getResponse().getContentAsString(StandardCharsets.UTF_8);
    }

    private static JsonNode json(MvcResult result) throws Exception {
        return Json.mapper().readTree(body(result));
    }

    private static String refreshCookieOf(MvcResult result) {
        String setCookie = result.getResponse().getHeader("Set-Cookie");
        if (setCookie == null) return null;
        int start = setCookie.indexOf(AuthCookies.REFRESH_COOKIE + "=");
        if (start < 0) return null;
        int valueStart = start + AuthCookies.REFRESH_COOKIE.length() + 1;
        int end = setCookie.indexOf(';', valueStart);
        return end < 0 ? setCookie.substring(valueStart) : setCookie.substring(valueStart, end);
    }

    private MvcResult register(String ip, String username, String displayName, String password,
                               Map<String, Object> extra) throws Exception {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("username", username);
        payload.put("displayName", displayName);
        payload.put("password", password);
        if (extra != null) payload.putAll(extra);
        return mvc.perform(post("/api/v1/auth/register")
                        .header("X-Forwarded-For", ip)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(Json.write(payload)))
                .andReturn();
    }

    private MvcResult registerOk(String username, String password) throws Exception {
        MvcResult result = register(nextIp(), username, "测试用户", password, null);
        assertEquals(201, result.getResponse().getStatus(), "register failed: " + body(result));
        return result;
    }

    private String registerOkId(String username, String password) throws Exception {
        return json(registerOk(username, password)).get("user").get("id").asText();
    }

    private MvcResult loginRaw(String ip, String username, String password, String origin) throws Exception {
        MockHttpServletRequestBuilder builder = post("/api/v1/auth/login")
                .header("Host", "localhost")
                .header("X-Forwarded-For", ip)
                .contentType(MediaType.APPLICATION_JSON)
                .content(Json.write(Map.of("username", username, "password", password)));
        if (origin != null) builder.header("Origin", origin);
        return mvc.perform(builder).andReturn();
    }

    private MvcResult loginOk(String ip, String username, String password) throws Exception {
        MvcResult result = loginRaw(ip, username, password, ORIGIN);
        assertEquals(200, result.getResponse().getStatus(), "login failed: " + body(result));
        return result;
    }

    private MvcResult refreshRaw(String cookie, String origin) throws Exception {
        MockHttpServletRequestBuilder builder = post("/api/v1/auth/refresh")
                .header("Host", "localhost")
                .header("X-Forwarded-For", "10.88.0.1");
        if (cookie != null) builder.header("Cookie", AuthCookies.REFRESH_COOKIE + "=" + cookie);
        if (origin != null) builder.header("Origin", origin);
        return mvc.perform(builder).andReturn();
    }

    private MvcResult refreshOk(String cookie) throws Exception {
        MvcResult result = refreshRaw(cookie, ORIGIN);
        assertEquals(200, result.getResponse().getStatus(), "refresh failed: " + body(result));
        return result;
    }

    private MvcResult logoutRaw(String accessToken, String cookie, String origin) throws Exception {
        MockHttpServletRequestBuilder builder = post("/api/v1/auth/logout")
                .header("Host", "localhost")
                .header("X-Forwarded-For", "10.88.0.2");
        if (origin != null) builder.header("Origin", origin);
        if (accessToken != null) builder.header("Authorization", "Bearer " + accessToken);
        if (cookie != null) builder.header("Cookie", AuthCookies.REFRESH_COOKIE + "=" + cookie);
        return mvc.perform(builder).andReturn();
    }

    private MvcResult meRaw(String accessToken) throws Exception {
        MockHttpServletRequestBuilder builder = get("/api/v1/auth/me");
        if (accessToken != null) builder.header("Authorization", "Bearer " + accessToken);
        return mvc.perform(builder).andReturn();
    }

    private MvcResult passwordRaw(String accessToken, String currentPassword, String newPassword, String ip)
            throws Exception {
        return mvc.perform(put("/api/v1/auth/password")
                        .header("Authorization", "Bearer " + accessToken)
                        .header("X-Forwarded-For", ip)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(Json.write(Map.of("currentPassword", currentPassword, "newPassword", newPassword))))
                .andReturn();
    }

    private List<Map<String, Object>> audits(String action, String actorUserId) {
        if (actorUserId == null) {
            return db.list("SELECT * FROM audit_event WHERE action = ? ORDER BY occurred_at, id", action);
        }
        return db.list("SELECT * FROM audit_event WHERE action = ? AND actor_user_id = ? ORDER BY occurred_at, id",
                action, actorUserId);
    }

    private static void assertClearingCookie(MvcResult result) {
        String setCookie = result.getResponse().getHeader("Set-Cookie");
        assertNotNull(setCookie, "expected a clearing Set-Cookie header");
        assertTrue(setCookie.startsWith("icla_refresh=;"), "unexpected clearing cookie: " + setCookie);
        assertTrue(setCookie.contains("Max-Age=0"), "clearing cookie must use Max-Age=0: " + setCookie);
        assertTrue(setCookie.contains("Path=/api/v1/auth"), setCookie);
        assertTrue(setCookie.contains("HttpOnly"), setCookie);
        assertTrue(setCookie.contains("SameSite=Strict"), setCookie);
    }

    private static void assertRefreshCookie(MvcResult result, String rawValue) {
        assertEquals(rawValue, refreshCookieOf(result));
        String setCookie = result.getResponse().getHeader("Set-Cookie");
        assertNotNull(setCookie);
        assertTrue(setCookie.contains("HttpOnly"), setCookie);
        assertTrue(setCookie.contains("SameSite=Strict"), setCookie);
        assertTrue(setCookie.contains("Path=/api/v1/auth"), setCookie);
        assertTrue(setCookie.contains("Max-Age=604800"), setCookie);
        assertTrue(setCookie.contains("icla_refresh="), setCookie);
        assertFalse(setCookie.contains("Domain="), setCookie);
    }

    // ------------------------------------------------------------------ A1 + A2 + A5 happy path

    @Test
    void registerLoginAndMeLifecycle() throws Exception {
        String ip = nextIp();
        String username = "alice_01";
        MvcResult reg = register(ip, username, "爱丽丝", PASSWORD,
                Map.of("role", "ADMIN", "platformRole", "ADMIN", "isAdmin", true));
        assertEquals(201, reg.getResponse().getStatus(), body(reg));
        assertEquals("no-store", reg.getResponse().getHeader("Cache-Control"));
        assertNotNull(reg.getResponse().getHeader("X-Request-Id"));
        assertNull(reg.getResponse().getHeader("Set-Cookie"), "registration must not sign the caller in");

        JsonNode regBody = json(reg);
        JsonNode user = regBody.get("user");
        String userId = user.get("id").asText();
        assertEquals(username, user.get("username").asText());
        assertEquals("爱丽丝", user.get("displayName").asText());
        assertEquals("STUDENT", user.get("platformRole").asText(), "client-supplied role fields must be ignored");
        assertEquals("ACTIVE", user.get("status").asText());
        assertFalse(user.get("mustChangePassword").asBoolean());
        assertTrue(user.get("createdAt").asText().matches("\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}\\.\\d{3}Z"),
                user.get("createdAt").asText());
        assertTrue(user.get("id").asText().matches("[0-9a-f]{8}-[0-9a-f]{4}-7[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}"),
                "id should be a lower-case UUIDv7");
        assertFalse(regBody.has("accessToken"));
        assertFalse(regBody.has("refreshToken"));
        assertFalse(body(reg).contains(PASSWORD));

        Map<String, Object> row = db.one("SELECT * FROM app_user WHERE id = ?", userId);
        assertNotNull(row);
        assertEquals("STUDENT", Db.str(row, "platform_role"));
        assertEquals("alice_01", Db.str(row, "username_normalized"));
        assertEquals(1, Db.integer(row, "auth_version", -1));
        assertEquals(0, Db.integer(row, "must_change_password", -1));
        String hash = Db.str(row, "password_hash");
        assertNotNull(hash);
        assertNotEquals(PASSWORD, hash);
        assertFalse(hash.contains(PASSWORD));
        assertTrue(hash.startsWith("$argon2id$"), "password must be stored as an Argon2id digest: " + hash);

        // Same normalized name in different casing -> 409 USERNAME_UNAVAILABLE (never confirms the account).
        MvcResult duplicate = register(nextIp(), "ALICE_01", "另一个", "OtherPass1x", null);
        assertEquals(409, duplicate.getResponse().getStatus(), body(duplicate));
        assertEquals("USERNAME_UNAVAILABLE", json(duplicate).get("code").asText());
        assertFalse(body(duplicate).contains("ALICE_01"));
        assertFalse(body(duplicate).contains("OtherPass1x"));
        assertEquals(1, db.count("SELECT COUNT(*) FROM app_user WHERE username_normalized = 'alice_01'"));

        // Login normalizes the identifier, does not trim the password.
        MvcResult login = loginRaw(ip, "  aLiCe_01 ", PASSWORD, ORIGIN);
        assertEquals(200, login.getResponse().getStatus(), body(login));
        JsonNode loginBody = json(login);
        String access = loginBody.get("accessToken").asText();
        assertEquals(TOKEN_TYPE, loginBody.get("tokenType").asText());
        assertEquals(900, loginBody.get("expiresIn").asInt());
        assertFalse(loginBody.get("mustChangePassword").asBoolean());
        assertEquals(userId, loginBody.get("user").get("id").asText());
        assertEquals("STUDENT", loginBody.get("user").get("platformRole").asText());
        assertFalse(loginBody.has("refreshToken"));
        assertFalse(body(login).contains(PASSWORD));
        assertFalse(body(login).contains("refreshToken"));
        assertEquals("no-store", login.getResponse().getHeader("Cache-Control"));
        assertTrue(login.getResponse().getHeader("Set-Cookie").startsWith("icla_refresh="));
        String refresh = refreshCookieOf(login);
        assertNotNull(refresh);
        assertClearingCookieIsNotPresent(login);
        assertRefreshCookie(login, refresh);
        assertFalse(login.getResponse().getHeader("Set-Cookie").contains("; Secure"),
                "cookieSecure=false must not add Secure");

        String tokenHash = Json.sha256Hex(refresh);
        assertEquals(0, db.count("SELECT COUNT(*) FROM auth_refresh_token WHERE token_hash = ?", refresh),
                "the raw refresh token must never be persisted");
        assertEquals(1, db.count("SELECT COUNT(*) FROM auth_refresh_token WHERE token_hash = ?", tokenHash));
        Map<String, Object> session = db.one("SELECT * FROM auth_session WHERE user_id = ?", userId);
        assertNotNull(session);
        assertEquals("ACTIVE", Db.str(session, "status"));

        // Access token: RS256 with kid; only sub/sid/av/iat/exp/jti (no role, name or email).
        String[] parts = access.split("\\.");
        assertEquals(3, parts.length, "expected a compact JWS");
        JsonNode header = Json.mapper().readTree(Base64.getUrlDecoder().decode(parts[0]));
        JsonNode claims = Json.mapper().readTree(Base64.getUrlDecoder().decode(parts[1]));
        assertEquals("RS256", header.get("alg").asText());
        assertFalse(header.get("kid").asText().isBlank());
        assertEquals(userId, claims.get("sub").asText());
        assertEquals(Db.str(session, "id"), claims.get("sid").asText());
        assertEquals(1, claims.get("av").asInt());
        assertTrue(claims.has("jti"));
        assertTrue(claims.has("iat"));
        assertTrue(claims.has("exp"));
        assertFalse(claims.has("platformRole"));
        assertFalse(claims.has("username"));
        assertFalse(claims.has("displayName"));
        assertEquals(900, claims.get("exp").asLong() - claims.get("iat").asLong());

        // A5: current account.
        MvcResult me = meRaw(access);
        assertEquals(200, me.getResponse().getStatus(), body(me));
        JsonNode meBody = json(me);
        assertEquals(userId, meBody.get("id").asText());
        assertEquals(username, meBody.get("username").asText());
        assertEquals("STUDENT", meBody.get("platformRole").asText());
        assertFalse(meBody.get("mustChangePassword").asBoolean());
        assertFalse(meBody.has("passwordHash"));
        assertFalse(meBody.has("password"));
        assertFalse(meBody.has("sessions"));
        assertEquals("no-store", me.getResponse().getHeader("Cache-Control"));

        // A5 requires a valid Bearer.
        MvcResult noAuth = meRaw(null);
        assertEquals(401, noAuth.getResponse().getStatus());
        assertEquals("TOKEN_INVALID", json(noAuth).get("code").asText());
        MvcResult tampered = meRaw(access + "x");
        assertEquals(401, tampered.getResponse().getStatus());
        assertEquals("TOKEN_INVALID", json(tampered).get("code").asText());

        // Audit trail: registration + login success, no secrets in metadata.
        List<Map<String, Object>> registered = audits("AUTH_REGISTERED", userId);
        List<Map<String, Object>> succeeded = audits("AUTH_LOGIN_SUCCEEDED", userId);
        assertEquals(1, registered.size());
        assertEquals(1, succeeded.size());
        assertEquals("PLATFORM", Db.str(registered.get(0), "audience"));
        assertEquals("SUCCESS", Db.str(registered.get(0), "result"));
        assertEquals("PLATFORM", Db.str(succeeded.get(0), "audience"));
        assertEquals("STUDENT", Db.str(succeeded.get(0), "actor_role"));
        assertFalse(String.valueOf(registered.get(0).get("metadata_json")).contains(PASSWORD));
        assertFalse(String.valueOf(succeeded.get(0).get("metadata_json")).contains(PASSWORD));
        assertFalse(String.valueOf(succeeded.get(0).get("metadata_json")).contains(access));
        assertFalse(String.valueOf(succeeded.get(0).get("metadata_json")).contains(refresh));
    }

    private static void assertClearingCookieIsNotPresent(MvcResult result) {
        String setCookie = result.getResponse().getHeader("Set-Cookie");
        if (setCookie != null) assertFalse(setCookie.contains("Max-Age=0"), "unexpected clearing cookie: " + setCookie);
    }

    @Test
    void secureCookieFlagFollowsConfiguration() throws Exception {
        boolean previous = props.cookieSecure;
        props.cookieSecure = true;
        try {
            registerOk("secure_user", PASSWORD);
            MvcResult login = loginOk(nextIp(), "secure_user", PASSWORD);
            String setCookie = login.getResponse().getHeader("Set-Cookie");
            assertNotNull(setCookie);
            assertTrue(setCookie.contains("; Secure"), "cookieSecure=true must add Secure: " + setCookie);
            assertTrue(setCookie.contains("HttpOnly"), setCookie);
            assertTrue(setCookie.contains("SameSite=Strict"), setCookie);

            String access = json(login).get("accessToken").asText();
            MvcResult logout = logoutRaw(access, refreshCookieOf(login), ORIGIN);
            assertEquals(204, logout.getResponse().getStatus(), body(logout));
            assertTrue(logout.getResponse().getHeader("Set-Cookie").contains("; Secure"),
                    "the clearing cookie must keep the Secure flag");
        } finally {
            props.cookieSecure = previous;
        }
    }

    // ------------------------------------------------------------------ A2/A3/A4 Origin guard

    @Test
    void originGuardIsEnforcedBeforeCredentialsOrCookies() throws Exception {
        String username = "origin_user";
        String userId = registerOkId(username, PASSWORD);
        String sessionsForUser = "SELECT COUNT(*) FROM auth_session WHERE user_id = ?";

        // Login without Origin (or with a foreign Origin) is 403 before the password is checked.
        MvcResult noOrigin = loginRaw(nextIp(), username, PASSWORD, null);
        assertEquals(403, noOrigin.getResponse().getStatus(), body(noOrigin));
        assertEquals("FORBIDDEN", json(noOrigin).get("code").asText());
        assertNull(noOrigin.getResponse().getHeader("Set-Cookie"));
        MvcResult crossSite = loginRaw(nextIp(), username, PASSWORD, "https://evil.example");
        assertEquals(403, crossSite.getResponse().getStatus(), body(crossSite));
        assertEquals("FORBIDDEN", json(crossSite).get("code").asText());
        assertEquals(0, db.count(sessionsForUser, userId));

        // A wrong password with no Origin still gets 403, proving Origin is checked first.
        MvcResult noOriginWrongPassword = loginRaw(nextIp(), username, "DefinitelyWrong1", null);
        assertEquals(403, noOriginWrongPassword.getResponse().getStatus(), body(noOriginWrongPassword));
        // Even a malformed body must not be parsed before the Origin guard rejects the request.
        MvcResult noOriginMalformed = mvc.perform(post("/api/v1/auth/login")
                        .header("X-Forwarded-For", nextIp())
                        .contentType(MediaType.APPLICATION_JSON).content("{"))
                .andReturn();
        assertEquals(403, noOriginMalformed.getResponse().getStatus(), body(noOriginMalformed));
        assertEquals("FORBIDDEN", json(noOriginMalformed).get("code").asText());

        String ip = nextIp();
        MvcResult login = loginOk(ip, username, PASSWORD);
        String access = json(login).get("accessToken").asText();
        String cookie = refreshCookieOf(login);
        assertEquals(1, db.count(sessionsForUser, userId));

        // A3 without Origin: 403 and the token must not be consumed or rotated.
        MvcResult refreshNoOrigin = refreshRaw(cookie, null);
        assertEquals(403, refreshNoOrigin.getResponse().getStatus(), body(refreshNoOrigin));
        assertEquals("FORBIDDEN", json(refreshNoOrigin).get("code").asText());
        assertNull(refreshNoOrigin.getResponse().getHeader("Set-Cookie"));
        Map<String, Object> tokenRow =
                db.one("SELECT * FROM auth_refresh_token WHERE token_hash = ?", Json.sha256Hex(cookie));
        assertNull(Db.str(tokenRow, "used_at"), "a rejected Origin must not rotate the token");
        assertEquals("ACTIVE", Db.str(db.one("SELECT * FROM auth_session WHERE user_id = ?", userId), "status"));
        // The same cookie still works from the real origin.
        String cookie2 = refreshCookieOf(refreshOk(cookie));

        // A4 without Origin: 403 and nothing is revoked.
        MvcResult logoutNoOrigin = logoutRaw(access, cookie2, null);
        assertEquals(403, logoutNoOrigin.getResponse().getStatus(), body(logoutNoOrigin));
        assertEquals("FORBIDDEN", json(logoutNoOrigin).get("code").asText());
        assertNull(logoutNoOrigin.getResponse().getHeader("Set-Cookie"));
        assertEquals("ACTIVE", Db.str(db.one("SELECT * FROM auth_session WHERE user_id = ?", userId), "status"));
        assertEquals(200, meRaw(access).getResponse().getStatus());
        MvcResult logoutCrossSite = logoutRaw(access, cookie2, "http://evil.example");
        assertEquals(403, logoutCrossSite.getResponse().getStatus());
        assertEquals("ACTIVE", Db.str(db.one("SELECT * FROM auth_session WHERE user_id = ?", userId), "status"));

        // Refresh with a missing or unknown cookie: 401 REFRESH_TOKEN_INVALID and a clearing cookie.
        MvcResult missing = refreshRaw(null, ORIGIN);
        assertEquals(401, missing.getResponse().getStatus(), body(missing));
        assertEquals("REFRESH_TOKEN_INVALID", json(missing).get("code").asText());
        assertClearingCookie(missing);

        MvcResult unknown = refreshRaw("not-a-real-refresh-token", ORIGIN);
        assertEquals(401, unknown.getResponse().getStatus(), body(unknown));
        assertEquals("REFRESH_TOKEN_INVALID", json(unknown).get("code").asText());
        assertClearingCookie(unknown);

        // Logout with no credentials at all is still 204 and clears the cookie.
        MvcResult anonymousLogout = logoutRaw(null, null, ORIGIN);
        assertEquals(204, anonymousLogout.getResponse().getStatus());
        assertEquals("", body(anonymousLogout));
        assertClearingCookie(anonymousLogout);
    }

    // ------------------------------------------------------------------ A3 rotation / grace / replay

    @Test
    void refreshRotationGraceReplayRevokesTheWholeFamily() throws Exception {
        String username = "rotate_user";
        String userId = registerOkId(username, PASSWORD);
        MvcResult login = loginOk(nextIp(), username, PASSWORD);
        String access1 = json(login).get("accessToken").asText();
        String cookie1 = refreshCookieOf(login);
        String sessionId = db.scalar("SELECT id FROM auth_session WHERE user_id = ?", String.class, userId);

        // --- normal rotation ---------------------------------------------------------------
        MvcResult rotated = refreshOk(cookie1);
        JsonNode rotatedBody = json(rotated);
        String access2 = rotatedBody.get("accessToken").asText();
        String cookie2 = refreshCookieOf(rotated);
        assertEquals(TOKEN_TYPE, rotatedBody.get("tokenType").asText());
        assertEquals(900, rotatedBody.get("expiresIn").asInt());
        assertFalse(rotatedBody.has("user"));
        assertNotNull(cookie2);
        assertNotEquals(cookie1, cookie2);
        assertRefreshCookie(rotated, cookie2);
        assertNotEquals(access1, access2);
        assertEquals("no-store", rotated.getResponse().getHeader("Cache-Control"));

        Map<String, Object> oldToken =
                db.one("SELECT * FROM auth_refresh_token WHERE token_hash = ?", Json.sha256Hex(cookie1));
        Map<String, Object> newToken =
                db.one("SELECT * FROM auth_refresh_token WHERE token_hash = ?", Json.sha256Hex(cookie2));
        assertNotNull(Db.str(oldToken, "used_at"));
        assertEquals(Db.str(newToken, "id"), Db.str(oldToken, "replaced_by_id"));
        assertEquals(sessionId, Db.str(oldToken, "session_id"));
        assertNull(Db.str(newToken, "used_at"));
        assertNull(Db.str(newToken, "revoked_at"));
        Map<String, Object> session = db.one("SELECT * FROM auth_session WHERE id = ?", sessionId);
        assertEquals("ACTIVE", Db.str(session, "status"));
        assertNotNull(Db.str(session, "last_refreshed_at"));
        // Rotation must not extend the absolute session lifetime.
        assertEquals(Db.str(oldToken, "expires_at"), Db.str(newToken, "expires_at"));
        assertEquals(Db.str(session, "refresh_expires_at"), Db.str(newToken, "expires_at"));
        // New access token is bound to the same session and current auth_version; old one is
        // still valid until its 15-minute expiry because the session was not revoked.
        assertEquals(sessionId, claimsOf(access2).get("sid").asText());
        assertEquals(200, meRaw(access2).getResponse().getStatus());
        assertEquals(200, meRaw(access1).getResponse().getStatus());

        // --- in-grace replay: 409 REFRESH_RACE, no revocation, no reissue ---------------------
        MvcResult race = refreshRaw(cookie1, ORIGIN);
        assertEquals(409, race.getResponse().getStatus(), body(race));
        JsonNode raceBody = json(race);
        assertEquals("REFRESH_RACE", raceBody.get("code").asText());
        assertTrue(raceBody.get("retryable").asBoolean());
        assertEquals("1", race.getResponse().getHeader("Retry-After"));
        assertNull(race.getResponse().getHeader("Set-Cookie"), "a race must not overwrite the winner's cookie");
        assertEquals("ACTIVE", Db.str(db.one("SELECT * FROM auth_session WHERE id = ?", sessionId), "status"));
        assertNull(Db.str(db.one("SELECT * FROM auth_refresh_token WHERE token_hash = ?", Json.sha256Hex(cookie1)), "revoked_at"),
                "a race must not revoke the old token");
        assertEquals(2, db.count("SELECT COUNT(*) FROM auth_refresh_token WHERE session_id = ?", sessionId),
                "a race must not issue a replacement token");
        // The winner's cookie remains usable: the race changed nothing.
        MvcResult rotatedAgain = refreshOk(cookie2);
        String access3 = json(rotatedAgain).get("accessToken").asText();
        String cookie3 = refreshCookieOf(rotatedAgain);
        assertNotNull(cookie3);
        assertNotEquals(cookie2, cookie3);
        assertEquals(3, db.count("SELECT COUNT(*) FROM auth_refresh_token WHERE session_id = ?", sessionId));

        // --- beyond-grace replay: revoke the whole family, 401 REFRESH_TOKEN_INVALID ---------
        db.update("UPDATE auth_refresh_token SET used_at = ? WHERE token_hash = ?",
                Times.format(Instant.now().minusSeconds(31)), Json.sha256Hex(cookie1));
        MvcResult replay = refreshRaw(cookie1, ORIGIN);
        assertEquals(401, replay.getResponse().getStatus(), body(replay));
        assertEquals("REFRESH_TOKEN_INVALID", json(replay).get("code").asText());
        assertClearingCookie(replay);

        session = db.one("SELECT * FROM auth_session WHERE id = ?", sessionId);
        assertEquals("REVOKED", Db.str(session, "status"));
        assertNotNull(Db.str(session, "revoked_at"));
        assertEquals("REFRESH_REPLAY", Db.str(session, "revoke_reason"));
        assertEquals(3, db.count("SELECT COUNT(*) FROM auth_refresh_token WHERE session_id = ?", sessionId));
        assertEquals(0, db.count("SELECT COUNT(*) FROM auth_refresh_token WHERE session_id = ? AND revoked_at IS NULL",
                sessionId), "every token of the family must be revoked");

        List<Map<String, Object>> revoked = audits("AUTH_SESSION_REVOKED", userId);
        assertEquals(1, revoked.size(), "exactly one AUTH_SESSION_REVOKED audit for the replay");
        assertEquals("PLATFORM", Db.str(revoked.get(0), "audience"));
        assertEquals("SESSION", Db.str(revoked.get(0), "object_type"));
        assertEquals(sessionId, Db.str(revoked.get(0), "object_id"));
        String metadata = String.valueOf(revoked.get(0).get("metadata_json"));
        assertTrue(metadata.contains("REFRESH_REPLAY"), metadata);
        assertFalse(metadata.contains(cookie1), "audit must not contain cookie values");
        assertFalse(metadata.contains(cookie3), "audit must not contain cookie values");

        // Any later use of the family is 401 AUTH_SESSION_REVOKED (not REFRESH_TOKEN_INVALID).
        MvcResult afterReplay = refreshRaw(cookie3, ORIGIN);
        assertEquals(401, afterReplay.getResponse().getStatus(), body(afterReplay));
        assertEquals("AUTH_SESSION_REVOKED", json(afterReplay).get("code").asText());
        assertClearingCookie(afterReplay);
        assertEquals(1, audits("AUTH_SESSION_REVOKED", userId).size(), "no duplicate audit for an already revoked family");
        MvcResult oldAccess = meRaw(access3);
        assertEquals(401, oldAccess.getResponse().getStatus(), body(oldAccess));
        assertEquals("AUTH_SESSION_REVOKED", json(oldAccess).get("code").asText());
        MvcResult oldTokenReplay = refreshRaw(cookie1, ORIGIN);
        assertEquals(401, oldTokenReplay.getResponse().getStatus());
        assertEquals("AUTH_SESSION_REVOKED", json(oldTokenReplay).get("code").asText());
    }

    @Test
    void concurrentRefreshWithSameTokenHasExactlyOneWinner() throws Exception {
        String username = "concurrent_user";
        String userId = registerOkId(username, PASSWORD);
        MvcResult login = loginOk(nextIp(), username, PASSWORD);
        String raw = refreshCookieOf(login);
        assertNotNull(raw);

        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch go = new CountDownLatch(1);
        Callable<AuthService.RefreshOutcome> call = () -> {
            ready.countDown();
            assertTrue(go.await(5, TimeUnit.SECONDS));
            return authService.refresh(raw);
        };
        try {
            Future<AuthService.RefreshOutcome> first = pool.submit(call);
            Future<AuthService.RefreshOutcome> second = pool.submit(call);
            assertTrue(ready.await(5, TimeUnit.SECONDS));
            go.countDown();
            AuthService.RefreshOutcome one = first.get(20, TimeUnit.SECONDS);
            AuthService.RefreshOutcome two = second.get(20, TimeUnit.SECONDS);
            List<AuthService.RefreshOutcome.Kind> kinds = new ArrayList<>(List.of(one.kind(), two.kind()));
            assertEquals(1, kinds.stream().filter(k -> k == AuthService.RefreshOutcome.Kind.SUCCESS).count(),
                    "exactly one concurrent refresh must win: " + kinds);
            assertEquals(1, kinds.stream().filter(k -> k == AuthService.RefreshOutcome.Kind.RACE).count(),
                    "the loser must get REFRESH_RACE inside the grace window: " + kinds);
            String winnerRefresh = one.kind() == AuthService.RefreshOutcome.Kind.SUCCESS
                    ? one.refreshToken() : two.refreshToken();
            assertNotNull(winnerRefresh);
            AuthService.RefreshOutcome next = authService.refresh(winnerRefresh);
            assertEquals(AuthService.RefreshOutcome.Kind.SUCCESS, next.kind(),
                    "the winning token must still be usable; the race must not have revoked the family");
            assertEquals(1, db.count("SELECT COUNT(*) FROM auth_session WHERE user_id = ? AND status = 'ACTIVE'", userId));
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void expiredRefreshTokenIsInvalidAndRevokesTheFamilyDefensively() throws Exception {
        String username = "expired_user";
        String userId = registerOkId(username, PASSWORD);
        MvcResult login = loginOk(nextIp(), username, PASSWORD);
        String access = json(login).get("accessToken").asText();
        String cookie = refreshCookieOf(login);
        String sessionId = db.scalar("SELECT id FROM auth_session WHERE user_id = ?", String.class, userId);

        // Simulate the 7-day absolute expiry: token expiry and session expiry move together.
        String past = Times.format(Instant.now().minusSeconds(5));
        db.update("UPDATE auth_refresh_token SET expires_at = ? WHERE session_id = ?", past, sessionId);
        db.update("UPDATE auth_session SET refresh_expires_at = ? WHERE id = ?", past, sessionId);

        MvcResult expired = refreshRaw(cookie, ORIGIN);
        assertEquals(401, expired.getResponse().getStatus(), body(expired));
        assertEquals("REFRESH_TOKEN_INVALID", json(expired).get("code").asText());
        assertClearingCookie(expired);
        Map<String, Object> session = db.one("SELECT * FROM auth_session WHERE id = ?", sessionId);
        assertEquals("REVOKED", Db.str(session, "status"));
        assertEquals("TOKEN_EXPIRED", Db.str(session, "revoke_reason"));
        assertEquals(0, db.count("SELECT COUNT(*) FROM auth_refresh_token WHERE session_id = ? AND revoked_at IS NULL",
                sessionId));
        List<Map<String, Object>> revoked = audits("AUTH_SESSION_REVOKED", userId);
        assertEquals(1, revoked.size());
        assertTrue(String.valueOf(revoked.get(0).get("metadata_json")).contains("REFRESH_EXPIRED"));

        // The old access token is dead as soon as the family is revoked.
        MvcResult me = meRaw(access);
        assertEquals(401, me.getResponse().getStatus(), body(me));
        assertEquals("AUTH_SESSION_REVOKED", json(me).get("code").asText());
    }

    @Test
    void refreshRejectsAuthVersionMismatchAndDisabledAccount() throws Exception {
        // --- auth_version mismatch: simulate a credential change that did not revoke sessions ---
        String avUser = "av_user";
        String avUserId = registerOkId(avUser, PASSWORD);
        MvcResult avLogin = loginOk(nextIp(), avUser, PASSWORD);
        String avAccess = json(avLogin).get("accessToken").asText();
        String avCookie = refreshCookieOf(avLogin);
        db.update("UPDATE app_user SET auth_version = auth_version + 1 WHERE id = ?", avUserId);

        MvcResult mismatch = refreshRaw(avCookie, ORIGIN);
        assertEquals(401, mismatch.getResponse().getStatus(), body(mismatch));
        assertEquals("AUTH_SESSION_REVOKED", json(mismatch).get("code").asText());
        assertClearingCookie(mismatch);
        Map<String, Object> avSession = db.one("SELECT * FROM auth_session WHERE user_id = ?", avUserId);
        assertEquals("REVOKED", Db.str(avSession, "status"));
        assertEquals("AUTH_VERSION_MISMATCH", Db.str(avSession, "revoke_reason"));
        assertEquals(0, db.count("SELECT COUNT(*) FROM auth_refresh_token WHERE session_id = ? AND revoked_at IS NULL",
                Db.str(avSession, "id")));
        List<Map<String, Object>> avAudits = audits("AUTH_SESSION_REVOKED", avUserId);
        assertEquals(1, avAudits.size());
        assertTrue(String.valueOf(avAudits.get(0).get("metadata_json")).contains("AUTH_VERSION_MISMATCH"));
        // The access token for the old auth_version is rejected on the next request.
        MvcResult avMe = meRaw(avAccess);
        assertEquals(401, avMe.getResponse().getStatus());
        assertEquals("AUTH_SESSION_REVOKED", json(avMe).get("code").asText());

        // --- disabled account -----------------------------------------------------------------
        String disabledUser = "disabled_user";
        String disabledId = registerOkId(disabledUser, PASSWORD);
        MvcResult disabledLogin = loginOk(nextIp(), disabledUser, PASSWORD);
        String disabledAccess = json(disabledLogin).get("accessToken").asText();
        String disabledCookie = refreshCookieOf(disabledLogin);
        db.update("UPDATE app_user SET status = 'DISABLED' WHERE id = ?", disabledId);

        MvcResult disabledRefresh = refreshRaw(disabledCookie, ORIGIN);
        assertEquals(401, disabledRefresh.getResponse().getStatus(), body(disabledRefresh));
        assertEquals("AUTH_SESSION_REVOKED", json(disabledRefresh).get("code").asText());
        assertClearingCookie(disabledRefresh);
        Map<String, Object> disabledSession = db.one("SELECT * FROM auth_session WHERE user_id = ?", disabledId);
        assertEquals("REVOKED", Db.str(disabledSession, "status"));
        assertEquals("ACCOUNT_DISABLED", Db.str(disabledSession, "revoke_reason"));
        List<Map<String, Object>> disabledAudits = audits("AUTH_SESSION_REVOKED", disabledId);
        assertEquals(1, disabledAudits.size());
        assertTrue(String.valueOf(disabledAudits.get(0).get("metadata_json")).contains("ACCOUNT_DISABLED"));
        MvcResult disabledMe = meRaw(disabledAccess);
        assertEquals(401, disabledMe.getResponse().getStatus());
        assertEquals("AUTH_SESSION_REVOKED", json(disabledMe).get("code").asText());
    }

    // ------------------------------------------------------------------ A2 failure handling

    @Test
    void loginFailuresAreUniformAndRateLimitedPerAccountAndIp() throws Exception {
        int failuresBefore = (int) db.count("SELECT COUNT(*) FROM audit_event WHERE action = 'AUTH_LOGIN_FAILED'");
        String bob = "bob_login";
        String bobId = registerOkId(bob, "BobPass123");
        String fixedIp = "10.90.0.1";
        String ghost = "ghost_user";

        // Five failures for a non-existent account: identical 401s with no enumeration hints.
        String firstMessage = null;
        for (int i = 0; i < 5; i++) {
            MvcResult r = loginRaw(fixedIp, i % 2 == 0 ? ghost : "Ghost_User", "WrongPass1", ORIGIN);
            assertEquals(401, r.getResponse().getStatus(), body(r));
            JsonNode err = json(r);
            assertEquals("AUTH_INVALID_CREDENTIALS", err.get("code").asText());
            assertTrue(err.get("details").isNull(), "must not include remaining attempts or lock details");
            assertFalse(err.get("retryable").asBoolean());
            if (firstMessage == null) firstMessage = err.get("message").asText();
            assertEquals(firstMessage, err.get("message").asText());
            assertFalse(body(r).contains("ghost"), "must not echo the submitted username");
            assertFalse(body(r).contains("WrongPass1"), "must not echo the submitted password");
        }
        // Sixth attempt is 429 even with the (unknown) account key exhausted; Retry-After is set.
        MvcResult accountLimited = loginRaw(fixedIp, ghost, "WrongPass1", ORIGIN);
        assertEquals(429, accountLimited.getResponse().getStatus(), body(accountLimited));
        assertEquals("RATE_LIMITED", json(accountLimited).get("code").asText());
        assertTrue(json(accountLimited).get("retryable").asBoolean());
        int retryAfter = Integer.parseInt(accountLimited.getResponse().getHeader("Retry-After"));
        assertTrue(retryAfter >= 1 && retryAfter <= 900, "Retry-After out of range: " + retryAfter);

        // A different account on the same IP is not blocked by ghost's account bucket.
        String bobIp = fixedIp;
        MvcResult bobLogin = loginOk(bobIp, bob, "BobPass123");
        assertEquals(bobId, json(bobLogin).get("user").get("id").asText());

        // Five wrong passwords for bob from that IP -> 401; the sixth attempt (correct password) -> 429.
        for (int i = 0; i < 5; i++) {
            MvcResult r = loginRaw(bobIp, bob, "WrongBobPass1", ORIGIN);
            assertEquals(401, r.getResponse().getStatus(), body(r));
            assertEquals("AUTH_INVALID_CREDENTIALS", json(r).get("code").asText());
        }
        MvcResult bobLimited = loginRaw(bobIp, bob, "BobPass123", ORIGIN);
        assertEquals(429, bobLimited.getResponse().getStatus(), "correct password must still be rate limited");
        assertEquals("RATE_LIMITED", json(bobLimited).get("code").asText());
        assertNotNull(bobLimited.getResponse().getHeader("Retry-After"));

        // A successful login clears only its own (IP, username) failure bucket.
        String carol = "carol_login";
        registerOkId(carol, "CarolPass123");
        String carolIp = nextIp();
        for (int i = 0; i < 4; i++) {
            assertEquals(401, loginRaw(carolIp, carol, "WrongCarol1", ORIGIN).getResponse().getStatus());
        }
        assertEquals(200, loginRaw(carolIp, carol, "CarolPass123", ORIGIN).getResponse().getStatus());
        for (int i = 0; i < 4; i++) {
            assertEquals(401, loginRaw(carolIp, carol, "WrongCarol1", ORIGIN).getResponse().getStatus(),
                    "the failure bucket must have been cleared by the successful login");
        }
        assertEquals(200, loginRaw(carolIp, carol, "CarolPass123", ORIGIN).getResponse().getStatus());

        // Disabled accounts use the same 401 code and message as unknown/wrong-password accounts.
        String dave = "dave_disabled";
        String daveId = registerOkId(dave, "DavePass123");
        db.update("UPDATE app_user SET status = 'DISABLED' WHERE id = ?", daveId);
        MvcResult daveLogin = loginRaw(nextIp(), dave, "DavePass123", ORIGIN);
        assertEquals(401, daveLogin.getResponse().getStatus(), body(daveLogin));
        JsonNode daveErr = json(daveLogin);
        assertEquals("AUTH_INVALID_CREDENTIALS", daveErr.get("code").asText());
        assertEquals(firstMessage, daveErr.get("message").asText());

        // Failure audit: HMAC-only identifier, category only, no raw username/password.
        List<Map<String, Object>> allFailed = audits("AUTH_LOGIN_FAILED", null);
        assertEquals(failuresBefore + 5 + 5 + 4 + 4 + 1, allFailed.size(),
                "each 401 failure writes exactly one AUTH_LOGIN_FAILED");
        List<Map<String, Object>> failed = allFailed.subList(failuresBefore, allFailed.size());
        for (Map<String, Object> row : failed) {
            assertEquals("PLATFORM", Db.str(row, "audience"));
            assertEquals("FAILED", Db.str(row, "result"));
            assertEquals("AUTH_INVALID_CREDENTIALS", Db.str(row, "error_category"));
            assertNull(Db.str(row, "actor_user_id"));
            String meta = String.valueOf(row.get("metadata_json"));
            assertTrue(meta.contains("usernameHmac"), meta);
            for (String secret : List.of(ghost, "Ghost_User", bob, carol, dave, "WrongPass1", "WrongBobPass1",
                    "WrongCarol1", "BobPass123", "CarolPass123", "DavePass123")) {
                assertFalse(meta.contains(secret), "failure audit leaks " + secret + ": " + meta);
            }
        }
        boolean sawDisabledReason = failed.stream()
                .anyMatch(r -> String.valueOf(r.get("metadata_json")).contains("ACCOUNT_DISABLED"));
        assertTrue(sawDisabledReason, "disabled-account failure should be categorised in admin-only metadata");
        assertTrue(failed.stream().noneMatch(r -> String.valueOf(r.get("metadata_json")).contains("ACCOUNT_DISABLED")
                && Db.str(r, "actor_user_id") != null));

        // The IP-only bucket is checked too: exhaust LOGIN_IP for a fresh address directly.
        String ipOnly = "203.0.113.77";
        for (int i = 0; i < 30; i++) rateLimiter.record("LOGIN_IP", ipOnly, 900);
        int activeBefore = (int) db.count("SELECT COUNT(*) FROM auth_session WHERE user_id = ? AND status = 'ACTIVE'", bobId);
        MvcResult ipLimited = loginRaw(ipOnly, bob, "BobPass123", ORIGIN);
        assertEquals(429, ipLimited.getResponse().getStatus(), "30 failed logins from one IP must block even valid credentials");
        assertEquals("RATE_LIMITED", json(ipLimited).get("code").asText());
        assertNotNull(ipLimited.getResponse().getHeader("Retry-After"));
        assertEquals(activeBefore, db.count("SELECT COUNT(*) FROM auth_session WHERE user_id = ? AND status = 'ACTIVE'", bobId),
                "the IP rate-limit rejection must not create a session");
    }

    // ------------------------------------------------------------------ A4 logout

    @Test
    void logoutRevokesOnlyTheCurrentSessionAndIsIdempotent() throws Exception {
        String username = "logout_user";
        String userId = registerOkId(username, PASSWORD);
        MvcResult loginA = loginOk(nextIp(), username, PASSWORD);
        MvcResult loginB = loginOk(nextIp(), username, PASSWORD);
        String accessA = json(loginA).get("accessToken").asText();
        String accessB = json(loginB).get("accessToken").asText();
        String cookieA = refreshCookieOf(loginA);
        String cookieB = refreshCookieOf(loginB);
        assertEquals(2, db.count("SELECT COUNT(*) FROM auth_session WHERE user_id = ? AND status = 'ACTIVE'", userId));
        assertEquals(2, db.count("SELECT COUNT(*) FROM auth_refresh_token WHERE revoked_at IS NULL "
                + "AND session_id IN (SELECT id FROM auth_session WHERE user_id = ?)", userId));

        // Logout with the valid Bearer + cookie: only session A is revoked.
        MvcResult logout = logoutRaw(accessA, cookieA, ORIGIN);
        assertEquals(204, logout.getResponse().getStatus(), body(logout));
        assertEquals("", body(logout));
        assertClearingCookie(logout);
        Map<String, Object> sessionA = db.one("SELECT * FROM auth_session WHERE user_id = ? AND id = ("
                + "SELECT session_id FROM auth_refresh_token WHERE token_hash = ?)", userId, Json.sha256Hex(cookieA));
        assertEquals("REVOKED", Db.str(sessionA, "status"));
        assertEquals("LOGOUT", Db.str(sessionA, "revoke_reason"));
        assertEquals(0, db.count("SELECT COUNT(*) FROM auth_refresh_token WHERE session_id = ? AND revoked_at IS NULL",
                Db.str(sessionA, "id")));
        // A's access token and refresh cookie are dead; B is untouched.
        assertEquals(401, meRaw(accessA).getResponse().getStatus());
        assertEquals("AUTH_SESSION_REVOKED", json(meRaw(accessA)).get("code").asText());
        MvcResult refreshA = refreshRaw(cookieA, ORIGIN);
        assertEquals(401, refreshA.getResponse().getStatus());
        assertEquals("AUTH_SESSION_REVOKED", json(refreshA).get("code").asText());
        assertClearingCookie(refreshA);
        assertEquals(200, meRaw(accessB).getResponse().getStatus());
        String cookieB2 = refreshCookieOf(refreshOk(cookieB));
        assertEquals(1, db.count("SELECT COUNT(*) FROM auth_session WHERE user_id = ? AND status = 'ACTIVE'", userId));

        List<Map<String, Object>> logoutAudits = audits("AUTH_LOGOUT", userId);
        assertEquals(1, logoutAudits.size());
        assertEquals("PLATFORM", Db.str(logoutAudits.get(0), "audience"));
        assertEquals("SESSION", Db.str(logoutAudits.get(0), "object_type"));
        assertEquals(Db.str(sessionA, "id"), Db.str(logoutAudits.get(0), "object_id"));
        String logoutMeta = String.valueOf(logoutAudits.get(0).get("metadata_json"));
        assertFalse(logoutMeta.contains(cookieA), "logout audit must not record cookies");
        assertFalse(logoutMeta.contains(accessA), "logout audit must not record access tokens");

        // Repeating logout with the now-invalid Bearer and the revoked cookie is idempotent: 204,
        // clearing cookie, and no duplicate audit (nothing transitions).
        MvcResult repeat = logoutRaw(accessA, cookieA, ORIGIN);
        assertEquals(204, repeat.getResponse().getStatus(), body(repeat));
        assertClearingCookie(repeat);
        assertEquals(1, audits("AUTH_LOGOUT", userId).size());

        // Logout by refresh cookie only (no Bearer): session B is located by token digest.
        MvcResult cookieLogout = logoutRaw(null, cookieB2, ORIGIN);
        assertEquals(204, cookieLogout.getResponse().getStatus(), body(cookieLogout));
        assertClearingCookie(cookieLogout);
        assertEquals(0, db.count("SELECT COUNT(*) FROM auth_session WHERE user_id = ? AND status = 'ACTIVE'", userId));
        assertEquals(401, meRaw(accessB).getResponse().getStatus());
        assertEquals("AUTH_SESSION_REVOKED", json(meRaw(accessB)).get("code").asText());
        assertEquals(2, audits("AUTH_LOGOUT", userId).size());
        for (Map<String, Object> row : audits("AUTH_LOGOUT", userId)) {
            assertFalse(String.valueOf(row.get("metadata_json")).contains(cookieB));
            assertFalse(String.valueOf(row.get("metadata_json")).contains(cookieB2));
            assertFalse(String.valueOf(row.get("metadata_json")).contains(accessB));
        }
    }

    // ------------------------------------------------------------------ A6 password change

    @Test
    void passwordChangeEnforcesPolicyRevokesAllSessionsAndRotatesCredentials() throws Exception {
        String username = "eve_pass";
        String userId = registerOkId(username, PASSWORD);
        MvcResult login = loginOk(nextIp(), username, PASSWORD);
        String access = json(login).get("accessToken").asText();
        String cookie = refreshCookieOf(login);
        String ip = nextIp();
        String oldHash = Db.str(db.one("SELECT * FROM app_user WHERE id = ?", userId), "password_hash");

        // Wrong current password: 422 CURRENT_PASSWORD_INCORRECT; nothing changes.
        MvcResult wrongCurrent = passwordRaw(access, "DefinitelyWrong1", "BrandNewPass1", ip);
        assertEquals(422, wrongCurrent.getResponse().getStatus(), body(wrongCurrent));
        assertEquals("CURRENT_PASSWORD_INCORRECT", json(wrongCurrent).get("code").asText());
        assertEquals(200, meRaw(access).getResponse().getStatus());

        // Policy failures: no letter, no digit, too short, control character, identical to current.
        for (String weak : List.of("abcdefgh", "12345678", "Ab1", "Abcdef1\t2")) {
            MvcResult r = passwordRaw(access, PASSWORD, weak, ip);
            assertEquals(422, r.getResponse().getStatus(), "weak password accepted: " + weak + " -> " + body(r));
            assertEquals("PASSWORD_POLICY_VIOLATION", json(r).get("code").asText());
        }
        MvcResult same = passwordRaw(access, PASSWORD, PASSWORD, ip);
        assertEquals(422, same.getResponse().getStatus(), body(same));
        assertEquals("PASSWORD_POLICY_VIOLATION", json(same).get("code").asText());
        // The account is untouched by every failed attempt.
        Map<String, Object> unchanged = db.one("SELECT * FROM app_user WHERE id = ?", userId);
        assertEquals(oldHash, Db.str(unchanged, "password_hash"));
        assertEquals(1, Db.integer(unchanged, "auth_version", -1));
        assertEquals("ACTIVE", Db.str(db.one("SELECT * FROM auth_session WHERE user_id = ?", userId), "status"));

        // Successful change.
        String newPassword = "BrandNewPass1";
        MvcResult changed = passwordRaw(access, PASSWORD, newPassword, ip);
        assertEquals(204, changed.getResponse().getStatus(), body(changed));
        assertEquals("", body(changed));
        assertClearingCookie(changed);
        assertNull(changed.getResponse().getHeader("Location"));

        Map<String, Object> user = db.one("SELECT * FROM app_user WHERE id = ?", userId);
        int version = Db.integer(user, "auth_version", -1);
        assertEquals(2, version);
        assertEquals(0, Db.integer(user, "must_change_password", -1));
        String newHash = Db.str(user, "password_hash");
        assertNotEquals(oldHash, newHash);
        assertTrue(newHash.startsWith("$argon2id$"));
        assertFalse(newHash.contains(newPassword));

        assertEquals(0, db.count("SELECT COUNT(*) FROM auth_session WHERE user_id = ? AND status = 'ACTIVE'", userId));
        assertEquals(1, db.count("SELECT COUNT(*) FROM auth_session WHERE user_id = ? AND status = 'REVOKED' "
                + "AND revoke_reason = 'PASSWORD_CHANGED'", userId));
        assertEquals(0, db.count("SELECT COUNT(*) FROM auth_refresh_token WHERE revoked_at IS NULL "
                + "AND session_id IN (SELECT id FROM auth_session WHERE user_id = ?)", userId));

        // The old access token is immediately rejected (session revoked + auth_version moved).
        MvcResult oldAccess = meRaw(access);
        assertEquals(401, oldAccess.getResponse().getStatus(), body(oldAccess));
        assertEquals("AUTH_SESSION_REVOKED", json(oldAccess).get("code").asText());
        MvcResult oldRefresh = refreshRaw(cookie, ORIGIN);
        assertEquals(401, oldRefresh.getResponse().getStatus(), body(oldRefresh));
        assertEquals("AUTH_SESSION_REVOKED", json(oldRefresh).get("code").asText());
        assertClearingCookie(oldRefresh);

        // Old password no longer works; the new one does, and mustChangePassword is false.
        MvcResult oldLogin = loginRaw(nextIp(), username, PASSWORD, ORIGIN);
        assertEquals(401, oldLogin.getResponse().getStatus());
        assertEquals("AUTH_INVALID_CREDENTIALS", json(oldLogin).get("code").asText());
        MvcResult newLogin = loginOk(nextIp(), username, newPassword);
        assertFalse(json(newLogin).get("mustChangePassword").asBoolean());
        assertFalse(json(newLogin).get("user").get("mustChangePassword").asBoolean());
        assertEquals(2, claimsOf(json(newLogin).get("accessToken").asText()).get("av").asInt());

        // Audit both events; never the passwords/hashes.
        List<Map<String, Object>> pwAudits = audits("AUTH_PASSWORD_CHANGED", userId);
        List<Map<String, Object>> revokedAudits = audits("AUTH_SESSION_REVOKED", userId);
        assertEquals(1, pwAudits.size());
        assertEquals(1, revokedAudits.size());
        assertEquals("PLATFORM", Db.str(pwAudits.get(0), "audience"));
        assertEquals("USER", Db.str(pwAudits.get(0), "object_type"));
        assertEquals(userId, Db.str(pwAudits.get(0), "object_id"));
        assertTrue(String.valueOf(pwAudits.get(0).get("metadata_json")).contains("PASSWORD_CHANGED"));
        assertTrue(String.valueOf(revokedAudits.get(0).get("metadata_json")).contains("PASSWORD_CHANGED"));
        for (Map<String, Object> row : List.of(pwAudits.get(0), revokedAudits.get(0))) {
            String all = row.toString();
            assertFalse(all.contains(PASSWORD), "audit leaks old password");
            assertFalse(all.contains(newPassword), "audit leaks new password");
            assertFalse(all.contains(oldHash), "audit leaks password hash");
            assertFalse(all.contains(newHash), "audit leaks password hash");
        }
    }

    @Test
    void passwordChangeFailuresShareTheLoginFailureBucket() throws Exception {
        String username = "grace_a6";
        registerOkId(username, PASSWORD);
        String loginIp = nextIp();
        MvcResult login = loginOk(loginIp, username, PASSWORD);
        String access = json(login).get("accessToken").asText();

        for (int i = 0; i < 5; i++) {
            MvcResult r = passwordRaw(access, "WrongCurrent1", "NewPass1234", loginIp);
            assertEquals(422, r.getResponse().getStatus(), body(r));
            assertEquals("CURRENT_PASSWORD_INCORRECT", json(r).get("code").asText());
        }
        // The sixth attempt is blocked before the current password is even checked.
        MvcResult limited = passwordRaw(access, PASSWORD, "NewPass1234", loginIp);
        assertEquals(429, limited.getResponse().getStatus(), body(limited));
        assertEquals("RATE_LIMITED", json(limited).get("code").asText());
        assertNotNull(limited.getResponse().getHeader("Retry-After"));
        // The same bucket blocks login for that (IP, username) even with the correct password.
        MvcResult limitedLogin = loginRaw(loginIp, username, PASSWORD, ORIGIN);
        assertEquals(429, limitedLogin.getResponse().getStatus(), body(limitedLogin));
        assertEquals("RATE_LIMITED", json(limitedLogin).get("code").asText());
        // Nothing changed.
        assertEquals(1, Db.integer(db.one("SELECT * FROM app_user WHERE id = ?",
                db.scalar("SELECT id FROM app_user WHERE username_normalized = ?", String.class, username)), "auth_version", -1));
    }

    @Test
    void mustChangePasswordUserIsRestrictedUntilPasswordIsChanged() throws Exception {
        String username = "frank_mcp";
        String userId = registerOkId(username, PASSWORD);
        db.update("UPDATE app_user SET must_change_password = 1 WHERE id = ?", userId);

        MvcResult login = loginOk(nextIp(), username, PASSWORD);
        JsonNode loginBody = json(login);
        assertTrue(loginBody.get("mustChangePassword").asBoolean());
        assertTrue(loginBody.get("user").get("mustChangePassword").asBoolean());
        String access = loginBody.get("accessToken").asText();
        String cookie = refreshCookieOf(login);

        // Whitelisted: me, refresh, password, logout. Anything else -> 403 PASSWORD_CHANGE_REQUIRED.
        assertEquals(200, meRaw(access).getResponse().getStatus());
        MvcResult blocked = mvc.perform(get("/api/v1/courses").header("Authorization", "Bearer " + access)).andReturn();
        assertEquals(403, blocked.getResponse().getStatus(), body(blocked));
        assertEquals("PASSWORD_CHANGE_REQUIRED", json(blocked).get("code").asText());
        MvcResult refreshed = refreshOk(cookie);
        String access2 = json(refreshed).get("accessToken").asText();
        String cookie2 = refreshCookieOf(refreshed);

        // Forced change does not re-check the old token afterwards: all sessions are revoked.
        MvcResult changed = passwordRaw(access2, PASSWORD, "ForcedNewPass1", nextIp());
        assertEquals(204, changed.getResponse().getStatus(), body(changed));
        assertClearingCookie(changed);
        assertEquals(401, meRaw(access2).getResponse().getStatus());
        assertEquals(401, refreshRaw(cookie2, ORIGIN).getResponse().getStatus());

        MvcResult newLogin = loginOk(nextIp(), username, "ForcedNewPass1");
        assertFalse(json(newLogin).get("mustChangePassword").asBoolean());
        assertFalse(json(newLogin).get("user").get("mustChangePassword").asBoolean());
        MvcResult newMe = meRaw(json(newLogin).get("accessToken").asText());
        assertEquals(200, newMe.getResponse().getStatus());
        assertFalse(json(newMe).get("mustChangePassword").asBoolean());
    }

    // ------------------------------------------------------------------ A1 validation / rate limit

    @Test
    void registerValidationLimitsAndMalformedBodies() throws Exception {
        // Username rules: 4-32 [A-Za-z0-9_.-].
        assertEquals("TOO_SHORT", fieldError(register(nextIp(), "ab", "名称", PASSWORD, null), "username"));
        assertEquals("TOO_LONG", fieldError(register(nextIp(), "a".repeat(33), "名称", PASSWORD, null), "username"));
        assertEquals("INVALID", fieldError(register(nextIp(), "bad name", "名称", PASSWORD, null), "username"));
        assertEquals("INVALID", fieldError(register(nextIp(), "用户名称", "名称", PASSWORD, null), "username"));
        assertEquals("NOT_ALLOWED", fieldError(register(nextIp(), "bad\tname", "名称", PASSWORD, null), "username"));
        assertEquals("REQUIRED", fieldError(register(nextIp(), "   ", "名称", PASSWORD, null), "username"));

        // displayName: 1-30 code points, trimmed, no control characters.
        assertEquals("TOO_LONG", fieldError(register(nextIp(), "valid_name_1", "名".repeat(31), PASSWORD, null), "displayName"));
        assertEquals("REQUIRED", fieldError(register(nextIp(), "valid_name_2", "   ", PASSWORD, null), "displayName"));
        assertEquals("NOT_ALLOWED", fieldError(register(nextIp(), "valid_name_3", "bad\u0001name", PASSWORD, null), "displayName"));
        assertEquals("NOT_ALLOWED", fieldError(register(nextIp(), "valid_name_4", "bad\tname", PASSWORD, null), "displayName"));

        // Password rules: 8-64 code points with at least one letter and one digit.
        MvcResult shortPw = register(nextIp(), "valid_name_5", "名称", "Ab1", null);
        assertEquals(422, shortPw.getResponse().getStatus(), body(shortPw));
        assertEquals("PASSWORD_POLICY_VIOLATION", json(shortPw).get("code").asText());
        MvcResult noDigit = register(nextIp(), "valid_name_6", "名称", "abcdefgh", null);
        assertEquals("PASSWORD_POLICY_VIOLATION", json(noDigit).get("code").asText());
        MvcResult noLetter = register(nextIp(), "valid_name_7", "名称", "12345678", null);
        assertEquals("PASSWORD_POLICY_VIOLATION", json(noLetter).get("code").asText());
        MvcResult tooLongPw = register(nextIp(), "valid_name_8", "名称", "A1" + "x".repeat(63), null);
        assertEquals("PASSWORD_POLICY_VIOLATION", json(tooLongPw).get("code").asText());
        MvcResult controlPw = register(nextIp(), "valid_name_9", "名称", "Abcdef1\t2", null);
        assertEquals("PASSWORD_POLICY_VIOLATION", json(controlPw).get("code").asText());
        MvcResult missingPw = mvc.perform(post("/api/v1/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("X-Forwarded-For", nextIp())
                        .content("{\"username\":\"valid_name_10\",\"displayName\":\"名称\"}"))
                .andReturn();
        assertEquals(422, missingPw.getResponse().getStatus(), body(missingPw));
        assertEquals("VALIDATION_FAILED", json(missingPw).get("code").asText());
        assertEquals("password", json(missingPw).get("details").get("fields").get(0).get("field").asText());

        // A trailing-space display name is trimmed rather than rejected.
        MvcResult trimmed = register(nextIp(), "trim_name_1", "  小明  ", PASSWORD, null);
        assertEquals(201, trimmed.getResponse().getStatus(), body(trimmed));
        assertEquals("小明", json(trimmed).get("user").get("displayName").asText());

        // None of the invalid requests created an account.
        assertEquals(0, db.count("SELECT COUNT(*) FROM app_user WHERE username_normalized IN "
                + "('ab','bad name','用户名称','valid_name_1','valid_name_2','valid_name_3','valid_name_4',"
                + "'valid_name_5','valid_name_6','valid_name_7','valid_name_8','valid_name_9','valid_name_10')"));

        // Malformed bodies / wrong Content-Type / duplicate keys / non-object roots -> 400 BAD_REQUEST.
        MvcResult malformed = mvc.perform(post("/api/v1/auth/register")
                        .contentType(MediaType.APPLICATION_JSON).header("X-Forwarded-For", nextIp())
                        .content("{\"username\":"))
                .andReturn();
        assertEquals(400, malformed.getResponse().getStatus(), body(malformed));
        assertEquals("BAD_REQUEST", json(malformed).get("code").asText());
        MvcResult notJson = mvc.perform(post("/api/v1/auth/register")
                        .contentType(MediaType.TEXT_PLAIN).header("X-Forwarded-For", nextIp())
                        .content("{\"username\":\"x\"}"))
                .andReturn();
        assertEquals(400, notJson.getResponse().getStatus(), body(notJson));
        assertEquals("BAD_REQUEST", json(notJson).get("code").asText());
        MvcResult arrayRoot = mvc.perform(post("/api/v1/auth/register")
                        .contentType(MediaType.APPLICATION_JSON).header("X-Forwarded-For", nextIp())
                        .content("[]"))
                .andReturn();
        assertEquals(400, arrayRoot.getResponse().getStatus(), body(arrayRoot));
        MvcResult duplicateKeys = mvc.perform(post("/api/v1/auth/register")
                        .contentType(MediaType.APPLICATION_JSON).header("X-Forwarded-For", nextIp())
                        .content("{\"username\":\"dup_key_1\",\"username\":\"dup_key_2\","
                                + "\"displayName\":\"名称\",\"password\":\"" + PASSWORD + "\"}"))
                .andReturn();
        assertEquals(400, duplicateKeys.getResponse().getStatus(), body(duplicateKeys));
        assertEquals(0, db.count("SELECT COUNT(*) FROM app_user WHERE username_normalized IN ('dup_key_1','dup_key_2')"));

        // Registration limit: five successful registrations from one IP, then 429 with Retry-After.
        String limitedIp = "198.51.100.10";
        for (int i = 1; i <= 5; i++) {
            MvcResult r = register(limitedIp, "rl_user_" + i, "限流用户" + i, PASSWORD, null);
            assertEquals(201, r.getResponse().getStatus(), "registration " + i + " failed: " + body(r));
        }
        MvcResult sixth = register(limitedIp, "rl_user_6", "限流用户6", PASSWORD, null);
        assertEquals(429, sixth.getResponse().getStatus(), body(sixth));
        assertEquals("RATE_LIMITED", json(sixth).get("code").asText());
        assertTrue(json(sixth).get("retryable").asBoolean());
        int retryAfter = Integer.parseInt(sixth.getResponse().getHeader("Retry-After"));
        assertTrue(retryAfter >= 1 && retryAfter <= 3600, "Retry-After out of range: " + retryAfter);
        assertEquals(0, db.count("SELECT COUNT(*) FROM app_user WHERE username_normalized = 'rl_user_6'"));
        assertEquals(5, db.count("SELECT COUNT(*) FROM app_user WHERE username_normalized LIKE 'rl_user_%'"));
        // The quota is per IP: a different IP can still register.
        assertEquals(201, register("198.51.100.11", "rl_other", "其他用户", PASSWORD, null).getResponse().getStatus());
    }

    private static String fieldError(MvcResult result, String field) throws Exception {
        assertEquals(422, result.getResponse().getStatus(), body(result));
        JsonNode body = json(result);
        assertEquals("VALIDATION_FAILED", body.get("code").asText(), body(result));
        JsonNode fields = body.get("details").get("fields");
        for (JsonNode issue : fields) {
            if (field.equals(issue.get("field").asText())) return issue.get("code").asText();
        }
        fail("no field issue for " + field + ": " + body);
        return null;
    }

    private static JsonNode claimsOf(String accessToken) throws Exception {
        String[] parts = accessToken.split("\\.");
        assertEquals(3, parts.length);
        return Json.mapper().readTree(Base64.getUrlDecoder().decode(parts[1]));
    }
}
