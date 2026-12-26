package cn.icla.search;

/**
 * Raised by the retrieval core when a query cannot be answered safely: the index is structurally
 * inconsistent, all retrieval routes are unavailable / QA degradation is not allowed, or the
 * request exceeded its time budget. Callers must surface this as a failure rather than as an
 * empty result set. F1 maps it to 503 SEARCH_SERVICE_UNAVAILABLE; QA maps {@link #reason()} to
 * INDEX_INCONSISTENT or RETRIEVAL_SERVICE_UNAVAILABLE.
 */
public class SearchUnavailableException extends RuntimeException {
    public static final String INDEX_INCONSISTENT = "INDEX_INCONSISTENT";
    public static final String RETRIEVAL_SERVICE_UNAVAILABLE = "RETRIEVAL_SERVICE_UNAVAILABLE";
    public static final String TIMEOUT = "TIMEOUT";

    private final String reason;

    public SearchUnavailableException(String reason, String message) {
        super(message);
        this.reason = reason;
    }

    public SearchUnavailableException(String reason, String message, Throwable cause) {
        super(message, cause);
        this.reason = reason;
    }

    public String reason() {
        return reason;
    }

    public static SearchUnavailableException indexInconsistent() {
        return new SearchUnavailableException(INDEX_INCONSISTENT, "检索索引与内容记录不一致，请稍后重试。");
    }

    public static SearchUnavailableException serviceUnavailable() {
        return new SearchUnavailableException(RETRIEVAL_SERVICE_UNAVAILABLE, "检索服务暂时不可用，请稍后重试。");
    }

    public static SearchUnavailableException timeout() {
        return new SearchUnavailableException(TIMEOUT, "检索处理超时，请稍后重试。");
    }
}
