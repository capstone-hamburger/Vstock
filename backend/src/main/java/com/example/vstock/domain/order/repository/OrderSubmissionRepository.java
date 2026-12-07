package com.example.vstock.domain.order.repository;

import com.example.vstock.domain.order.entity.OrderSubmission;
import jakarta.persistence.LockModeType;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface OrderSubmissionRepository extends JpaRepository<OrderSubmission, Long> {

    Optional<OrderSubmission> findByUserIdAndIdempotencyKey(Long userId, byte[] idempotencyKey);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select s from OrderSubmission s where s.orderSubmissionId = :id")
    Optional<OrderSubmission> findByOrderSubmissionIdForUpdate(@Param("id") Long id);
}
