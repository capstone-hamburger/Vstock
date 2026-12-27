package com.example.vstock.domain.user.dto;

import java.math.BigDecimal;

/**
 * 계좌 요약. 금액은 원, 수익률은 % (소수 둘째 자리 반올림)다.
 *
 * @param balance        보유 현금. 미체결 매수 주문에 묶인 금액도 포함한다(체결 전에는 차감되지 않음)
 * @param reservedCash   미체결 매수 주문에 묶인 금액 (가격 × 남은 수량의 합)
 * @param availableCash  지금 매수 주문에 쓸 수 있는 금액 ({@code balance - reservedCash})
 * @param stockValuation 보유 주식 평가 금액 합계
 * @param totalAsset     총자산 ({@code balance + stockValuation})
 * @param investment     투자 원금 (가입 시 지급액)
 * @param profit         총 손익 ({@code totalAsset - investment})
 * @param returnRate     수익률 ({@code profit / investment}). 원금이 0이면 0
 */
public record AccountResponse(long balance, long reservedCash, long availableCash, long stockValuation,
                              long totalAsset, long investment, long profit, BigDecimal returnRate) { }
