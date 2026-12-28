package com.example.vstock.domain.llm.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EntityListeners;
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
import org.springframework.data.annotation.CreatedDate;
import org.springframework.data.jpa.domain.support.AuditingEntityListener;

/**
 * LLM 호출 기록. 시도마다 한 행을 남긴다. 검증에 실패해 버린 응답도 applied=false로 남겨 원인을 추적한다.
 * 기록은 고치지 않으므로 updated_at이 없다.
 */
@Getter
@Entity
@Table(
        name = "llm_call_logs",
        indexes = @Index(name = "idx_llm_call_logs_call_type_created_at", columnList = "call_type, created_at")
)
@EntityListeners(AuditingEntityListener.class)
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class LlmCallLog {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long llmCallLogId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, columnDefinition = "VARCHAR(40)")
    private LlmCallType callType;

    @Column(nullable = false, columnDefinition = "LONGTEXT")
    private String prompt;

    // 호출 자체가 실패하면 null
    @Column(columnDefinition = "LONGTEXT")
    private String response;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, columnDefinition = "VARCHAR(20)")
    private LlmValidationResult validationResult;

    // 이 응답을 DB에 반영했는지
    @Column(nullable = false)
    private boolean applied;

    @CreatedDate
    @Column(nullable = false, updatable = false)
    private LocalDateTime createdAt;

    public LlmCallLog(LlmCallType callType, String prompt, String response, LlmValidationResult validationResult,
                      boolean applied) {
        this.callType = callType;
        this.prompt = prompt;
        this.response = response;
        this.validationResult = validationResult;
        this.applied = applied;
    }
}
