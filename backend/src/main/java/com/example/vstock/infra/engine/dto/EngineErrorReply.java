package com.example.vstock.infra.engine.dto;

/**
 * {@code ERROR}. 주문 ID가 없으므로 같은 연결의 요청 순서로 대응시킨다.
 * {@code INTERNAL_ERROR}는 엔진이 요청을 처리했는지 알 수 없는 응답이다.
 */
public record EngineErrorReply(String code, String message) implements EngineReply {

    public static final String INTERNAL_ERROR = "INTERNAL_ERROR";

    public boolean isAmbiguous() {
        return INTERNAL_ERROR.equals(code);
    }
}
