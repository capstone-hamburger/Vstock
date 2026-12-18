package com.example.vstock.domain.userstock.entity;

import com.example.vstock.domain.stock.entity.Stock;
import com.example.vstock.domain.user.entity.User;
import com.example.vstock.global.common.BaseTimeEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.math.RoundingMode;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

/**
 * 회원 보유 주식.
 */
@Getter
@Entity
@Table(
        name = "user_stocks",
        uniqueConstraints = @UniqueConstraint(name = "uk_user_stocks_user_id_stock_id", columnNames = {"user_id", "stock_id"})
)
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class UserStock extends BaseTimeEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long userStockId;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "user_id", nullable = false)
    private User user;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "stock_id", nullable = false)
    private Stock stock;

    @Column(nullable = false)
    private int quantity;

    // 평균 매입단가
    @Column(nullable = false)
    private Long price;

    public UserStock(User user, Stock stock, int quantity, Long price) {
        this.user = user;
        this.stock = stock;
        this.quantity = quantity;
        this.price = price;
    }

    /** 매수 체결. 평균 매입단가를 수량 가중 평균(원 단위 반올림)으로 다시 계산한다. */
    public void addQuantity(int addQuantity, long tradePrice) {
        if (addQuantity <= 0) {
            throw new IllegalArgumentException("매수 수량은 0보다 커야 합니다. quantity=" + addQuantity);
        }
        long total = (long) quantity + addQuantity;
        if (total > Integer.MAX_VALUE) {
            throw new IllegalStateException("보유 수량이 허용 범위를 넘습니다.");
        }
        BigInteger cost = BigInteger.valueOf(price).multiply(BigInteger.valueOf(quantity))
                .add(BigInteger.valueOf(tradePrice).multiply(BigInteger.valueOf(addQuantity)));
        price = new BigDecimal(cost)
                .divide(BigDecimal.valueOf(total), 0, RoundingMode.HALF_UP).longValueExact();
        quantity = (int) total;
    }

    /** 매도 체결. 평균 매입단가는 바뀌지 않는다. */
    public void subtractQuantity(int subtractQuantity) {
        if (subtractQuantity <= 0 || subtractQuantity > quantity) {
            throw new IllegalStateException("매도 수량이 보유 수량을 넘습니다. holding=" + quantity
                    + ", sell=" + subtractQuantity);
        }
        quantity -= subtractQuantity;
    }
}
