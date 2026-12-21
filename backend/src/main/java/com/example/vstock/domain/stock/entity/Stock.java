package com.example.vstock.domain.stock.entity;

import com.example.vstock.global.common.BaseTimeEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

/**
 * 종목.
 *
 * <p>장중 현재가는 {@link com.example.vstock.domain.stock.service.LatestPriceStore}(메모리)에 있고,
 * {@code currentPrice}는 서버가 재시작돼 스토어가 비어 있을 때 쓰는 값이다.
 * {@code basePrice}는 가격제한폭(상·하한가)의 기준가로, 폐장 때 그날 종가로 갱신된다.
 */
@Getter
@Entity
@Table(name = "stocks")
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class Stock extends BaseTimeEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long stockId;

    @Column(nullable = false, unique = true)
    private String name;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, columnDefinition = "VARCHAR(30)")
    private Sector sector;

    @Column(nullable = false)
    private Long currentPrice;

    // 가격제한폭(기준가 ±30%)의 기준. 시드는 초기가, 이후 폐장 때마다 종가로 갱신한다.
    @Column(nullable = false)
    private Long basePrice;

    /** 기준가를 현재가와 같게 둔다(신규 상장 종목). */
    public Stock(String name, Sector sector, Long currentPrice) {
        this(name, sector, currentPrice, currentPrice);
    }

    public Stock(String name, Sector sector, Long currentPrice, Long basePrice) {
        if (basePrice == null || basePrice <= 0) {
            throw new IllegalArgumentException("기준가는 0보다 커야 합니다.");
        }
        this.name = name;
        this.sector = sector;
        this.currentPrice = currentPrice;
        this.basePrice = basePrice;
    }

    /** 폐장 때 종가를 다음 날 기준가로 저장한다. */
    public void updateBasePrice(long closePrice) {
        if (closePrice <= 0) {
            throw new IllegalArgumentException("기준가는 0보다 커야 합니다.");
        }
        this.basePrice = closePrice;
    }
}
