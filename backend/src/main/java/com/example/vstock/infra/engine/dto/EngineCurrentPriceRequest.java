package com.example.vstock.infra.engine.dto;

/** 현재가 조회({@code GET_CURRENT_PRICE}). */
public record EngineCurrentPriceRequest(long stockId) implements EngineRequest {
}
