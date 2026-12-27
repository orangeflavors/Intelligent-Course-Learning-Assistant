package cn.icla.security;

import cn.icla.common.ApiException;
import cn.icla.common.Ids;
import cn.icla.common.Json;
import cn.icla.config.IclaProperties;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.ExpiredJwtException;
import io.jsonwebtoken.JwtException;
import io.jsonwebtoken.Jws;
import io.jsonwebtoken.Jwts;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;
import java.time.Instant;
import java.util.Base64;
import java.util.Date;

/**
 * RS256 access tokens. Claims: iss, aud, sub (userId), sid (auth_session), av (auth_version),
 * iat, exp, jti. No role/name/email or course identity is embedded in the token.
 */
@Service
public class JwtService {
    private final IclaProperties props;
    private final PrivateKey privateKey;
    private final PublicKey publicKey;
    private final String kid;

    public JwtService(IclaProperties props) {
        this.props = props;
        KeyPair pair = loadOrCreateKeyPair();
        this.privateKey = pair.getPrivate();
        this.publicKey = pair.getPublic();
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(publicKey.getEncoded());
            this.kid = Base64.getUrlEncoder().withoutPadding()
                    .encodeToString(java.util.Arrays.copyOf(digest, 10));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    private KeyPair loadOrCreateKeyPair() {
        try {
            Path dir = Path.of(props.dataDir, "keys").toAbsolutePath().normalize();
            Path priv = dir.resolve("icla-jwt-private.pem");
            Path pub = dir.resolve("icla-jwt-public.pem");
            KeyFactory kf = KeyFactory.getInstance("RSA");
            if (Files.exists(priv) && Files.exists(pub)) {
                byte[] pri = pemBody(Files.readString(priv, StandardCharsets.UTF_8));
                byte[] pubBytes = pemBody(Files.readString(pub, StandardCharsets.UTF_8));
                return new KeyPair(kf.generatePublic(new X509EncodedKeySpec(pubBytes)),
                        kf.generatePrivate(new PKCS8EncodedKeySpec(pri)));
            }
            Files.createDirectories(dir);
            KeyPairGenerator gen = KeyPairGenerator.getInstance("RSA");
            gen.initialize(2048);
            KeyPair pair = gen.generateKeyPair();
            Files.writeString(priv, pem("PRIVATE KEY", pair.getPrivate().getEncoded()), StandardCharsets.UTF_8);
            Files.writeString(pub, pem("PUBLIC KEY", pair.getPublic().getEncoded()), StandardCharsets.UTF_8);
            return pair;
        } catch (IOException | java.security.GeneralSecurityException e) {
            throw new IllegalStateException("Unable to initialise JWT signing keys", e);
        }
    }

    private static String pem(String type, byte[] der) {
        return "-----BEGIN " + type + "-----\n"
                + Base64.getMimeEncoder(64, "\n".getBytes(StandardCharsets.US_ASCII)).encodeToString(der)
                + "\n-----END " + type + "-----\n";
    }

    private static byte[] pemBody(String pem) {
        String clean = pem.replaceAll("-----[A-Z ]+-----", "").replaceAll("\\s", "");
        return Base64.getDecoder().decode(clean);
    }

    public String kid() { return kid; }

    public String issueAccessToken(String userId, String sessionId, int authVersion, Instant now) {
        Instant exp = now.plusSeconds(props.jwt.accessTtlSeconds);
        return Jwts.builder()
                .header().keyId(kid).and()
                .issuer(props.jwt.issuer)
                .audience().add(props.jwt.audience).and()
                .subject(userId)
                .claim("sid", sessionId)
                .claim("av", authVersion)
                .issuedAt(Date.from(now))
                .expiration(Date.from(exp))
                .id(Ids.newId())
                .signWith(privateKey, Jwts.SIG.RS256)
                .compact();
    }

    public record AccessClaims(String userId, String sessionId, int authVersion, String jti) {}

    /**
     * Validates signature, issuer, audience and expiry. Expired but correctly signed tokens
     * produce TOKEN_EXPIRED so the client can perform a single refresh attempt.
     */
    public AccessClaims parseAccessToken(String token) {
        if (token == null || token.isBlank()) {
            throw ApiException.unauthorized("TOKEN_INVALID", "登录状态无效，请重新登录。");
        }
        try {
            Jws<Claims> jws = Jwts.parser()
                    .verifyWith(publicKey)
                    .requireIssuer(props.jwt.issuer)
                    .requireAudience(props.jwt.audience)
                    .build()
                    .parseSignedClaims(token);
            Claims c = jws.getPayload();
            return toClaims(c);
        } catch (ExpiredJwtException e) {
            // Signature and required claims were already verified by the parser.
            throw ApiException.unauthorized("TOKEN_EXPIRED", "登录状态已过期，请刷新后重试。");
        } catch (JwtException | IllegalArgumentException e) {
            throw ApiException.unauthorized("TOKEN_INVALID", "登录状态无效，请重新登录。");
        }
    }

    private AccessClaims toClaims(Claims c) {
        String sub = c.getSubject();
        String sid = c.get("sid", String.class);
        Object avObj = c.get("av");
        if (sub == null || sid == null || !(avObj instanceof Number n)) {
            throw ApiException.unauthorized("TOKEN_INVALID", "登录状态无效，请重新登录。");
        }
        return new AccessClaims(sub, sid, n.intValue(), c.getId());
    }
}
