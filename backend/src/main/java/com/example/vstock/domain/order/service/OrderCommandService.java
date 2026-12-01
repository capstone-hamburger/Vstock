package com.example.vstock.domain.order.service;

import com.example.vstock.domain.order.dto.CreateOrderRequest;
import com.example.vstock.domain.order.dto.OrderResponse;
import com.example.vstock.domain.order.entity.EngineSyncStatus;
import com.example.vstock.domain.order.entity.Order;
import com.example.vstock.domain.order.entity.OrderStatus;
import com.example.vstock.domain.order.entity.OrderType;
import com.example.vstock.domain.order.repository.OrderRepository;
import com.example.vstock.domain.stock.entity.Stock;
import com.example.vstock.domain.stock.repository.StockRepository;
import com.example.vstock.domain.user.entity.User;
import com.example.vstock.domain.user.repository.UserRepository;
import com.example.vstock.domain.userstock.repository.UserStockRepository;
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
    private final UserRepository userRepository;
    private final StockRepository stockRepository;
    private final UserStockRepository userStockRepository;

    // 회원 잠금 대기 중 확정된 주문도 예약 계산에 포함한다.
    /**
     * 예약 가능 여부를 확인하고 PENDING 주문을 저장한다.
     *
     * @param engineManaged true면 엔진 접수 대기({@code SUBMITTING})로 저장한다.
     */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public OrderResponse createOrder(Long userId, CreateOrderRequest request, boolean engineManaged) {
        User user = findUserForUpdate(userId);
        Stock stock = stockRepository.findById(request.getStockId())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "종목을 찾을 수 없습니다."));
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
            order.updateEngineSyncToSubmitting();
        }
        return OrderResponse.from(orderRepository.save(order));
    }

    /** 엔진 연동을 끈 상태의 취소. DB에서 바로 취소한다. */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public OrderResponse deleteOrder(Long userId, Long orderId) {
        User user = findUserForUpdate(userId);
        Order order = orderRepository.findByOrderIdAndUser(orderId, user)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "주문을 찾을 수 없습니다."));
        try {
            order.updateStatusToCanceled();
        } catch (IllegalStateException e) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, e.getMessage());
        }
        return OrderResponse.from(order);
    }

    /**
     * 본인 주문인지 확인하고 엔진 취소 대기({@code CANCELING})로 바꾼다. 상태와 예약은 엔진 결과가 올 때까지 그대로다.
     */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Order updateOrderToCanceling(Long userId, Long orderId) {
        User user = findUserForUpdate(userId);
        Order order = orderRepository.findByOrderIdAndUser(orderId, user)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "주문을 찾을 수 없습니다."));
        try {
            order.updateEngineSyncToCanceling();
        } catch (IllegalStateException e) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, e.getMessage());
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

    /** 엔진에 보내지 못한 신규 주문을 거절로 바꿔 예약을 푼다. */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void updateOrderToRejected(Long orderId) {
        Order order = findOrderForUpdate(orderId);
        if (order.getStatus() == OrderStatus.PENDING && order.getEngineSyncStatus() == EngineSyncStatus.SUBMITTING) {
            order.updateStatusToRejected();
        }
    }

    public OrderResponse findOrder(Long orderId) {
        return OrderResponse.from(orderRepository.findById(orderId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "주문을 찾을 수 없습니다.")));
    }

    public Order findOrderById(Long orderId) {
        return orderRepository.findById(orderId)
                .orElseThrow(() -> new IllegalArgumentException("주문이 없습니다. orderId=" + orderId));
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
