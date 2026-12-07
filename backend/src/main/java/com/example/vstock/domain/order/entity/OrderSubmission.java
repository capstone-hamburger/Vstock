package com.example.vstock.domain.order.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.OneToOne;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

/** 같은 회원과 키의 첫 주문 결과를 이후 체결·취소와 별도로 보관한다. */
@Entity
@Table(name = "order_submissions", uniqueConstraints = @UniqueConstraint(
        name = "uk_order_submissions_user_key", columnNames = {"user_id", "idempotency_key"}))
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class OrderSubmission {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long orderSubmissionId;

    @Column(name = "user_id", nullable = false)
    private Long userId;

    @Column(name = "idempotency_key", nullable = false, columnDefinition = "VARBINARY(128)")
    private byte[] idempotencyKey;

    @OneToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "order_id")
    private Order order;

    @Enumerated(EnumType.STRING)
    @Column(columnDefinition = "VARCHAR(30)")
    private OrderStatus responseStatus;

    private Integer responseFilledQuantity;
    private Integer failureStatus;
    private String failureReason;

    public OrderSubmission(Long userId, byte[] idempotencyKey) {
        this.userId = userId;
        this.idempotencyKey = idempotencyKey;
    }

    public void updateOrder(Order order) {
        this.order = order;
    }

    public void updateFailureResponse(int status, String reason) {
        failureStatus = status;
        failureReason = reason;
    }

    public void updateOrderResponse() {
        responseStatus = order.getStatus();
        responseFilledQuantity = order.getFilledQuantity();
    }

    public boolean hasResponse() {
        return responseStatus != null || failureStatus != null;
    }
}
