package com.example.vstock.domain.llm.repository;

import com.example.vstock.domain.llm.entity.LlmCallLog;
import com.example.vstock.domain.llm.entity.LlmCallType;
import java.time.LocalDateTime;
import org.springframework.data.jpa.repository.JpaRepository;

public interface LlmCallLogRepository extends JpaRepository<LlmCallLog, Long> {

    /** 기간 [from, to) 안에 반영된(applied) 호출이 있는지. 연간 일정을 한 해에 한 번만 만들 때 쓴다. */
    boolean existsByCallTypeAndAppliedTrueAndCreatedAtGreaterThanEqualAndCreatedAtLessThan(
            LlmCallType callType, LocalDateTime from, LocalDateTime to);
}
