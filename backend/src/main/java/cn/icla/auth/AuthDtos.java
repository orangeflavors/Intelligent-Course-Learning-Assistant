package cn.icla.auth;

/**
 * Wire objects for {@code /api/v1/auth}. Timestamps are UTC ISO-8601 strings and all
 * collections are plain records so the JSON shape follows the API document exactly.
 */
public final class AuthDtos {
    private AuthDtos() {}

    /** Shared user projection (2.11 UserSummary); never contains password or token material. */
    public record UserSummary(
            String id,
            String username,
            String displayName,
            String platformRole,
            String status,
            boolean mustChangePassword,
            String createdAt) {}

    /** A1 response: {@code {user: UserSummary}}. */
    public record RegisterResponse(UserSummary user) {}

    /** A2 response: access token + the user projection; the refresh token travels only in a Cookie. */
    public record LoginResponse(
            String accessToken,
            String tokenType,
            int expiresIn,
            UserSummary user,
            boolean mustChangePassword) {}

    /** A3 response: rotated access token; the new refresh token travels only in a Cookie. */
    public record TokenResponse(String accessToken, String tokenType, int expiresIn) {}
}
