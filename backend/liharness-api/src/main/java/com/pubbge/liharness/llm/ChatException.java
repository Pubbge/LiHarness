package com.pubbge.liharness.llm;

/** 模型调用失败。{@link Kind} 决定是否值得重试以及如何向用户解释。 */
public final class ChatException extends RuntimeException {

    public enum Kind {
        /** API Key 无效或无权限。 */
        AUTHENTICATION(false),
        /** 被限流或额度不足。 */
        RATE_LIMITED(true),
        /** 连接失败或连接中断。 */
        NETWORK(true),
        /** 等待响应超时。 */
        TIMEOUT(true),
        /** 服务端 5xx。 */
        SERVER(true),
        /** 请求被服务端拒绝，例如参数错误、上下文超长。 */
        BAD_REQUEST(false),
        /** 响应不符合协议。 */
        PROTOCOL(false);

        private final boolean retryable;

        Kind(boolean retryable) {
            this.retryable = retryable;
        }

        public boolean retryable() {
            return retryable;
        }
    }

    private final Kind kind;

    public ChatException(Kind kind, String message) {
        super(message);
        this.kind = kind;
    }

    public ChatException(Kind kind, String message, Throwable cause) {
        super(message, cause);
        this.kind = kind;
    }

    public Kind kind() {
        return kind;
    }
}
