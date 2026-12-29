package com.example.vstock.domain.notification.entity;

import com.example.vstock.global.common.BaseTimeEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

/**
 * 회원 한 명에게 온 알림. 회원이 알림 목록을 읽으면 읽은 것까지 지운다.
 *
 * <p>targetId는 종류별로 뉴스면 사건 ID, 체결이면 내 주문 ID다.
 */
@Getter
@Entity
@Table(name = "notifications",
        indexes = @Index(name = "idx_notifications_user_id_notification_id", columnList = "user_id, notification_id"))
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class Notification extends BaseTimeEntity {

    public static final int MAX_TITLE_LENGTH = 100;
    public static final int MAX_MESSAGE_LENGTH = 300;

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long notificationId;

    @Column(nullable = false)
    private Long userId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private NotificationType type;

    @Column(nullable = false, length = MAX_TITLE_LENGTH)
    private String title;

    @Column(nullable = false, length = MAX_MESSAGE_LENGTH)
    private String message;

    private Long targetId;

    private Long stockId;

    public Notification(Long userId, NotificationType type, String title, String message, Long targetId, Long stockId) {
        this.userId = userId;
        this.type = type;
        this.title = cut(title, MAX_TITLE_LENGTH);
        this.message = cut(message, MAX_MESSAGE_LENGTH);
        this.targetId = targetId;
        this.stockId = stockId;
    }

    private static String cut(String text, int max) {
        String value = text == null ? "" : text;
        return value.length() <= max ? value : value.substring(0, max - 1) + "…";
    }
}
