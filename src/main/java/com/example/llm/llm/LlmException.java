package com.example.llm.llm;

public class LlmException extends RuntimeException {
    private final boolean retryableOnOtherModel;

    public LlmException(String message, boolean retryableOnOtherModel, Throwable cause) {
        super(message, cause);
        this.retryableOnOtherModel = retryableOnOtherModel;
    }

    public boolean retryableOnOtherModel() { return retryableOnOtherModel; }
}
