package com.example.vstock.domain.notification.dto;

import com.example.vstock.domain.notification.entity.Notification;
import com.example.vstock.domain.notification.entity.NotificationType;
import java.time.LocalDateTime;

/**
 * 알림 한 건. 목록 API와 SSE({@code notifications:{userId}})가 같은 형태다.
 *
 * @param targetId 뉴스면 사건 ID, 체결이면 내 주문 ID
 * @param stockId  체결 알림의 종목 ID. 뉴스면 null
 */
public record NotificationResponse(long notificationId, NotificationType type, String title, String message,
                                   Long targetId, Long stockId, LocalDateTime createdAt) {

    public static NotificationResponse from(Notification notification) {
        return new NotificationResponse(notification.getNotificationId(), notification.getType(),
                notification.getTitle(), notification.getMessage(), notification.getTargetId(),
                notification.getStockId(), notification.getCreatedAt());
    }
}
