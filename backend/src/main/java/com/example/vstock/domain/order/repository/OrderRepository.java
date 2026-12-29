package com.example.vstock.domain.order.repository;

import com.example.vstock.domain.order.dto.OrderBookLevel;
import com.example.vstock.domain.order.entity.EngineSyncStatus;
import com.example.vstock.domain.order.entity.Order;
import com.example.vstock.domain.order.entity.OrderStatus;
import com.example.vstock.domain.order.entity.OrderType;
import com.example.vstock.domain.user.entity.User;
import jakarta.persistence.LockModeType;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface OrderRepository extends JpaRepository<Order, Long> {

    @Query("""
            select o from Order o join fetch o.stock
            where o.user.userId = :userId and o.traderType = com.example.vstock.domain.order.entity.TraderType.USER
              and o.status in :statuses
              and (:stockId is null or o.stock.stockId = :stockId)
              and (:cursor is null or o.orderId < :cursor)
            order by o.orderId desc
            """)
    List<Order> findUserOrders(@Param("userId") Long userId, @Param("statuses") Collection<OrderStatus> statuses,
                               @Param("stockId") Long stockId, @Param("cursor") Long cursor, Pageable pageable);

    @Query("""
            select count(o) > 0 from Order o
            where o.orderId = :orderId and o.user.userId = :userId
              and o.traderType = com.example.vstock.domain.order.entity.TraderType.USER
            """)
    boolean findUserOrderPresent(@Param("userId") Long userId, @Param("orderId") Long orderId);

    List<Order> findAllByUserAndTypeAndStatus(User user, OrderType type, OrderStatus status);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    Optional<Order> findByOrderIdAndUser(Long orderId, User user);

    /** 잠그기 전에 주문자(회원)만 확인한다. 엔티티를 읽지 않아 잠근 뒤 오래된 값을 쓰지 않는다. */
    @Query("select distinct o.user.userId from Order o where o.orderId in :orderIds and o.user is not null")
    List<Long> findUserIdsByOrderIds(@Param("orderIds") Collection<Long> orderIds);

    /** 주문 ID 오름차순으로 잠근다. 여러 주문을 잠글 때는 항상 회원을 먼저, 그다음 주문을 잠근다. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select o from Order o where o.orderId in :orderIds order by o.orderId asc")
    List<Order> findAllByOrderIdsForUpdate(@Param("orderIds") Collection<Long> orderIds);

    /** 엔진 재연결 후 다시 맞출 주문. 주문 ID 오름차순(접수 순서)이다. */
    @Query("""
            select o from Order o
            where o.stock.stockId = :stockId and o.status = :status and o.engineSyncStatus in :syncStatuses
            order by o.orderId asc
            """)
    List<Order> findAllForEngineRecovery(@Param("stockId") Long stockId, @Param("status") OrderStatus status,
                                         @Param("syncStatuses") Collection<EngineSyncStatus> syncStatuses);

    @Query("""
            select count(o) > 0 from Order o
            where o.stock.stockId = :stockId and o.engineSyncStatus = :syncStatus
            """)
    boolean findEngineSyncStatusPresent(@Param("stockId") Long stockId,
                                        @Param("syncStatus") EngineSyncStatus syncStatus);

    /** 지금 취소를 보낼 수 있는 회원 미체결 주문(엔진 접수 완료 또는 DB 전용). 주문 ID 오름차순이다. */
    @Query("""
            select new com.example.vstock.domain.order.repository.CancelableUserOrder(o.orderId, o.user.userId, o.price)
            from Order o
            where o.stock.stockId = :stockId
              and o.traderType = com.example.vstock.domain.order.entity.TraderType.USER
              and o.status = com.example.vstock.domain.order.entity.OrderStatus.PENDING
              and (o.engineSyncStatus is null
                   or o.engineSyncStatus = com.example.vstock.domain.order.entity.EngineSyncStatus.SYNCED)
            order by o.orderId asc
            """)
    List<CancelableUserOrder> findCancelableUserOrders(@Param("stockId") Long stockId);

    /** 지금 취소를 보낼 수 있는 봇 미체결 주문(엔진 접수 완료 또는 DB 전용). 주문 ID 오름차순이다. */
    @Query("""
            select o.orderId from Order o
            where o.stock.stockId = :stockId
              and o.traderType = com.example.vstock.domain.order.entity.TraderType.BOT
              and o.status = com.example.vstock.domain.order.entity.OrderStatus.PENDING
              and (o.engineSyncStatus is null
                   or o.engineSyncStatus = com.example.vstock.domain.order.entity.EngineSyncStatus.SYNCED)
            order by o.orderId asc
            """)
    List<Long> findCancelableBotOrderIds(@Param("stockId") Long stockId);

    @Modifying
    @Query("""
            update Order o set o.engineSyncStatus = :target
            where o.stock.stockId = :stockId and o.engineSyncStatus in :sources
            """)
    int updateEngineSyncStatus(@Param("stockId") Long stockId,
                               @Param("sources") Collection<EngineSyncStatus> sources,
                               @Param("target") EngineSyncStatus target);

    /** 회원의 주문 중 type·status인 주문의 남은 수량을 종목별로 더한다. */
    @Query("""
            select new com.example.vstock.domain.order.repository.ReservedQuantity(
                o.stock.stockId, sum(o.quantity - o.filledQuantity))
            from Order o
            where o.user.userId = :userId and o.type = :type and o.status = :status
            group by o.stock.stockId
            """)
    List<ReservedQuantity> sumRemainingQuantityByStock(@Param("userId") Long userId, @Param("type") OrderType type,
                                                       @Param("status") OrderStatus status);

    /** 회원의 주문 중 type·status인 주문의 가격 × 남은 수량 합계. 없으면 0. */
    @Query("""
            select coalesce(sum(o.price * (o.quantity - o.filledQuantity)), 0L)
            from Order o
            where o.user.userId = :userId and o.type = :type and o.status = :status
            """)
    long sumReservedAmount(@Param("userId") Long userId, @Param("type") OrderType type,
                           @Param("status") OrderStatus status);

    /** 매도 호가: 가격 오름차순으로 가격별 남은 수량 합계. */
    @Query("""
            select new com.example.vstock.domain.order.dto.OrderBookLevel(o.price, sum(o.quantity - o.filledQuantity))
            from Order o
            where o.stock.stockId = :stockId and o.type = :type and o.status = :status
            group by o.price
            order by o.price asc
            """)
    List<OrderBookLevel> findAskLevels(@Param("stockId") Long stockId,
            @Param("type") OrderType type, @Param("status") OrderStatus status, Pageable pageable);

    /** 매수 호가: 가격 내림차순으로 가격별 남은 수량 합계. */
    @Query("""
            select new com.example.vstock.domain.order.dto.OrderBookLevel(o.price, sum(o.quantity - o.filledQuantity))
            from Order o
            where o.stock.stockId = :stockId and o.type = :type and o.status = :status
            group by o.price
            order by o.price desc
            """)
    List<OrderBookLevel> findBidLevels(@Param("stockId") Long stockId,
            @Param("type") OrderType type, @Param("status") OrderStatus status, Pageable pageable);

    /** 회원 주문을 종목과 함께 주문 ID 오름차순으로. 봇 주문은 빠진다. */
    @Query("""
            select o from Order o join fetch o.stock
            where o.orderId in :orderIds and o.user is not null
            order by o.orderId asc
            """)
    List<Order> findUserOrdersByIds(@Param("orderIds") Collection<Long> orderIds);
}
