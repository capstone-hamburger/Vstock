package com.example.vstock.domain.user.dto;

import com.example.vstock.domain.user.entity.UserAssetSnapshot;
import com.example.vstock.domain.userstock.service.UserStockService;
import java.math.BigDecimal;
import java.time.LocalDate;

/**
 * 거래일 하나의 자산 기록. 그날 폐장 시점(종가) 기준이다.
 *
 * @param profit     {@code totalAsset - investment}
 * @param returnRate {@code profit / investment × 100} (%, 소수 둘째 자리). 원금이 0이면 0
 */
public record EquityHistoryResponse(LocalDate date, long balance, long stockValuation, long totalAsset,
                                    long investment, long profit, BigDecimal returnRate) {

    public static EquityHistoryResponse from(UserAssetSnapshot snapshot) {
        long profit = snapshot.getTotalAsset() - snapshot.getInvestment();
        return new EquityHistoryResponse(snapshot.getSnapshotDate(), snapshot.getBalance(),
                snapshot.getStockValuation(), snapshot.getTotalAsset(), snapshot.getInvestment(), profit,
                UserStockService.rate(profit, snapshot.getInvestment()));
    }
}
