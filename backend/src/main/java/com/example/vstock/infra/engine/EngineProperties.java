package com.example.vstock.infra.engine;

import java.net.URI;
import java.time.Duration;
import java.util.Map;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * 매칭 엔진 연결 설정.
 *
 * @param enabled         false면 주문은 기존처럼 DB에만 저장된다(엔진 없이 개발·테스트할 때).
 * @param endpoints       DB 종목 ID → 엔진 WebSocket 주소. 엔진 서버 하나가 한 종목을 맡으므로, 엔진은
 *                        DB와 같은 종목 ID로 실행한다(예: {@code matching_engine_server 127.0.0.1 9002 1}).
 * @param requestTimeout  HTTP 요청이 엔진 결과 반영을 기다리는 최대 시간. 넘으면 대기 상태로 응답하고
 *                        결과는 도착하는 대로 반영한다.
 * @param connectTimeout  연결 시도 제한 시간.
 * @param staleTimeout    응답이 이 시간 넘게 오지 않으면 연결을 끊고 재연결·복구한다.
 */
@ConfigurationProperties("vstock.engine")
public record EngineProperties(
        @DefaultValue("false") boolean enabled,
        @DefaultValue Map<Long, URI> endpoints,
        @DefaultValue("3s") Duration requestTimeout,
        @DefaultValue("2s") Duration connectTimeout,
        @DefaultValue("30s") Duration staleTimeout) {
}
