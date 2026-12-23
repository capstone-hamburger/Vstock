package com.example.vstock.infra.engine.dto;

/**
 * 응답과 그 응답을 받은 엔진 연결 세션. 원문은 수신함에 그대로 남겨 재처리에 쓴다.
 */
public record EngineResponse(String engineSessionId, EngineReply reply, String payload) {
}
