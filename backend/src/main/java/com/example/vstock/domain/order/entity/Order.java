package com.example.vstock.domain.order.entity;

import com.example.vstock.domain.bot.entity.Bot;
import com.example.vstock.domain.stock.entity.Stock;
import com.example.vstock.domain.user.entity.User;
import com.example.vstock.global.common.BaseTimeEntity;
import jakarta.persistence.Column;
import com.example.vstock.domain.order.event.OrderChangeListener;
import jakarta.persistence.Entity;
import jakarta.persistence.EntityListeners;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.PrePersist;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

/**
 * 회원 주문과 봇 주문을 함께 저장한다. traderType에 따라 user 또는 bot 중 하나만 채워진다.
 *
 * <p>부분체결은 상태값을 따로 두지 않고 {@code PENDING + filledQuantity > 0}으로 표현한다. 엔진 명세도
 * 부분체결을 ERD 상태 {@code PENDING}으로 돌려주고, 예약 계산은 이미 잔량({@code quantity - filledQuantity})
 * 기준이다. 부분체결 후 취소된 주문은 {@code CANCELED + filledQuantity > 0}이다.
 *
 * <p>{@code engineSyncStatus}는 엔진과 DB의 동기화 단계다. 엔진 연동을 끈 상태로 만든 주문은 null이다.
 */
@Getter
@Entity
@Table(
        name = "orders",
        indexes = {
                @Index(name = "idx_orders_stock_id_status", columnList = "stock_id, status"),
                @Index(name = "idx_orders_stock_engine_sync", columnList = "stock_id, engine_sync_status"),
                @Index(name = "idx_orders_user_id", columnList = "user_id"),
                @Index(name = "idx_orders_bot_id", columnList = "bot_id")
        }
)
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@EntityListeners(OrderChangeListener.class)
public class Order extends BaseTimeEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long orderId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, columnDefinition = "VARCHAR(30)")
    private TraderType traderType;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "user_id")
    private User user;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "bot_id")
    private Bot bot;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "stock_id", nullable = false)
    private Stock stock;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, columnDefinition = "VARCHAR(30)")
    private OrderType type;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, columnDefinition = "VARCHAR(30)")
    private OrderStatus status;

    @Column(nullable = false)
    private int quantity;

    @Column(nullable = false)
    private int filledQuantity = 0;

    // 지정가
    @Column(nullable = false)
    private Long price;

    @Enumerated(EnumType.STRING)
    @Column(columnDefinition = "VARCHAR(30)")
    private EngineSyncStatus engineSyncStatus;

    private Order(TraderType traderType, User user, Bot bot, Stock stock,
                  OrderType type, int quantity, Long price) {
        this.traderType = traderType;
        this.user = user;
        this.bot = bot;
        this.stock = stock;
        this.type = type;
        this.status = OrderStatus.PENDING;
        this.quantity = quantity;
        this.price = price;
    }

    public static Order ofUser(User user, Stock stock, OrderType type, int quantity, Long price) {
        requireNonNull(user, "user");
        validateCommon(stock, type, quantity, price);
        return new Order(TraderType.USER, user, null, stock, type, quantity, price);
    }

    public static Order ofBot(Bot bot, Stock stock, OrderType type, int quantity, Long price) {
        requireNonNull(bot, "bot");
        validateCommon(stock, type, quantity, price);
        return new Order(TraderType.BOT, null, bot, stock, type, quantity, price);
    }

    @PrePersist
    private void validateTrader() {
        boolean valid = switch (traderType) {
            case USER -> user != null && bot == null;
            case BOT -> bot != null && user == null;
        };
        if (!valid) {
            throw new IllegalStateException(
                    "traderType과 주문자가 일치하지 않습니다. traderType=" + traderType);
        }
    }

    public void updateStatusToCanceled() {
        if (engineSyncStatus != null) {
            throw new IllegalStateException("엔진 관리 주문은 엔진 취소 결과가 필요합니다.");
        }
        if (status != OrderStatus.PENDING || quantity <= filledQuantity) {
            throw new IllegalStateException("취소 가능한 미체결 주문이 없습니다.");
        }
        status = OrderStatus.CANCELED;
    }

    public int getRemainingQuantity() {
        return quantity - filledQuantity;
    }

    public void updateEngineSyncToQueued() {
        engineSyncStatus = EngineSyncStatus.QUEUED;
    }

    /** 전송 직전 커밋한다. 재시작 시에는 엔진이 이미 처리했을 수 있다. */
    public void updateEngineSyncToSubmitting() {
        engineSyncStatus = EngineSyncStatus.SUBMITTING;
    }

    public void updateEngineSyncToReplaying() {
        engineSyncStatus = EngineSyncStatus.REPLAYING;
    }

    /** 엔진이 주문을 접수했다. 체결은 {@link #applyFill(int)}로 따로 반영한다. */
    public void updateEngineSyncToSynced() {
        engineSyncStatus = EngineSyncStatus.SYNCED;
    }

    /** 엔진이 접수를 거절했거나 엔진에 전달되지 않았다. 체결이 없었던 주문만 거절할 수 있다. */
    public void updateStatusToRejected() {
        if (status != OrderStatus.PENDING || filledQuantity > 0) {
            throw new IllegalStateException("체결이 있거나 끝난 주문은 거절 처리할 수 없습니다. status=" + status);
        }
        status = OrderStatus.REJECTED;
        engineSyncStatus = EngineSyncStatus.SYNCED;
    }

    /** 취소 요청을 엔진에 보내기 전에 호출한다. 엔진의 취소 결과가 올 때까지 상태와 예약은 그대로다. */
    public void updateEngineSyncToCanceling() {
        if (status != OrderStatus.PENDING || quantity <= filledQuantity) {
            throw new IllegalStateException("취소 가능한 미체결 주문이 없습니다.");
        }
        if (engineSyncStatus != EngineSyncStatus.SYNCED) {
            throw new IllegalStateException("엔진 접수 또는 취소 처리가 아직 끝나지 않은 주문입니다.");
        }
        engineSyncStatus = EngineSyncStatus.CANCELING;
    }

    /**
     * 엔진이 남은 수량의 취소를 확정했다. 이미 체결된 수량은 유지한다. 전량 체결로 끝난 주문이면
     * 상태를 바꾸지 않는다.
     */
    public void updateStatusToCanceledByEngine() {
        if (status == OrderStatus.PENDING) {
            status = OrderStatus.CANCELED;
        }
        engineSyncStatus = EngineSyncStatus.SYNCED;
    }

    /** 엔진 결과를 잃어 자동으로 맞출 수 없다. 상태가 PENDING이면 예약은 그대로 잡아 둔다. */
    public void updateEngineSyncToReconcileRequired() {
        engineSyncStatus = EngineSyncStatus.RECONCILE_REQUIRED;
    }

    /**
     * 체결 한 건을 반영한다. 전량 체결되면 COMPLETE가 된다. 취소 확정 뒤에 늦게 처리된 체결도
     * 반영하되 상태는 CANCELED로 둔다.
     */
    public void applyFill(int fillQuantity) {
        if (fillQuantity <= 0) {
            throw new IllegalArgumentException("체결 수량은 0보다 커야 합니다. quantity=" + fillQuantity);
        }
        if (status == OrderStatus.REJECTED) {
            throw new IllegalStateException("거절된 주문에는 체결을 반영할 수 없습니다. orderId=" + orderId);
        }
        if (fillQuantity > quantity - filledQuantity) {
            throw new IllegalStateException("체결 수량이 주문 잔량을 넘습니다. orderId=" + orderId
                    + ", remaining=" + (quantity - filledQuantity) + ", fill=" + fillQuantity);
        }
        filledQuantity += fillQuantity;
        if (filledQuantity == quantity && status == OrderStatus.PENDING) {
            status = OrderStatus.COMPLETE;
        }
    }

    public boolean isUserOrder() {
        return traderType == TraderType.USER;
    }

    private static void validateCommon(Stock stock, OrderType type, int quantity, Long price) {
        requireNonNull(stock, "stock");
        requireNonNull(type, "type");
        requireNonNull(price, "price");
        if (quantity <= 0 || price <= 0) {
            throw new IllegalArgumentException("주문 수량과 가격은 0보다 커야 합니다.");
        }
        try {
            Math.multiplyExact(price, (long) quantity);
        } catch (ArithmeticException e) {
            throw new IllegalArgumentException("주문 금액이 허용 범위를 초과했습니다.");
        }
    }

    private static void requireNonNull(Object value, String fieldName) {
        if (value == null) {
            throw new IllegalArgumentException(fieldName + "은(는) null일 수 없습니다.");
        }
    }
}
