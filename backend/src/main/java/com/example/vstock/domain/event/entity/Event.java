package com.example.vstock.domain.event.entity;

import com.example.vstock.domain.stock.entity.Sector;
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
import java.time.LocalDateTime;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

/**
 * 시장 사건. 뉴스는 사건을 사용자에게 보여 주는 형태라 제목·본문을 사건과 함께 저장한다(조회 때 만들지 않는다).
 *
 * <p>사건은 가격을 직접 바꾸지 않는다. 봇의 반응값({@link EventReactionParam})만 바꾸고, 가격은 그 봇들의 주문이
 * 체결되면서 움직인다. 사건은 scheduledAt에 공개되고 scheduledAt + durationDays가 지나면 끝난다.
 */
@Getter
@Entity
@Table(
        name = "events",
        indexes = {
                @Index(name = "idx_events_status_scheduled_at", columnList = "status, scheduled_at"),
                @Index(name = "idx_events_published_at", columnList = "published_at"),
                @Index(name = "idx_events_affected_sector_published_at", columnList = "affected_sector, published_at")
        }
)
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class Event extends BaseTimeEntity {

    public static final int MIN_INTENSITY = 1;
    public static final int MAX_INTENSITY = 5;
    public static final int MIN_DURATION_DAYS = 1;
    public static final int MAX_DURATION_DAYS = 30;

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long eventId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, columnDefinition = "VARCHAR(20)")
    private DependencyType dependencyType;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, columnDefinition = "VARCHAR(40)")
    private EventCategory category;

    // 뉴스 제목
    @Column(nullable = false, length = 200)
    private String title;

    // 뉴스 본문
    @Column(nullable = false, columnDefinition = "TEXT")
    private String body;

    // 영향을 받는 섹터. null이면 시장 전체
    @Enumerated(EnumType.STRING)
    @Column(columnDefinition = "VARCHAR(40)")
    private Sector affectedSector;

    // 1~5
    @Column(nullable = false)
    private int intensity;

    // 1~30
    @Column(nullable = false)
    private int durationDays;

    // 발생(공개) 예정 시각
    @Column(nullable = false)
    private LocalDateTime scheduledAt;

    // 뉴스 노출 시각. null이면 아직 노출 전
    private LocalDateTime publishedAt;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, columnDefinition = "VARCHAR(20)")
    private EventStatus status;

    public Event(DependencyType dependencyType, EventCategory category, String title, String body,
                 Sector affectedSector, int intensity, int durationDays, LocalDateTime scheduledAt) {
        if (dependencyType == null || category == null || scheduledAt == null) {
            throw new IllegalArgumentException("사건 종류, 분류, 예정 시각은 필수입니다.");
        }
        if (title == null || title.isBlank() || body == null || body.isBlank()) {
            throw new IllegalArgumentException("뉴스 제목과 본문은 비어 있을 수 없습니다.");
        }
        if (intensity < MIN_INTENSITY || intensity > MAX_INTENSITY) {
            throw new IllegalArgumentException("강도는 1~5여야 합니다.");
        }
        if (durationDays < MIN_DURATION_DAYS || durationDays > MAX_DURATION_DAYS) {
            throw new IllegalArgumentException("지속 기간은 1~30일이어야 합니다.");
        }
        this.dependencyType = dependencyType;
        this.category = category;
        this.title = title;
        this.body = body;
        this.affectedSector = affectedSector;
        this.intensity = intensity;
        this.durationDays = durationDays;
        this.scheduledAt = scheduledAt;
        this.status = EventStatus.SCHEDULED;
    }

    /** 사건이 끝나는 시각. 이 시각까지는 진행 중이고, 지나면 종료다. */
    public LocalDateTime endsAt() {
        return scheduledAt.plusDays(durationDays);
    }

    /** now에 진행 중인지 (scheduledAt ≤ now ≤ endsAt). 상태와 관계없이 시각으로만 판단한다. */
    public boolean isActiveAt(LocalDateTime now) {
        return !scheduledAt.isAfter(now) && !endsAt().isBefore(now);
    }

    /**
     * now 기준으로 상태를 맞춘다. 예정 시각이 됐으면 공개하고, 끝나는 시각이 지났으면 종료한다.
     * 서버가 오래 멈춰 있었으면 한 번에 공개와 종료가 함께 일어날 수 있다.
     *
     * @return 상태가 바뀌었으면 true
     */
    public boolean updateStatus(LocalDateTime now) {
        EventStatus before = status;
        if (status == EventStatus.SCHEDULED && !scheduledAt.isAfter(now)) {
            status = EventStatus.PUBLISHED;
            publishedAt = now;
        }
        if (status == EventStatus.PUBLISHED && endsAt().isBefore(now)) {
            status = EventStatus.EXPIRED;
        }
        return status != before;
    }
}
