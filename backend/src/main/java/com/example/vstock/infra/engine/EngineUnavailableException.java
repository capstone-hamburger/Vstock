package com.example.vstock.infra.engine;

/**
 * 연결이 없어 요청을 보내지 않았다. 엔진은 이 요청을 받지 않았으므로 DB에서 바로 되돌려도 된다.
 */
public class EngineUnavailableException extends RuntimeException {

    public EngineUnavailableException(String message) {
        super(message);
    }
}
