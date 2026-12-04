package com.voiceguard.worker;

public class NonRetryableProcessingException extends RuntimeException {

    private final String errorCode;

    public NonRetryableProcessingException(String errorCode, String message) {
        super(message);
        this.errorCode = errorCode;
    }

    public String getErrorCode() {
        return errorCode;
    }
}
