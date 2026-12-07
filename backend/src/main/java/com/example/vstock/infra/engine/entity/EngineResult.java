package com.example.vstock.infra.engine.entity;

import com.example.vstock.global.common.BaseTimeEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;
import java.time.LocalDateTime;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

/**
 * 엔진 응답 수신함. 응답을 받으면 정산보다 먼저 원문을 짧은 트랜잭션으로 저장하고, 정산 트랜잭션이
 * 같은 행을 잠근 뒤 {@code processed=true}로 바꾼다. 정산이 실패하거나 서버가 그 사이에 꺼져도
 * 미처리 행을 다시 처리해 엔진에서 이미 일어난 체결을 잃지 않는다.
 */
@Getter
@Entity
@Table(name = "engine_results", indexes = @Index(name = "idx_engine_results_stock_processed",
        columnList = "stock_id, processed, engine_result_id"))
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class EngineResult extends BaseTimeEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long engineResultId;

    @Column(nullable = false, length = 64)
    private String engineSessionId;

    @Column(nullable = false)
    private Long stockId;

    @Column(nullable = false)
    private Long orderId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, columnDefinition = "VARCHAR(30)")
    private EngineRequestType requestType;

    @Column(nullable = false, columnDefinition = "MEDIUMTEXT")
    private String payload;

    @Column(nullable = false)
    private boolean processed;

    @Column(nullable = false)
    private int attempts;

    @Column(length = 500)
    private String lastError;

    private LocalDateTime processedAt;

    public EngineResult(String engineSessionId, Long stockId, Long orderId, EngineRequestType requestType,
                        String payload) {
        this.engineSessionId = engineSessionId;
        this.stockId = stockId;
        this.orderId = orderId;
        this.requestType = requestType;
        this.payload = payload;
    }

    public void updateToProcessed(LocalDateTime now) {
        processed = true;
        processedAt = now;
        attempts++;
    }

    public void updateFailure(String error) {
        attempts++;
        lastError = error == null ? null : error.substring(0, Math.min(error.length(), 500));
    }
}
