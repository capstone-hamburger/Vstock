package com.example.vstock.domain.market.entity;

import com.example.vstock.global.common.BaseTimeEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

/** 장 시간 연장 여부. 시장이 하나라 행도 하나만 쓴다({@link #SINGLE_ID}). 행이 없으면 정규장이다. */
@Getter
@Entity
@Table(name = "market_hours_settings")
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class MarketHoursSetting extends BaseTimeEntity {

    public static final long SINGLE_ID = 1L;

    @Id
    private Long marketHoursSettingId;

    @Column(nullable = false)
    private boolean extended;

    public MarketHoursSetting(boolean extended) {
        this.marketHoursSettingId = SINGLE_ID;
        this.extended = extended;
    }

    public void updateExtended(boolean extended) {
        this.extended = extended;
    }
}
