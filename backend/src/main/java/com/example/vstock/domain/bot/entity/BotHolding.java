package com.example.vstock.domain.bot.entity;

import com.example.vstock.domain.stock.entity.Stock;
import com.example.vstock.global.common.BaseTimeEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

/**
 * 페르소나별 봇 보유 주식 풀.
 *
 * <p>같은 페르소나의 매수 봇과 매도 봇이 한 행을 같이 쓴다. 봇 현금은 무제한이라 추적하지 않고 수량만 추적한다.
 * 매도 주문을 걸면 {@code reservedQuantity}로 묶고, 체결되면 보유·예약 수량을 함께 줄이며, 취소되면 예약을 푼다.
 * 전량 매도해도 행은 지우지 않고 수량 0으로 남긴다.
 *
 * <p>검증 지표: 한 종목의 봇 보유 수량 합은 회원과의 거래가 없으면 항상 시드 총량(100,000주)과 같아야 한다.
 */
@Getter
@Entity
@Table(
        name = "bot_holdings",
        uniqueConstraints = @UniqueConstraint(name = "uk_bot_holdings_persona_stock_id", columnNames = {"persona", "stock_id"})
)
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class BotHolding extends BaseTimeEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long botHoldingId;

    // Bot과 같은 이유로 MySQL 네이티브 ENUM 대신 VARCHAR로 둔다
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, columnDefinition = "VARCHAR(30)")
    private Persona persona;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "stock_id", nullable = false)
    private Stock stock;

    // 보유 수량 (예약분 포함)
    @Column(nullable = false)
    private int quantity;

    // 미체결 매도 주문에 묶인 수량. 항상 0 이상, quantity 이하
    @Column(nullable = false)
    private int reservedQuantity;

    public BotHolding(Persona persona, Stock stock, int quantity) {
        if (quantity < 0) {
            throw new IllegalArgumentException("보유 수량은 0 이상이어야 합니다. quantity=" + quantity);
        }
        this.persona = persona;
        this.stock = stock;
        this.quantity = quantity;
        this.reservedQuantity = 0;
    }

    /** 새 매도 주문에 쓸 수 있는 수량 (보유 − 예약). */
    public int findAvailableQuantity() {
        return quantity - reservedQuantity;
    }

    /** 매도 주문 접수. 가용 수량만큼만 묶을 수 있다. */
    public void reserve(int reserveQuantity) {
        requirePositive(reserveQuantity);
        if (reserveQuantity > findAvailableQuantity()) {
            throw new IllegalStateException("매도 가능 수량이 부족합니다. available=" + findAvailableQuantity()
                    + ", reserve=" + reserveQuantity);
        }
        reservedQuantity += reserveQuantity;
    }

    /** 매도 주문 취소·거절. 묶어 둔 수량을 푼다. */
    public void release(int releaseQuantity) {
        requirePositive(releaseQuantity);
        if (releaseQuantity > reservedQuantity) {
            throw new IllegalStateException("예약 수량보다 많이 풀 수 없습니다. reserved=" + reservedQuantity
                    + ", release=" + releaseQuantity);
        }
        reservedQuantity -= releaseQuantity;
    }

    /** 매도 체결. 예약 수량과 보유 수량을 함께 줄인다. */
    public void decrease(int soldQuantity) {
        requirePositive(soldQuantity);
        if (soldQuantity > reservedQuantity) {
            throw new IllegalStateException("예약 수량보다 많이 체결될 수 없습니다. reserved=" + reservedQuantity
                    + ", sold=" + soldQuantity);
        }
        reservedQuantity -= soldQuantity;
        quantity -= soldQuantity;
    }

    /**
     * 취소가 확정돼 예약을 이미 푼 뒤에 늦게 반영되는 매도 체결. 예약은 건드리지 않고 보유 수량만 줄인다.
     */
    public void decreaseUnreserved(int soldQuantity) {
        requirePositive(soldQuantity);
        if (soldQuantity > findAvailableQuantity()) {
            throw new IllegalStateException("매도 가능 수량보다 많이 체결될 수 없습니다. available="
                    + findAvailableQuantity() + ", sold=" + soldQuantity);
        }
        quantity -= soldQuantity;
    }

    /** 매수 체결. 봇 현금은 무제한이라 수량만 늘린다. */
    public void increase(int boughtQuantity) {
        requirePositive(boughtQuantity);
        if ((long) quantity + boughtQuantity > Integer.MAX_VALUE) {
            throw new IllegalStateException("보유 수량이 허용 범위를 넘습니다.");
        }
        quantity += boughtQuantity;
    }

    private static void requirePositive(int value) {
        if (value <= 0) {
            throw new IllegalArgumentException("수량은 0보다 커야 합니다. quantity=" + value);
        }
    }
}
