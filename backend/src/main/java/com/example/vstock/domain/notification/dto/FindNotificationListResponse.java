package com.example.vstock.domain.notification.dto;

import java.util.List;

/**
 * 내 알림.
 *
 * @param notifications 최근 20개 (최신순)
 * @param unreadCount   읽지 않은(지우지 않은) 알림 전체 수. 20개보다 많을 수 있다
 */
public record FindNotificationListResponse(List<NotificationResponse> notifications, long unreadCount) { }
