package com.example.vstock.domain.order.dto;

import java.util.List;

/**
 * 호가창. 회원·봇의 미체결 주문(PENDING)을 가격별로 묶은 남은 수량이다.
 *
 * @param asks 매도 호가. 낮은 가격(최우선)부터 최대 {@value com.example.vstock.domain.order.service.OrderBookService#DEPTH}단계
 * @param bids 매수 호가. 높은 가격(최우선)부터 최대 {@value com.example.vstock.domain.order.service.OrderBookService#DEPTH}단계
 */
public record OrderBookResponse(Long stockId, List<OrderBookLevel> asks, List<OrderBookLevel> bids) { }
