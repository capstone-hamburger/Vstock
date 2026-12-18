package com.example.vstock.domain.order.controller;

import com.example.vstock.domain.order.dto.CreateOrderRequest;
import com.example.vstock.domain.order.dto.OrderResponse;
import com.example.vstock.domain.order.service.OrderService;
import com.example.vstock.global.security.CustomUserDetails;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/orders")
@RequiredArgsConstructor
public class OrderController {

    private final OrderService orderService;

    @PostMapping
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

    @DeleteMapping("/{orderId}")
    public OrderResponse deleteOrder(@AuthenticationPrincipal CustomUserDetails userDetails,
                                    @RequestHeader(name = "X-Expected-User-Id", required = false) String expectedUserId,
                                    @PathVariable @Positive Long orderId) {
        requireExpectedUser(userDetails, expectedUserId);
        return orderService.deleteOrder(userDetails.getUserId(), orderId);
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

    private static class UnexpectedUserException extends RuntimeException { }
}
