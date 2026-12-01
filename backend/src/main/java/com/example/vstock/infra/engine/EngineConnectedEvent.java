package com.example.vstock.infra.engine;

/**
 * 엔진 연결이 새로 맺어졌다. 리스너는 동기로 실행되며, 끝날 때까지 일반 주문 요청은 받지 않는다.
 * 리스너는 {@link EngineGateway#sendForRecovery}로 DB와 엔진 상태를 맞춘다. 예외를 던지면 연결을 끊고 다시 시도한다.
 */
public record EngineConnectedEvent(long stockId, String engineSessionId) {
}
