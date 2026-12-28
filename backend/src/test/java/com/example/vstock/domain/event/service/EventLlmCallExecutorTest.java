package com.example.vstock.domain.event.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.example.vstock.domain.event.llm.EventLlmClient;
import com.example.vstock.domain.event.llm.EventLlmValidation;
import com.example.vstock.domain.llm.entity.LlmCallLog;
import com.example.vstock.domain.llm.entity.LlmCallType;
import com.example.vstock.domain.llm.entity.LlmValidationResult;
import com.example.vstock.domain.llm.repository.LlmCallLogRepository;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

class EventLlmCallExecutorTest {

    private final EventLlmClient client = mock(EventLlmClient.class);
    @SuppressWarnings("unchecked")
    private final ObjectProvider<EventLlmClient> provider = mock(ObjectProvider.class);
    private final LlmCallLogRepository logs = mock(LlmCallLogRepository.class);
    private final EventLlmCallExecutor executor = new EventLlmCallExecutor(provider, logs,
            new TransactionTemplate(mock(PlatformTransactionManager.class)));
    private final List<List<String>> saved = new ArrayList<>();

    @BeforeEach
    void setUp() {
        when(provider.getIfAvailable()).thenReturn(client);
    }

    // 응답 문자열이 "ok"면 통과, 그 밖은 형식 오류로 보는 검증
    private int run(List<Object> answers) {
        AtomicInteger calls = new AtomicInteger();
        return executor.execute(LlmCallType.DAILY_EVENT_REACTION, "요청",
                c -> {
                    Object answer = answers.get(calls.getAndIncrement());
                    if (answer instanceof RuntimeException e) {
                        throw e;
                    }
                    return (String) answer;
                },
                answer -> answer.equals("ok")
                        ? new EventLlmValidation<>(LlmValidationResult.PASS, List.of("a", "b"), "")
                        : EventLlmValidation.<String>formatFailure("형식 오류"),
                values -> {
                    saved.add(values);
                    return values.size();
                });
    }

    private List<LlmCallLog> savedLogs(int count) {
        ArgumentCaptor<LlmCallLog> captor = ArgumentCaptor.forClass(LlmCallLog.class);
        verify(logs, times(count)).save(captor.capture());
        return captor.getAllValues();
    }

    @Test
    void 통과하면_저장하고_applied로_기록한다() {
        assertThat(run(List.of("ok"))).isEqualTo(2);

        assertThat(saved).containsExactly(List.of("a", "b"));
        List<LlmCallLog> logged = savedLogs(1);
        assertThat(logged.getFirst().isApplied()).isTrue();
        assertThat(logged.getFirst().getValidationResult()).isEqualTo(LlmValidationResult.PASS);
        assertThat(logged.getFirst().getPrompt()).isEqualTo("\"요청\"");
    }

    @Test
    void 형식_오류면_한_번_더_부르고_통과하면_저장한다() {
        assertThat(run(List.of("bad", "ok"))).isEqualTo(2);

        assertThat(savedLogs(2)).extracting(LlmCallLog::isApplied).containsExactly(false, true);
    }

    @Test
    void 재시도도_실패하면_저장하지_않고_applied_false로만_남긴다() {
        assertThat(run(List.of("bad", "bad"))).isZero();

        assertThat(saved).isEmpty();
        assertThat(savedLogs(2)).allSatisfy(log -> {
            assertThat(log.isApplied()).isFalse();
            assertThat(log.getValidationResult()).isEqualTo(LlmValidationResult.FAIL_FORMAT);
        });
    }

    @Test
    void 호출_예외는_던지지_않고_실패로_기록한다() {
        assertThat(run(List.of(new IllegalStateException("503"), new IllegalStateException("503")))).isZero();

        assertThat(savedLogs(2)).allSatisfy(log -> assertThat(log.getResponse()).isNull());
    }

    @Test
    void LLM이_설정되지_않았으면_부르지_않는다() {
        when(provider.getIfAvailable()).thenReturn(null);

        assertThat(run(List.of("ok"))).isZero();
        verify(logs, times(0)).save(any());
    }
}
