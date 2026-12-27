package com.example.vstock.domain.order.dto;

/**
 * 주문 알림 스트림 티켓.
 *
 * @param expiresIn 남은 유효 시간(초). 한 번 연결하면 버려진다
 */
public record StreamTicketResponse(String ticket, long expiresIn) { }
