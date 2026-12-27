package com.aireview.common;

public enum ErrorCode {

    BAD_REQUEST(400, "请求参数不合法"),
    NOT_FOUND(404, "资源不存在"),
    CONFLICT(409, "状态冲突"),
    ILLEGAL_TRANSITION(409, "非法状态流转"),
    BUSY(429, "系统繁忙"),
    INTERNAL(500, "服务内部错误"),
    UPSTREAM(502, "上游服务异常"),
    PARSE_FAIL(502, "模型返回无法解析");

    private final int code;
    private final String message;

    ErrorCode(int code, String message) {
        this.code = code;
        this.message = message;
    }

    public int code() {
        return code;
    }

    public String message() {
        return message;
    }
}
