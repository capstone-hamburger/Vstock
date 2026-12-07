package com.example.vstock.infra.engine;

/** 엔진 메시지가 명세와 다르다. */
public class EngineProtocolException extends RuntimeException {

    public EngineProtocolException(String message) {
        super(message);
    }

    public EngineProtocolException(String message, Throwable cause) {
        super(message, cause);
    }
}
