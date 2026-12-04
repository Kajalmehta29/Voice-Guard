package com.voiceguard.worker;

public class TransientProcessingException extends RuntimeException {

    private final String errorCode;

    public TransientProcessingException(String errorCode, String message) {
        super(message);
        this.errorCode = errorCode;
    }

    public TransientProcessingException(String errorCode, String message, Throwable cause) {
        super(message, cause);
        this.errorCode = errorCode;
    }

    public String getErrorCode() {
        return errorCode;
    }
}
