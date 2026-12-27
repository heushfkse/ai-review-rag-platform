package com.aireview.common;

import org.slf4j.MDC;

/**
 * 统一返回体。traceId 从 MDC 取，保证与响应头 X-Trace-Id 一致。
 */
public record ApiResponse<T>(int code, String message, T data, String traceId) {

    public static final int OK = 200;

    public static <T> ApiResponse<T> ok(T data) {
        return new ApiResponse<>(OK, "OK", data, MDC.get(TraceIdFilter.TRACE_ID));
    }

    public static <T> ApiResponse<T> ok() {
        return ok(null);
    }

    public static <T> ApiResponse<T> error(int code, String message) {
        return new ApiResponse<>(code, message, null, MDC.get(TraceIdFilter.TRACE_ID));
    }
}
