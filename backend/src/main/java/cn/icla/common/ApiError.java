package cn.icla.common;

public record ApiError(String requestId, String code, String message, Object details, boolean retryable) {
}
