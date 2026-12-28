package com.example.vstock.domain.llm.repository;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.vstock.domain.llm.entity.LlmCallLog;
import com.example.vstock.domain.llm.entity.LlmCallType;
import com.example.vstock.domain.llm.entity.LlmValidationResult;
import com.example.vstock.support.RepositoryTestSupport;
import java.time.LocalDateTime;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

class LlmCallLogRepositoryTest extends RepositoryTestSupport {

    @Autowired
    private LlmCallLogRepository repository;

    @Test
    void 기간_안에_반영된_호출이_있는지_확인한다() {
        LocalDateTime start = LocalDateTime.now().minusMinutes(1);
        LocalDateTime end = LocalDateTime.now().plusMinutes(1);
        repository.save(new LlmCallLog(LlmCallType.ANNUAL_EVENT_SCHEDULE, "{}", null, LlmValidationResult.FAIL_FORMAT,
                false));
        flushAndClear();

        assertThat(repository.existsByCallTypeAndAppliedTrueAndCreatedAtGreaterThanEqualAndCreatedAtLessThan(
                LlmCallType.ANNUAL_EVENT_SCHEDULE, start, end)).isFalse();

        LlmCallLog saved = repository.save(new LlmCallLog(LlmCallType.ANNUAL_EVENT_SCHEDULE, "{}", "{\"events\":[]}",
                LlmValidationResult.PASS, true));
        flushAndClear();

        assertThat(repository.findById(saved.getLlmCallLogId()).orElseThrow().getCreatedAt()).isNotNull();
        assertThat(repository.existsByCallTypeAndAppliedTrueAndCreatedAtGreaterThanEqualAndCreatedAtLessThan(
                LlmCallType.ANNUAL_EVENT_SCHEDULE, start, end)).isTrue();
        assertThat(repository.existsByCallTypeAndAppliedTrueAndCreatedAtGreaterThanEqualAndCreatedAtLessThan(
                LlmCallType.DAILY_EVENT_REACTION, start, end)).isFalse();
    }
}
