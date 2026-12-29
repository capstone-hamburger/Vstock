package com.example.vstock.global.config;

import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.Optional;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.auditing.DateTimeProvider;
import org.springframework.data.jpa.repository.config.EnableJpaAuditing;

@Configuration
@EnableJpaAuditing(dateTimeProviderRef = "auditingDateTimeProvider")
public class JpaConfig {

    /**
     * createdAt·updatedAt 시각. MySQL DATETIME(6)이 저장하는 마이크로초까지만 남긴다.
     *
     * <p>Linux는 시계가 나노초까지 나와 그대로 두면 저장 전 응답(나노초)과 DB에서 다시 읽은 응답(MySQL이 반올림한
     * 마이크로초)이 달라진다. 예: 같은 멱등 키로 재시도한 주문 응답의 createdAt.
     */
    @Bean
    DateTimeProvider auditingDateTimeProvider() {
        return () -> Optional.of(LocalDateTime.now().truncatedTo(ChronoUnit.MICROS));
    }
}
