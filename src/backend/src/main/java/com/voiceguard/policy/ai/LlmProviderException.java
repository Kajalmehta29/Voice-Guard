package com.voiceguard.policy.ai;

public class LlmProviderException extends RuntimeException {

    private final String errorCode;
    private final boolean retryable;
    private final boolean timeout;

    public LlmProviderException(String errorCode, boolean retryable, boolean timeout, String message) {
        super(message);
        this.errorCode = errorCode;
        this.retryable = retryable;
        this.timeout = timeout;
    }

    public LlmProviderException(String errorCode, boolean retryable, boolean timeout, String message, Throwable cause) {
        super(message, cause);
        this.errorCode = errorCode;
        this.retryable = retryable;
        this.timeout = timeout;
    }

    public String getErrorCode() {
        return errorCode;
    }

    public boolean isRetryable() {
        return retryable;
    }

    public boolean isTimeout() {
        return timeout;
    }
}
