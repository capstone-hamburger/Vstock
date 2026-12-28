package com.example.vstock.domain.event.entity;

import com.example.vstock.domain.bot.entity.Persona;
import com.example.vstock.global.common.BaseTimeEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

/**
 * 사건 × 페르소나별 봇 반응값. 진행 중인 사건마다 매일 새 행을 쌓는다(덮어쓰지 않는다).
 * 사건 일정(연 1회)과 반응값(매일)은 갱신 주기가 달라 테이블을 나눈다.
 */
@Getter
@Entity
@Table(
        name = "event_reaction_params",
        uniqueConstraints = @UniqueConstraint(name = "uk_event_reaction_params_event_persona_date",
                columnNames = {"event_id", "persona", "applied_date"}),
        indexes = @Index(name = "idx_event_reaction_params_applied_date_persona", columnList = "applied_date, persona")
)
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class EventReactionParam extends BaseTimeEntity {

    public static final BigDecimal MIN_SENSITIVITY = new BigDecimal("0.000");
    public static final BigDecimal MAX_SENSITIVITY = new BigDecimal("2.000");
    public static final int MIN_DELAY_MINUTES = 0;
    public static final int MAX_DELAY_MINUTES = 240;

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long eventReactionParamId;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "event_id", nullable = false)
    private Event event;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, columnDefinition = "VARCHAR(40)")
    private Persona persona;

    // 사건에 반응하는 정도. 0.000(무반응) ~ 2.000
    @Column(nullable = false, precision = 5, scale = 3)
    private BigDecimal sensitivity;

    // 사건 공개 후 반응하기까지 걸리는 시간(분). 0 ~ 240
    @Column(nullable = false)
    private int delayMinutes;

    // 이 값을 적용한 날짜
    @Column(nullable = false)
    private LocalDate appliedDate;

    public EventReactionParam(Event event, Persona persona, BigDecimal sensitivity, int delayMinutes,
                              LocalDate appliedDate) {
        if (event == null || persona == null || sensitivity == null || appliedDate == null) {
            throw new IllegalArgumentException("사건, 페르소나, 민감도, 적용 날짜는 필수입니다.");
        }
        BigDecimal scaled = sensitivity.setScale(3, RoundingMode.HALF_UP);
        if (scaled.compareTo(MIN_SENSITIVITY) < 0 || scaled.compareTo(MAX_SENSITIVITY) > 0) {
            throw new IllegalArgumentException("민감도는 0~2여야 합니다.");
        }
        if (delayMinutes < MIN_DELAY_MINUTES || delayMinutes > MAX_DELAY_MINUTES) {
            throw new IllegalArgumentException("반응 지연은 0~240분이어야 합니다.");
        }
        this.event = event;
        this.persona = persona;
        this.sensitivity = scaled;
        this.delayMinutes = delayMinutes;
        this.appliedDate = appliedDate;
    }
}
