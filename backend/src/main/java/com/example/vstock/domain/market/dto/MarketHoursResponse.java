package com.example.vstock.domain.market.dto;

import com.example.vstock.domain.market.service.MarketHours;
import com.fasterxml.jackson.annotation.JsonFormat;
import java.time.LocalTime;

/** 적용 중인 장 시간. 시각은 한국 시간 {@code HH:mm}. */
public record MarketHoursResponse(
        boolean extended,
        @JsonFormat(pattern = "HH:mm") LocalTime openTime,
        @JsonFormat(pattern = "HH:mm") LocalTime closeTime) {

    public static MarketHoursResponse from(MarketHours hours) {
        return new MarketHoursResponse(hours.extended(), hours.openTime(), hours.closeTime());
    }
}
