package com.example.vstock.domain.order.controller;

import com.example.vstock.domain.order.dto.CreateOrderRequest;
import com.example.vstock.domain.order.dto.FindOrderListResponse;
import com.example.vstock.domain.order.dto.FindTradeListResponse;
import com.example.vstock.domain.order.dto.OrderResponse;
import com.example.vstock.domain.order.entity.OrderStatus;
import com.example.vstock.domain.order.service.OrderService;
import com.example.vstock.global.security.CustomUserDetails;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import java.util.EnumSet;
import java.util.Map;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequiredArgsConstructor
public class OrderController {

    private static final int DEFAULT_ORDER_PAGE_SIZE = 20;
    private static final int MAX_ORDER_PAGE_SIZE = 100;

    private final OrderService orderService;

    @GetMapping("/users/me/orders")
    public FindOrderListResponse findMyOrders(@AuthenticationPrincipal CustomUserDetails userDetails,
                                              @RequestParam(required = false) String status,
                                              @RequestParam(required = false) String stockId,
                                              @RequestParam(required = false) String cursor,
                                              @RequestParam(required = false) String size) {
        Long requestedSize = findPositiveParameter(size, "size");
        if (requestedSize != null && requestedSize > MAX_ORDER_PAGE_SIZE) {
            throw new InvalidOrderFilterException("size는 1 이상 100 이하여야 합니다.");
        }
        return orderService.findOrders(userDetails.getUserId(), findOrderStatuses(status),
                findPositiveParameter(stockId, "stockId"), findPositiveParameter(cursor, "cursor"),
                requestedSize == null ? DEFAULT_ORDER_PAGE_SIZE : requestedSize.intValue());
    }

    @GetMapping("/users/me/orders/{orderId}/trades")
    public FindTradeListResponse findMyOrderTrades(@AuthenticationPrincipal CustomUserDetails userDetails,
                                                   @PathVariable Long orderId) {
        return orderService.findOrderTrades(userDetails.getUserId(), orderId);
    }

    @PostMapping("/orders")
    public ResponseEntity<?> createOrder(@AuthenticationPrincipal CustomUserDetails userDetails,
                                         @RequestHeader(name = "X-Expected-User-Id", required = false) String expectedUserId,
                                         @RequestHeader(name = "Idempotency-Key", required = false)
                                         @Pattern(regexp = "[A-Za-z0-9._~-]{1,128}") String idempotencyKey,
                                         @Valid @RequestBody CreateOrderRequest request) {
        requireExpectedUser(userDetails, expectedUserId);
        if (idempotencyKey == null) {
            return ResponseEntity.status(HttpStatus.CREATED).body(orderService.createOrder(userDetails.getUserId(), request));
        }
        var outcome = orderService.createIdempotentOrder(userDetails.getUserId(), request, idempotencyKey);
        if (outcome.failureStatus() != null) {
            return ResponseEntity.status(outcome.failureStatus()).body(Map.of("message", outcome.failureReason()));
        }
        return ResponseEntity.status(HttpStatus.CREATED).body(outcome.response());
    }

    @DeleteMapping("/orders/{orderId}")
    public OrderResponse deleteOrder(@AuthenticationPrincipal CustomUserDetails userDetails,
                                    @RequestHeader(name = "X-Expected-User-Id", required = false) String expectedUserId,
                                    @PathVariable @Positive Long orderId) {
        requireExpectedUser(userDetails, expectedUserId);
        return orderService.deleteOrder(userDetails.getUserId(), orderId);
    }

    private static Set<OrderStatus> findOrderStatuses(String status) {
        if (status == null) {
            return EnumSet.allOf(OrderStatus.class);
        }
        Set<OrderStatus> statuses = EnumSet.noneOf(OrderStatus.class);
        try {
            for (String value : status.split(",", -1)) {
                statuses.add(OrderStatus.valueOf(value));
            }
        } catch (IllegalArgumentException e) {
            throw new InvalidOrderFilterException("status는 PENDING, COMPLETE, CANCELED, REJECTED 중 하나 이상이어야 합니다.");
        }
        return statuses;
    }

    private static Long findPositiveParameter(String value, String name) {
        if (value == null) {
            return null;
        }
        try {
            if (value.matches("[0-9]+")) {
                long parsed = Long.parseLong(value);
                if (parsed > 0) {
                    return parsed;
                }
            }
        } catch (NumberFormatException e) {
            throw new InvalidOrderFilterException(name + " 값이 허용 범위를 벗어났습니다.");
        }
        throw new InvalidOrderFilterException(name + "는 양의 정수여야 합니다.");
    }

    private static void requireExpectedUser(CustomUserDetails userDetails, String expectedUserId) {
        if (expectedUserId != null && !userDetails.getUserId().toString().equals(expectedUserId)) {
            throw new UnexpectedUserException();
        }
    }

    @ExceptionHandler(UnexpectedUserException.class)
    @ResponseStatus(HttpStatus.CONFLICT)
    public Map<String, String> handleUnexpectedUser() {
        return Map.of("code", "USER_MISMATCH");
    }

    @ExceptionHandler(InvalidOrderFilterException.class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    public Map<String, String> handleInvalidOrderFilter(InvalidOrderFilterException e) {
        return Map.of("message", e.getMessage());
    }

    private static class UnexpectedUserException extends RuntimeException { }

    private static class InvalidOrderFilterException extends RuntimeException {
        InvalidOrderFilterException(String message) {
            super(message);
        }
    }
}
