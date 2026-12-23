package com.example.vstock.domain.order.service;

import com.example.vstock.domain.bot.entity.Persona;
import com.example.vstock.domain.bot.service.BotHoldingService;
import com.example.vstock.domain.order.entity.EngineSyncStatus;
import com.example.vstock.domain.order.entity.Order;
import com.example.vstock.domain.order.entity.OrderStatus;
import com.example.vstock.domain.order.entity.OrderType;
import com.example.vstock.domain.order.repository.OrderRepository;
import com.example.vstock.domain.stock.entity.Stock;
import com.example.vstock.domain.stock.event.TradeEvent;
import com.example.vstock.domain.trade.entity.Trade;
import com.example.vstock.domain.trade.event.TradeSettledEvent;
import com.example.vstock.domain.trade.repository.TradeRepository;
import com.example.vstock.domain.user.entity.User;
import com.example.vstock.global.log.TradeLog;
import com.example.vstock.domain.user.repository.UserRepository;
import com.example.vstock.domain.userstock.entity.UserStock;
import com.example.vstock.domain.userstock.repository.UserStockRepository;
import com.example.vstock.infra.engine.EngineJsonCodec;
import com.example.vstock.infra.engine.EngineProtocolException;
import com.example.vstock.infra.engine.dto.EngineCancelResult;
import com.example.vstock.infra.engine.dto.EngineErrorReply;
import com.example.vstock.infra.engine.dto.EngineOrderResult;
import com.example.vstock.infra.engine.dto.EngineReply;
import com.example.vstock.infra.engine.dto.EngineTrade;
import com.example.vstock.infra.engine.entity.EngineRequestType;
import com.example.vstock.infra.engine.entity.EngineResult;
import com.example.vstock.infra.engine.repository.EngineResultRepository;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 수신함에 저장된 엔진 응답 하나를 DB 트랜잭션 하나로 반영한다.
 *
 * <ul>
 *   <li>체결: {@link Trade} 저장, 매수·매도 주문의 {@code filledQuantity}·상태, 회원 잔고·보유 주식</li>
 *   <li>주문 접수·거절, 취소 확정</li>
 * </ul>
 *
 * <p><b>멱등성</b>: 수신함 행을 먼저 잠그고 {@code processed}를 확인한다. 체결마다
 * (engineSessionId, engineTradeId)가 이미 있으면 건너뛰고, 고유 제약이 마지막으로 막는다. 건너뛴 체결은
 * {@link TradeEvent}도 발행하지 않아 시세·거래량이 두 번 반영되지 않는다.
 *
 * <p><b>잠금 순서</b>: 수신함 행 → 회원(ID 오름차순) → 주문(ID 오름차순). 주문 접수·취소 API도
 * 회원 → 주문 순서로 잠그므로 교착이 생기지 않는다.
 *
 * <p><b>봇</b>: 봇은 무제한 자금 모델이라 잔고는 바꾸지 않는다. 보유 주식은 페르소나별 풀이라
 * {@link BotHoldingService}로 체결·취소 확정·거절을 반영한다(주문 잠금 뒤 보유 행 잠금).
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class OrderSettlementService {

    private final EngineResultRepository engineResultRepository;
    private final OrderRepository orderRepository;
    private final UserRepository userRepository;
    private final UserStockRepository userStockRepository;
    private final TradeRepository tradeRepository;
    private final BotHoldingService botHoldingService;
    private final EngineJsonCodec codec;
    private final ApplicationEventPublisher events;
    private final Clock clock;

    /**
     * @return 결과를 알 수 없는 응답({@code INTERNAL_ERROR})이라 다시 맞춰야 하면 true
     */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public boolean updateOrdersByEngineResult(Long engineResultId) {
        EngineResult inbox = engineResultRepository.findByIdForUpdate(engineResultId)
                .orElseThrow(() -> new IllegalArgumentException("수신함 행이 없습니다. id=" + engineResultId));
        if (inbox.isProcessed()) {
            return false;
        }
        if (engineResultRepository.findEarlierUnprocessedPresent(inbox.getStockId(), engineResultId)) {
            throw new IllegalStateException("같은 종목의 선행 엔진 응답이 미처리 상태입니다.");
        }
        EngineReply reply = codec.parseReply(inbox.getPayload())
                .orElseThrow(() -> new EngineProtocolException("요청과 짝이 없는 메시지입니다."));

        boolean needsResync = switch (reply) {
            case EngineOrderResult result when inbox.getRequestType() == EngineRequestType.ORDER ->
                    applyOrderResult(inbox, result);
            case EngineCancelResult result when inbox.getRequestType() == EngineRequestType.CANCEL ->
                    applyCancelResult(inbox, result);
            case EngineErrorReply error -> applyError(inbox, error);
            default -> throw new EngineProtocolException(
                    "요청 종류와 응답이 맞지 않습니다. type=" + inbox.getRequestType() + ", reply=" + reply);
        };
        inbox.updateToProcessed(LocalDateTime.now(clock));
        return needsResync;
    }

    private boolean applyOrderResult(EngineResult inbox, EngineOrderResult result) {
        requireSameOrder(inbox, result.orderId(), result.stockId());
        Set<Long> orderIds = new TreeSet<>();
        orderIds.add(inbox.getOrderId());
        for (EngineTrade trade : result.trades()) {
            orderIds.add(trade.buyOrderId());
            orderIds.add(trade.sellOrderId());
        }
        Locked locked = lock(orderIds);
        Order order = locked.order(inbox.getOrderId());

        if (!result.accepted()) {
            if (EngineOrderResult.DUPLICATE_ORDER_ID.equals(result.rejectionReason())) {
                // 빈 호가창에만 재적재하므로 중복 ID는 이미 취소·체결된 주문일 수 있다.
                log.error("엔진 주문 ID 중복, 잔량 확인 필요 orderId={}", order.getOrderId());
                order.updateEngineSyncToReconcileRequired();
                return true;
            }
            rejectOrUnresolved(order, "엔진 거절: " + result.rejectionReason());
            return order.getEngineSyncStatus() == EngineSyncStatus.RECONCILE_REQUIRED;
        }

        if (order.getEngineSyncStatus() == EngineSyncStatus.SUBMITTING
                || order.getEngineSyncStatus() == EngineSyncStatus.REPLAYING) {
            order.updateEngineSyncToSynced();
        }
        applyTrades(inbox, result, locked);
        return false;
    }

    private boolean applyCancelResult(EngineResult inbox, EngineCancelResult result) {
        requireSameOrder(inbox, result.orderId(), result.stockId());
        Order order = lock(Set.of(inbox.getOrderId())).order(inbox.getOrderId());

        if (result.success() && result.canceledQuantity() == order.getRemainingQuantity()) {
            boolean wasPending = order.getStatus() == OrderStatus.PENDING;
            int remaining = order.getRemainingQuantity();
            order.updateStatusToCanceledByEngine();
            if (wasPending) {
                botHoldingService.releaseReservation(order, remaining);
            }
        } else if (EngineCancelResult.ALREADY_FILLED.equals(result.failureReason())
                && order.getStatus() == OrderStatus.COMPLETE) {
            order.updateEngineSyncToSynced();
        } else {
            log.error("엔진 취소 결과를 확인해야 한다. orderId={} canceled={} remaining={} reason={}",
                    order.getOrderId(), result.canceledQuantity(), order.getRemainingQuantity(), result.failureReason());
            order.updateEngineSyncToReconcileRequired();
            return true;
        }
        return false;
    }

    private boolean applyError(EngineResult inbox, EngineErrorReply error) {
        Order order = lock(Set.of(inbox.getOrderId())).order(inbox.getOrderId());
        if (error.isAmbiguous()) {
            log.error("엔진 내부 오류로 처리 여부를 알 수 없다. orderId={} type={}",
                    order.getOrderId(), inbox.getRequestType());
            order.updateEngineSyncToReconcileRequired();
            return true;
        }
        if (inbox.getRequestType() == EngineRequestType.ORDER) {
            rejectOrUnresolved(order, "엔진 오류: " + error.code());
            return order.getEngineSyncStatus() == EngineSyncStatus.RECONCILE_REQUIRED;
        } else if (order.getEngineSyncStatus() == EngineSyncStatus.CANCELING) {
            // 형식 오류로 엔진이 취소를 처리하지 않았다. 취소 요청 전 상태로 되돌린다.
            log.error("엔진이 취소 요청을 처리하지 않았다. orderId={} code={}", order.getOrderId(), error.code());
            order.updateEngineSyncToSynced();
        }
        return false;
    }

    private void rejectOrUnresolved(Order order, String reason) {
        if (order.getEngineSyncStatus() == EngineSyncStatus.SUBMITTING && order.getFilledQuantity() == 0) {
            log.warn("주문을 거절 처리한다. orderId={} {}", order.getOrderId(), reason);
            order.updateStatusToRejected();
            botHoldingService.releaseReservation(order, order.getQuantity());
        } else if (order.getStatus() == OrderStatus.PENDING) {
            log.error("접수됐던 주문을 엔진이 다시 거절했다. orderId={} {}", order.getOrderId(), reason);
            order.updateEngineSyncToReconcileRequired();
        }
    }

    private void applyTrades(EngineResult inbox, EngineOrderResult result, Locked locked) {
        for (EngineTrade engineTrade : result.trades()) {
            String session = inbox.getEngineSessionId();
            if (tradeRepository.existsByEngineSessionIdAndEngineTradeId(session, engineTrade.tradeId())) {
                log.warn("이미 반영한 체결을 건너뛴다. session={} tradeId={}", session, engineTrade.tradeId());
                continue;
            }
            Order buy = locked.order(engineTrade.buyOrderId());
            Order sell = locked.order(engineTrade.sellOrderId());
            validateTrade(result.stockId(), engineTrade, buy, sell);

            int quantity = Math.toIntExact(engineTrade.quantity());
            long amount = Math.multiplyExact(engineTrade.price(), engineTrade.quantity());
            // 취소 확정 뒤 늦게 반영되는 매도 체결이면 봇 예약은 이미 풀려 있다
            boolean sellReserved = sell.getStatus() == OrderStatus.PENDING;
            buy.applyFill(quantity);
            sell.applyFill(quantity);
            botHoldingService.applyBuyFill(buy, quantity);
            botHoldingService.applySellFill(sell, quantity, sellReserved);
            Stock stock = buy.getStock();
            if (buy.isUserOrder()) {
                User buyer = locked.user(buy.getUser().getUserId());
                if (buyer.getBalance() < amount) {
                    throw new IllegalStateException("체결 금액이 매수 잔고를 넘습니다. userId=" + buyer.getUserId());
                }
                buyer.updateBalance(-amount);
                userStockRepository.findByUserAndStock(buyer, stock).ifPresentOrElse(
                        holding -> holding.addQuantity(quantity, engineTrade.price()),
                        () -> userStockRepository.save(new UserStock(buyer, stock, quantity, engineTrade.price())));
            }
            if (sell.isUserOrder()) {
                User seller = locked.user(sell.getUser().getUserId());
                seller.updateBalance(amount);
                UserStock holding = userStockRepository.findByUserAndStock(seller, stock)
                        .orElseThrow(() -> new IllegalStateException(
                                "매도 체결인데 보유 주식이 없습니다. userId=" + seller.getUserId()));
                holding.subtractQuantity(quantity);
                if (holding.getQuantity() == 0) {
                    userStockRepository.delete(holding);
                }
            }

            Instant executedAt = Instant.ofEpochMilli(engineTrade.executedAt());
            tradeRepository.save(Trade.of(stock, engineTrade.price(), engineTrade.quantity(), executedAt,
                    buy.getOrderId(), sell.getOrderId(), session, engineTrade.tradeId()));
            // 커밋된 뒤에 현재가·봉·소켓으로 이어진다. trades[] 순서대로 발행한다.
            events.publishEvent(new TradeEvent(stock.getStockId(), engineTrade.price(), engineTrade.quantity(),
                    executedAt));
            // 거래 로그·시장 검증 로그용. 누가 누구와 거래했는지를 담는다
            events.publishEvent(new TradeSettledEvent(engineTrade.tradeId(), stock.getStockId(), engineTrade.price(),
                    engineTrade.quantity(), executedAt, buy.getOrderId(), traderName(buy), botPersona(buy),
                    sell.getOrderId(), traderName(sell), botPersona(sell)));
        }
    }

    private static String traderName(Order order) {
        return order.isUserOrder() ? TradeLog.userName(order.getUser().getUserId()) : order.getBot().getName();
    }

    private static Persona botPersona(Order order) {
        return order.isUserOrder() ? null : order.getBot().getPersona();
    }

    private static void validateTrade(long stockId, EngineTrade trade, Order buy, Order sell) {
        if (buy.getType() != OrderType.BUY || sell.getType() != OrderType.SELL) {
            throw new IllegalStateException("체결의 매수·매도 주문 방향이 맞지 않습니다. tradeId=" + trade.tradeId());
        }
        if (!buy.getStock().getStockId().equals(stockId) || !sell.getStock().getStockId().equals(stockId)) {
            throw new IllegalStateException("체결 종목이 주문 종목과 다릅니다. tradeId=" + trade.tradeId());
        }
        if (trade.price() <= 0 || trade.quantity() <= 0
                || trade.price() > buy.getPrice() || trade.price() < sell.getPrice()) {
            throw new IllegalStateException("체결가·수량이 주문 조건을 벗어납니다. tradeId=" + trade.tradeId());
        }
    }

    private static void requireSameOrder(EngineResult inbox, long orderId, long stockId) {
        if (inbox.getOrderId() != orderId || inbox.getStockId() != stockId) {
            throw new EngineProtocolException("요청과 응답의 주문이 다릅니다. 요청=" + inbox.getOrderId()
                    + ", 응답=" + orderId);
        }
    }

    /** 회원(ID 오름차순) → 주문(ID 오름차순) 순서로 잠근다. */
    private Locked lock(Set<Long> orderIds) {
        Map<Long, User> users = new HashMap<>();
        List<Long> userIds = orderRepository.findUserIdsByOrderIds(orderIds).stream().sorted().toList();
        if (!userIds.isEmpty()) {
            for (User user : userRepository.findAllByUserIdsForUpdate(userIds)) {
                users.put(user.getUserId(), user);
            }
        }
        Map<Long, Order> orders = new HashMap<>();
        for (Order order : orderRepository.findAllByOrderIdsForUpdate(orderIds)) {
            orders.put(order.getOrderId(), order);
        }
        return new Locked(users, orders);
    }

    private record Locked(Map<Long, User> users, Map<Long, Order> orders) {

        Order order(long orderId) {
            Order order = orders.get(orderId);
            if (order == null) {
                throw new IllegalStateException("엔진 응답의 주문이 DB에 없습니다. orderId=" + orderId);
            }
            return order;
        }

        User user(long userId) {
            User user = users.get(userId);
            if (user == null) {
                throw new IllegalStateException("잠그지 않은 회원입니다. userId=" + userId);
            }
            return user;
        }
    }
}
