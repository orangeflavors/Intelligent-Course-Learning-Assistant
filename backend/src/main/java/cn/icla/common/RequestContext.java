package cn.icla.common;

public final class RequestContext {
    public record Data(String requestId, String method, String path, String clientIp, String origin) {}

    private static final ThreadLocal<Data> CURRENT = new ThreadLocal<>();

    private RequestContext() {}

    public static void set(Data data) { CURRENT.set(data); }
    public static Data current() { return CURRENT.get(); }
    public static void clear() { CURRENT.remove(); }

    public static String requestId() {
        Data d = CURRENT.get();
        return d == null ? null : d.requestId();
    }

    public static String requireRequestId() {
        String id = requestId();
        return id == null ? Ids.newId() : id;
    }

    public static String clientIp() {
        Data d = CURRENT.get();
        return d == null ? "unknown" : d.clientIp();
    }
}
