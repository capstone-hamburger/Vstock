package com.example.vstock.domain.bot.event;

import java.time.LocalDate;

/**
 * 장이 닫혔다. 종가가 기준가로 저장된 뒤, 장 운영 스레드에서 동기로 발행한다.
 *
 * @param date 폐장한 거래일
 */
public record MarketClosedEvent(LocalDate date, Long stockId, long closePrice) { }
