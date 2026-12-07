package com.example.vstock.infra.engine.dto;

/** 엔진이 요청에 대해 돌려주는 응답. 호가 스냅샷 같은 푸시 메시지는 포함하지 않는다. */
public sealed interface EngineReply
        permits EngineOrderResult, EngineCancelResult, EngineErrorReply, EngineCurrentPrice {
}
