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

    // 봇 적정가의 기준값(종목 가치). 현재가와 따로 두고 폐장 때 그날 평균가를 조금씩만 반영한다.
    // 비어 있으면(이 칼럼이 생기기 전 데이터) 기준가를 쓴다.
    private Long fairPrice;

    // 종목 코드(예: VSTK). 화면 표시용이라 비어 있을 수 있다.
    @Column(unique = true, length = 10)
    private String symbol;

    // 기업 소개 문구. 비어 있으면 화면이 준비 중으로 표시한다.
    @Column(columnDefinition = "TEXT")
    private String description;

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

    /** 종목 코드와 기업 소개를 정한다. 코드는 영문 대문자·숫자 1~10자다. */
    public void updateProfile(String symbol, String description) {
        if (symbol != null && !symbol.matches("[A-Z0-9]{1,10}")) {
            throw new IllegalArgumentException("종목 코드는 영문 대문자·숫자 1~10자여야 합니다. symbol=" + symbol);
        }
        this.symbol = symbol;
        this.description = description;
    }

    /** 봇 적정가의 기준값. 아직 정해지지 않았으면 기준가. */
    public long getFairPriceOrBase() {
        return fairPrice != null ? fairPrice : basePrice;
    }

    /** 폐장 때 새 가치를 저장한다. */
    public void updateFairPrice(long fairPrice) {
        if (fairPrice <= 0) {
            throw new IllegalArgumentException("적정가는 0보다 커야 합니다.");
        }
        this.fairPrice = fairPrice;
    }

    /** 폐장 때 종가를 다음 날 기준가로 저장한다. */
    public void updateBasePrice(long closePrice) {
        if (closePrice <= 0) {
            throw new IllegalArgumentException("기준가는 0보다 커야 합니다.");
        }
        this.basePrice = closePrice;
    }
}
