package com.example.vstock.infra.engine;

/**
 * 요청을 보냈거나 보내는 중이었는데 응답을 받기 전에 연결이 끊겼다. 엔진이 처리했는지 알 수 없으므로
 * DB는 대기 상태로 두고 재연결 후 복구 절차로 맞춘다.
 */
public class EngineResponseLostException extends RuntimeException {

    public EngineResponseLostException(String message, Throwable cause) {
        super(message, cause);
    }
}
