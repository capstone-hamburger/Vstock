package com.example.vstock.infra.engine.dto;

/** 백엔드가 엔진에 보내는 요청. */
public sealed interface EngineRequest
        permits EngineOrderRequest, EngineCancelRequest, EngineCurrentPriceRequest {

    long stockId();
}
