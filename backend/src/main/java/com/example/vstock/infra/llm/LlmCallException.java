package com.example.vstock.infra.llm;

import lombok.Getter;

/** LLM 호출 실패. {@code retryable}이 false면 다시 보내도 같은 오류(키·모델 이름·요청 형식 문제)다. */
@Getter
public class LlmCallException extends RuntimeException {

    private final boolean retryable;

    public LlmCallException(String message, boolean retryable) {
        super(message);
        this.retryable = retryable;
    }

    public LlmCallException(String message, boolean retryable, Throwable cause) {
        super(message, cause);
        this.retryable = retryable;
    }
}
