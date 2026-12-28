package com.example.vstock.domain.event.service;

import com.example.vstock.domain.event.llm.EventLlmClient;
import com.example.vstock.domain.event.llm.EventLlmValidation;
import com.example.vstock.domain.llm.entity.LlmCallLog;
import com.example.vstock.domain.llm.entity.LlmCallType;
import com.example.vstock.domain.llm.entity.LlmValidationResult;
import com.example.vstock.domain.llm.repository.LlmCallLogRepository;
import java.util.List;
import java.util.function.Function;
import java.util.function.ToIntFunction;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

/**
 * 사건 LLM 호출 → 검증 → 저장을 단계별로 나눠 실행한다.
 *
 * <ul>
 *   <li>LLM 호출과 검증은 트랜잭션 밖에서 한다. 응답을 기다리는 동안 DB 연결을 잡지 않는다.</li>
 *   <li>검증에 실패하면(FAIL_FORMAT) 한 번 더 부른다. 그래도 실패하면 아무것도 저장하지 않아 이전 값이 유지된다.</li>
 *   <li>시도마다 {@code llm_call_logs}에 남긴다. 반영한 시도만 applied=true이고, 저장과 같은 트랜잭션에서 남긴다.</li>
 *   <li>예외를 던지지 않는다. 호출 실패도 FAIL_FORMAT으로 기록하고 재시도한다.</li>
 * </ul>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class EventLlmCallExecutor {

    /** 첫 호출 + 재시도 1회. 호출 자체의 일시 오류 재시도는 클라이언트가 따로 한다. */
    public static final int MAX_ATTEMPTS = 2;

    private final ObjectProvider<EventLlmClient> llmClient;
    private final LlmCallLogRepository llmCallLogRepository;
    private final TransactionTemplate transactions;

    private final JsonMapper mapper = JsonMapper.builder().build();

    /** LLM 구현체가 설정돼 있는지 ({@code vstock.event.llm-provider}). */
    public boolean isAvailable() {
        return llmClient.getIfAvailable() != null;
    }

    /**
     * @param call     LLM 호출
     * @param validate 응답 검증 (트랜잭션 밖)
     * @param save     검증을 통과한 값 저장 (트랜잭션 안). 저장한 개수를 돌려준다
     * @return 저장한 개수. LLM이 없거나 끝내 실패하면 0
     */
    public <R, T> int execute(LlmCallType type, Object request, Function<EventLlmClient, R> call,
                              Function<R, EventLlmValidation<T>> validate, ToIntFunction<List<T>> save) {
        EventLlmClient client = llmClient.getIfAvailable();
        if (client == null) {
            log.info("사건 LLM이 설정되지 않아 {}을(를) 건너뜁니다 (vstock.event.llm-provider).", type.getDescription());
            return 0;
        }
        String prompt = toJson(request);
        for (int attempt = 1; attempt <= MAX_ATTEMPTS; attempt++) {
            String response = null;
            EventLlmValidation<T> validation;
            try {
                R answer = call.apply(client);
                response = toJson(answer);
                validation = validate.apply(answer);
            } catch (RuntimeException e) {
                validation = EventLlmValidation.formatFailure("호출 실패: " + e.getMessage());
            }

            if (validation.isUsable()) {
                EventLlmValidation<T> passed = validation;
                String answered = response;
                Integer saved = transactions.execute(status -> {
                    int count = save.applyAsInt(passed.values());
                    llmCallLogRepository.save(new LlmCallLog(type, prompt, answered, passed.result(), true));
                    return count;
                });
                log.info("{} 반영: {}건, 검증 {} {}", type.getDescription(), saved, passed.result(), passed.reason());
                return saved == null ? 0 : saved;
            }

            log.warn("{} 응답을 쓰지 않습니다 ({}/{}회): {}", type.getDescription(), attempt, MAX_ATTEMPTS,
                    validation.reason());
            String failed = response;
            transactions.executeWithoutResult(status -> llmCallLogRepository.save(
                    new LlmCallLog(type, prompt, failed, LlmValidationResult.FAIL_FORMAT, false)));
        }
        return 0;
    }

    private String toJson(Object value) {
        try {
            return mapper.writeValueAsString(value);
        } catch (RuntimeException e) {
            return String.valueOf(value);
        }
    }
}
