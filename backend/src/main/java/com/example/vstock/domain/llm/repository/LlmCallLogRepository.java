package com.example.vstock.domain.llm.repository;

import com.example.vstock.domain.llm.entity.LlmCallLog;
import org.springframework.data.jpa.repository.JpaRepository;

public interface LlmCallLogRepository extends JpaRepository<LlmCallLog, Long> {
}
