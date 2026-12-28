package com.example.vstock.domain.order.service;

import com.example.vstock.domain.bot.service.BotHoldingService;
import com.example.vstock.domain.order.dto.CreateOrderRequest;
import com.example.vstock.domain.order.dto.OrderResponse;
import com.example.vstock.domain.order.entity.EngineSyncStatus;
import com.example.vstock.domain.order.entity.Order;
import com.example.vstock.domain.order.entity.OrderStatus;
import com.example.vstock.domain.order.entity.OrderSubmission;
import com.example.vstock.domain.order.entity.OrderType;
import com.example.vstock.domain.order.repository.OrderRepository;
import com.example.vstock.domain.order.repository.OrderSubmissionRepository;
import com.example.vstock.domain.stock.entity.Stock;
import com.example.vstock.domain.stock.repository.StockRepository;
import com.example.vstock.domain.user.entity.User;
import com.example.vstock.domain.user.repository.UserRepository;
import com.example.vstock.domain.userstock.repository.UserStockRepository;
import com.example.vstock.global.common.MarketRules;
import java.nio.charset.StandardCharsets;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
/**
 * 주문의 DB 단계. 엔진 호출은 이 트랜잭션 밖({@link OrderService})에서 한다. 엔진 응답을 기다리는 동안
 * 회원 행 잠금을 잡고 있지 않기 위해서다.
 */
public class OrderCommandService {

    private final OrderRepository orderRepository;
    private final OrderSubmissionRepository orderSubmissionRepository;
    private final UserRepository userRepository;
    private final StockRepository stockRepository;
    private final UserStockRepository userStockRepository;
    private final BotHoldingService botHoldingService;
    private final MarketRules marketRules;

    // 회원 잠금 대기 중 확정된 주문도 예약 계산에 포함한다.
    /**
     * 예약 가능 여부를 확인하고 PENDING 주문을 저장한다.
     *
     * @param engineManaged true면 엔진 전송 대기({@code QUEUED})로 저장한다.
     */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public OrderResponse createOrder(Long userId, CreateOrderRequest request, boolean engineManaged) {
        return OrderResponse.from(createOrder(findUserForUpdate(userId), request, engineManaged));
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    OrderAttempt createOrderSubmission(Long userId, CreateOrderRequest request, String key,
                                       boolean engineManaged, boolean engineReady) {
        User user = findUserForUpdate(userId);
        byte[] keyBytes = key.getBytes(StandardCharsets.US_ASCII);
        var existing = orderSubmissionRepository.findByUserIdAndIdempotencyKey(userId, keyBytes);
        if (existing.isPresent()) {
            return new OrderAttempt(existing.get().getOrderSubmissionId(), null);
        }

        OrderSubmission submission = new OrderSubmission(userId, keyBytes);
        Long newOrderId = null;
        try {
            if (engineManaged && !engineReady) {
                throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "체결 엔진에 연결되지 않았습니다.");
            }
            Order order = createOrder(user, request, engineManaged);
            submission.updateOrder(order);
            newOrderId = order.getOrderId();
        } catch (ResponseStatusException e) {
            submission.updateFailureResponse(e.getStatusCode().value(), e.getReason());
        }
        return new OrderAttempt(orderSubmissionRepository.save(submission).getOrderSubmissionId(), newOrderId);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    OrderOutcome updateOrderSubmissionResponse(Long submissionId, ResponseStatusException failure) {
        OrderSubmission submission = orderSubmissionRepository.findByOrderSubmissionIdForUpdate(submissionId).orElseThrow();
        if (!submission.hasResponse()) {
            if (failure == null) {
                submission.updateOrderResponse();
            } else {
                submission.updateFailureResponse(failure.getStatusCode().value(), failure.getReason());
            }
        }
        if (submission.getFailureStatus() != null) {
            return new OrderOutcome(null, submission.getFailureStatus(), submission.getFailureReason());
        }
        return new OrderOutcome(OrderResponse.from(submission.getOrder(), submission.getResponseStatus(),
                submission.getResponseFilledQuantity()), null, null);
    }

    record OrderAttempt(Long submissionId, Long newOrderId) { }

    public record OrderOutcome(OrderResponse response, Integer failureStatus, String failureReason) { }

    private Order createOrder(User user, CreateOrderRequest request, boolean engineManaged) {
        Stock stock = stockRepository.findById(request.getStockId())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "종목을 찾을 수 없습니다."));
        validatePrice(stock, request.getPrice());
        Order order;
        try {
            order = Order.ofUser(user, stock, request.getType(), request.getQuantity(), request.getPrice());
        } catch (IllegalArgumentException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, e.getMessage());
        }

        long reserved = findReservedAmount(user, stock, order.getType());
        if (order.getType() == OrderType.BUY) {
            long amount = Math.multiplyExact(order.getPrice(), (long) order.getQuantity());
            if (reserved > user.getBalance() || amount > user.getBalance() - reserved) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "주문 가능한 잔고가 부족합니다.");
            }
        } else {
            int quantity = userStockRepository.findByUserAndStock(user, stock)
                    .map(holding -> holding.getQuantity()).orElse(0);
            if (reserved > quantity || order.getQuantity() > quantity - reserved) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "매도 가능한 주식 수량이 부족합니다.");
            }
        }

        if (engineManaged) {
            order.updateEngineSyncToQueued();
        }
        return orderRepository.save(order);
    }

    /**
     * 회원 주문 가격은 호가 단위의 배수이고 그날 가격제한폭(기준가 ±30%) 안이어야 한다. 봇 주문과 같은 규칙이다.
     * 범위 밖 주문이 호가창에 걸리면 그 주문 가격으로 범위 밖 체결이 생기고, 봇이 따라가지 못해 시장이 멈춘다.
     */
    private void validatePrice(Stock stock, Long price) {
        if (price == null || price <= 0) {
            return; // 형식 오류는 Order가 거절한다
        }
        if (!marketRules.isOnTick(price)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "주문 가격은 호가 단위(" + marketRules.tickSize() + "원)의 배수여야 합니다.");
        }
        long basePrice = stock.getBasePrice();
        if (!marketRules.isWithinPriceLimit(price, basePrice)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "주문 가격은 가격제한폭("
                    + marketRules.lowerLimit(basePrice) + "~" + marketRules.upperLimit(basePrice) + "원) 안이어야 합니다.");
        }
    }

    /** DB 전용 주문만 즉시 취소하고 엔진 주문은 취소 응답까지 예약을 유지한다. */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Order deleteOrder(Long userId, Long orderId, boolean engineReady) {
        User user = findUserForUpdate(userId);
        Order order = orderRepository.findByOrderIdAndUser(orderId, user)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "주문을 찾을 수 없습니다."));
        try {
            if (order.getEngineSyncStatus() == null) {
                order.updateStatusToCanceled();
            } else if (!engineReady) {
                throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "체결 엔진에 연결되지 않았습니다.");
            } else {
                order.updateEngineSyncToCanceling();
            }
        } catch (IllegalStateException e) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, e.getMessage());
        }
        return order;
    }

    /**
     * 봇 주문 취소의 DB 단계. 회원 취소({@link #deleteOrder})와 같은 규칙이다. DB 전용 주문은 바로 취소하고 예약을
     * 반환하며, 엔진 주문은 취소 응답까지 상태와 예약을 유지한다.
     *
     * @throws IllegalArgumentException 봇 주문이 아니면
     * @throws IllegalStateException    엔진이 준비되지 않았거나 취소할 수 없는 상태면
     */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Order deleteBotOrder(Long orderId, boolean engineReady) {
        Order order = findOrderForUpdate(orderId);
        if (order.isUserOrder()) {
            throw new IllegalArgumentException("봇 주문이 아닙니다. orderId=" + orderId);
        }
        if (order.getEngineSyncStatus() == null) {
            int remaining = order.getRemainingQuantity();
            order.updateStatusToCanceled();
            botHoldingService.releaseReservation(order, remaining);
        } else if (!engineReady) {
            throw new IllegalStateException("체결 엔진에 연결되지 않았습니다.");
        } else {
            order.updateEngineSyncToCanceling();
        }
        return order;
    }

    /** 엔진에 보내지 못한 취소 요청을 되돌린다. */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void updateOrderToCancelNotSent(Long orderId) {
        Order order = findOrderForUpdate(orderId);
        if (order.getEngineSyncStatus() == EngineSyncStatus.CANCELING) {
            order.updateEngineSyncToSynced();
        }
    }

    /** 전송할 주문을 잠가 현재 상태를 확인하고, 결과 유실을 감지할 수 있게 전송 전에 기록한다. */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Order updateOrderForDispatch(Long orderId, EngineSyncStatus expected) {
        Order order = findOrderForUpdate(orderId);
        if (order.getStatus() != OrderStatus.PENDING || order.getEngineSyncStatus() != expected) {
            return null;
        }
        if (expected == EngineSyncStatus.QUEUED) {
            order.updateEngineSyncToSubmitting();
        } else {
            order.updateEngineSyncToReplaying();
        }
        return order;
    }

    /** 엔진 클라이언트가 전송하지 않았음을 확인한 경우에만 호출한다. */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void updateUnsentOrder(Long orderId) {
        Order order = findOrderForUpdate(orderId);
        if (order.getEngineSyncStatus() == EngineSyncStatus.SUBMITTING) {
            order.updateStatusToRejected();
            botHoldingService.releaseReservation(order, order.getQuantity());
        } else if (order.getEngineSyncStatus() == EngineSyncStatus.REPLAYING) {
            order.updateEngineSyncToSynced();
        }
    }

    @Transactional
    public boolean updateUnconfirmedOrders(Long stockId) {
        orderRepository.updateEngineSyncStatus(stockId,
                List.of(EngineSyncStatus.SUBMITTING, EngineSyncStatus.REPLAYING, EngineSyncStatus.CANCELING),
                EngineSyncStatus.RECONCILE_REQUIRED);
        return orderRepository.findEngineSyncStatusPresent(stockId, EngineSyncStatus.RECONCILE_REQUIRED);
    }

    public OrderResponse findOrder(Long orderId) {
        return OrderResponse.from(orderRepository.findById(orderId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "주문을 찾을 수 없습니다.")));
    }

    public Order findOrderById(Long orderId) {
        return orderRepository.findById(orderId)
                .orElseThrow(() -> new IllegalArgumentException("주문이 없습니다. orderId=" + orderId));
    }

    public long findOwnedOrderStockId(Long userId, Long orderId) {
        return orderRepository.findById(orderId)
                .filter(order -> order.isUserOrder() && userId.equals(order.getUser().getUserId()))
                .map(order -> order.getStock().getStockId())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "주문을 찾을 수 없습니다."));
    }

    // 회원 주문이면 회원을 먼저 잠가 다른 경로와 잠금 순서를 맞춘다.
    private Order findOrderForUpdate(Long orderId) {
        List<Long> userIds = orderRepository.findUserIdsByOrderIds(List.of(orderId));
        if (!userIds.isEmpty()) {
            userRepository.findAllByUserIdsForUpdate(userIds);
        }
        return orderRepository.findAllByOrderIdsForUpdate(List.of(orderId)).stream().findFirst()
                .orElseThrow(() -> new IllegalArgumentException("주문이 없습니다. orderId=" + orderId));
    }

    private User findUserForUpdate(Long userId) {
        return userRepository.findByUserIdForUpdate(userId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "회원을 찾을 수 없습니다."));
    }

    private long findReservedAmount(User user, Stock stock, OrderType type) {
        long reserved = 0;
        for (Order order : orderRepository.findAllByUserAndTypeAndStatus(user, type, OrderStatus.PENDING)) {
            long remaining = (long) order.getQuantity() - order.getFilledQuantity();
            if (type == OrderType.BUY) {
                reserved = Math.addExact(reserved, Math.multiplyExact(order.getPrice(), remaining));
            } else if (order.getStock().getStockId().equals(stock.getStockId())) {
                reserved = Math.addExact(reserved, remaining);
            }
        }
        return reserved;
    }
}
