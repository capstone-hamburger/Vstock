package com.example.vstock.domain.event.llm;

import com.example.vstock.domain.event.llm.dto.AnnualEventScheduleRequest;
import com.example.vstock.domain.event.llm.dto.AnnualEventScheduleResponse;
import com.example.vstock.domain.event.llm.dto.DailyReactionRequest;
import com.example.vstock.domain.event.llm.dto.DailyReactionResponse;

/**
 * 사건을 만드는 LLM. 응답은 그대로 믿지 않고 {@link EventLlmResponseValidator}로 검증한 뒤 쓴다.
 *
 * <p>구현체는 {@code vstock.event.llm-provider}로 고른다. 지금은 고정 샘플을 돌려주는 {@link FakeEventLlmClient}만 있고,
 * 실제 호출(Gemini)은 {@code infra/llm}에 따로 만든다. 호출 실패는 RuntimeException으로 던진다(호출한 쪽이 기록하고 재시도한다).
 */
public interface EventLlmClient {

    /** 연간 사건 일정. 비종속(INDEPENDENT) 사건이 절반 이상이어야 한다. */
    AnnualEventScheduleResponse generateAnnualSchedule(AnnualEventScheduleRequest request);

    /** 진행 중인 사건마다 페르소나별 오늘의 반응값. */
    DailyReactionResponse generateDailyReactions(DailyReactionRequest request);
}
