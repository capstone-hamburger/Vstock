package com.example.vstock.infra.engine.dto;

import java.util.Map;

/** 매수·매도 각각 상위 다섯 가격대의 잔량 합계. */
public record EngineOrderBook(Map<Long, Long> bids, Map<Long, Long> asks) {
}
