package com.example.vstock.domain.event.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.example.vstock.domain.bot.entity.Persona;
import com.example.vstock.domain.event.entity.DependencyType;
import com.example.vstock.domain.event.entity.Event;
import com.example.vstock.domain.event.entity.EventCategory;
import com.example.vstock.domain.event.entity.EventReactionParam;
import com.example.vstock.support.RepositoryTestSupport;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import org.hibernate.exception.ConstraintViolationException;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

class EventReactionParamRepositoryTest extends RepositoryTestSupport {

    private static final LocalDate TODAY = LocalDate.of(2027, 3, 10);

    @Autowired
    private EventReactionParamRepository repository;

    private Event event(String title) {
        return em.persist(new Event(DependencyType.INDEPENDENT, EventCategory.WAR, title, "본문", null, 3, 10,
                TODAY.minusDays(3).atTime(9, 0)));
    }

    @Test
    void 같은_사건_페르소나_날짜의_반응값은_하나만_저장된다() {
        Event event = event("분쟁");
        em.persist(new EventReactionParam(event, Persona.AGGRESSIVE, new BigDecimal("1.2"), 30, TODAY));
        em.persist(new EventReactionParam(event, Persona.CONSERVATIVE, new BigDecimal("0.5"), 90, TODAY));
        em.persist(new EventReactionParam(event, Persona.AGGRESSIVE, new BigDecimal("1.1"), 30, TODAY.minusDays(1)));
        em.flush();

        // IDENTITY 키라 persist 때 바로 insert된다
        assertThatThrownBy(() -> {
            em.persist(new EventReactionParam(event, Persona.AGGRESSIVE, new BigDecimal("1.3"), 20, TODAY));
            em.flush();
        }).isInstanceOf(ConstraintViolationException.class);
    }

    @Test
    void 민감도는_소수_셋째_자리로_저장된다() {
        Event event = event("분쟁");
        EventReactionParam saved = repository.save(
                new EventReactionParam(event, Persona.MOMENTUM, new BigDecimal("1.23456"), 0, TODAY));
        flushAndClear();

        EventReactionParam found = repository.findById(saved.getEventReactionParamId()).orElseThrow();
        assertThat(found.getSensitivity()).isEqualByComparingTo("1.235");
        assertThat(found.getCreatedAt()).isNotNull();
    }

    @Test
    void 날짜_이전의_반응값을_최근_날짜부터_준다() {
        Event war = event("분쟁");
        Event other = event("다른 사건");
        em.persist(new EventReactionParam(war, Persona.AGGRESSIVE, new BigDecimal("1.0"), 10, TODAY.minusDays(2)));
        em.persist(new EventReactionParam(war, Persona.AGGRESSIVE, new BigDecimal("1.2"), 20, TODAY.minusDays(1)));
        em.persist(new EventReactionParam(war, Persona.AGGRESSIVE, new BigDecimal("1.4"), 30, TODAY.plusDays(1)));
        em.persist(new EventReactionParam(war, Persona.CONSERVATIVE, new BigDecimal("0.4"), 60, TODAY));
        em.persist(new EventReactionParam(other, Persona.AGGRESSIVE, new BigDecimal("0.9"), 0, TODAY));
        flushAndClear();

        List<EventReactionParam> aggressive = repository.findLatestFirstUpTo(List.of(war.getEventId()),
                Persona.AGGRESSIVE, TODAY);
        assertThat(aggressive).extracting(EventReactionParam::getDelayMinutes).containsExactly(20, 10);

        List<EventReactionParam> all = repository.findLatestFirstUpTo(List.of(war.getEventId()), TODAY);
        assertThat(all).extracting(EventReactionParam::getDelayMinutes).containsExactly(60, 20, 10);
        assertThat(repository.existsByAppliedDate(TODAY)).isTrue();
        assertThat(repository.existsByAppliedDate(TODAY.minusDays(5))).isFalse();
    }
}
