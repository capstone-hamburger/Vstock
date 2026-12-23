package com.example.vstock.infra.engine;

/** DB와 엔진 상태를 대조할 때까지 연결을 RECOVERING 상태로 유지한다. */
public class EngineRecoveryRequiredException extends RuntimeException {

    public EngineRecoveryRequiredException(String message) {
        super(message);
    }
}
