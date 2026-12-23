package com.example.vstock.infra.engine;

/**
 * 새 연결 또는 정산 한도 도달 후 복구 시도. 리스너가 끝날 때까지 일반 주문 요청은 받지 않는다.
 * 리스너는 {@link EngineGateway#sendForRecovery}로 DB와 엔진 상태를 맞춘다. 예외를 던지면 연결을 끊고 다시 시도한다.
 */
public record EngineConnectedEvent(long stockId, String engineSessionId, boolean retry, boolean initialRecovery) {
}
