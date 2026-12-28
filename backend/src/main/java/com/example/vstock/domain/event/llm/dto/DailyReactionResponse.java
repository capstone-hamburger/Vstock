package com.example.vstock.domain.event.llm.dto;

import java.math.BigDecimal;
import java.util.List;

/** 오늘의 사건 반응값 응답. 값은 LLM이 쓴 그대로라 검증 전에는 믿지 않는다. */
public record DailyReactionResponse(List<ReactionItem> reactions) {

    public record ReactionItem(Long eventId, String persona, BigDecimal sensitivity, Integer delayMinutes) {
    }
}
