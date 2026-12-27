package com.example.vstock.domain.userstock.dto;

import java.math.BigDecimal;

/**
 * 보유 종목 한 건. 금액은 원, 수익률은 % (소수 둘째 자리 반올림)다.
 *
 * @param quantity          보유 수량
 * @param reservedQuantity  미체결 매도 주문에 묶인 수량
 * @param availableQuantity 지금 매도 주문할 수 있는 수량 ({@code quantity - reservedQuantity})
 * @param averagePrice      평균 매입단가
 * @param purchaseAmount    매입 금액 ({@code averagePrice × quantity})
 * @param valuation         평가 금액 ({@code currentPrice × quantity})
 * @param profit            평가 손익 ({@code valuation - purchaseAmount})
 * @param returnRate        수익률. 매입 금액이 0이면 0
 */
public record UserStockResponse(Long stockId, String stockName, int quantity, int reservedQuantity,
                                int availableQuantity, long averagePrice, long currentPrice,
                                long purchaseAmount, long valuation, long profit, BigDecimal returnRate) { }
