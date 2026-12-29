package com.example.vstock.domain.market.service;

import java.time.LocalTime;

/**
 * 지금 적용 중인 장 시간.
 *
 * @param extended  연장 운영 중인지
 * @param openTime  개장 시각 (포함)
 * @param closeTime 폐장 시각 (제외)
 */
public record MarketHours(boolean extended, LocalTime openTime, LocalTime closeTime) {

    public boolean isOpen(LocalTime now) {
        return !now.isBefore(openTime) && now.isBefore(closeTime);
    }
}
