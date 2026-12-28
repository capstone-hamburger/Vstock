package com.example.vstock.domain.event.llm;

import com.example.vstock.domain.bot.entity.Persona;
import java.math.BigDecimal;

/** 검증·보정을 마친 반응값. */
public record ReactionDraft(Long eventId, Persona persona, BigDecimal sensitivity, int delayMinutes) {

    public ReactionKey key() {
        return new ReactionKey(eventId, persona);
    }

    /** 사건 × 페르소나. */
    public record ReactionKey(Long eventId, Persona persona) {
    }

    /** 직전 적용값. 변경 폭 제한의 기준이다. */
    public record PreviousValue(BigDecimal sensitivity, int delayMinutes) {
    }
}
