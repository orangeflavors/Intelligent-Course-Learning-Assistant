package cn.icla.common;

public final class AuthContext {
    public record AuthUser(String userId, String username, String displayName, String platformRole,
                           String sessionId, int authVersion, boolean mustChangePassword) {
        public boolean isAdmin() { return "ADMIN".equals(platformRole); }
        public boolean isTeacher() { return "TEACHER".equals(platformRole); }
        public boolean isStudent() { return "STUDENT".equals(platformRole); }
    }

    private static final ThreadLocal<AuthUser> CURRENT = new ThreadLocal<>();

    private AuthContext() {}

    public static void set(AuthUser user) { CURRENT.set(user); }
    public static AuthUser current() { return CURRENT.get(); }
    public static void clear() { CURRENT.remove(); }

    public static AuthUser require() {
        AuthUser u = CURRENT.get();
        if (u == null) throw ApiException.unauthorized("TOKEN_INVALID", "登录状态无效，请重新登录。");
        return u;
    }

    public static String userId() {
        return require().userId();
    }
}
