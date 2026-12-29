package com.example.vstock.domain.market.dto;

import jakarta.validation.constraints.NotNull;

/** @param extended true면 연장 운영, false면 정규장 */
public record UpdateMarketHoursRequest(@NotNull Boolean extended) {
}
