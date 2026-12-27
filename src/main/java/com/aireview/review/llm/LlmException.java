package com.aireview.review.llm;

public class LlmException extends RuntimeException {

    public LlmException(String message) {
        super(message);
    }

    public LlmException(String message, Throwable cause) {
        super(message, cause);
    }

    /** Ollama 连接不上 / 服务未启动：走规则兜底 */
    public static class LlmUnavailableException extends LlmException {
        public LlmUnavailableException(String message, Throwable cause) {
            super(message, cause);
        }
    }

    /** 读超时（大于 review.timeout-ms 或 read-timeout-ms） */
    public static class LlmTimeoutException extends LlmException {
        public LlmTimeoutException(String message) {
            super(message);
        }
    }
}
