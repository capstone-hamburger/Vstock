package com.example.vstock.domain.event.entity;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.example.vstock.domain.stock.entity.Sector;
import java.time.LocalDateTime;
import org.junit.jupiter.api.Test;

class EventTest {

    private static final LocalDateTime SCHEDULED_AT = LocalDateTime.of(2027, 7, 14, 9, 0);

    private static Event event(int durationDays) {
        return new Event(DependencyType.INDEPENDENT, EventCategory.DISASTER, "태풍 상륙", "본문", Sector.IT, 4,
                durationDays, SCHEDULED_AT);
    }

    @Test
    void 새_사건은_SCHEDULED이고_공개_시각이_없다() {
        Event event = event(7);

        assertThat(event.getStatus()).isEqualTo(EventStatus.SCHEDULED);
        assertThat(event.getPublishedAt()).isNull();
        assertThat(event.endsAt()).isEqualTo(SCHEDULED_AT.plusDays(7));
    }

    @Test
    void 예정_시각_전에는_공개되지_않는다() {
        Event event = event(7);

        assertThat(event.updateStatus(SCHEDULED_AT.minusSeconds(1))).isFalse();
        assertThat(event.getStatus()).isEqualTo(EventStatus.SCHEDULED);
        assertThat(event.getPublishedAt()).isNull();
    }

    @Test
    void 예정_시각이_되면_공개하고_공개_시각을_기록한다() {
        Event event = event(7);

        assertThat(event.updateStatus(SCHEDULED_AT)).isTrue();
        assertThat(event.getStatus()).isEqualTo(EventStatus.PUBLISHED);
        assertThat(event.getPublishedAt()).isEqualTo(SCHEDULED_AT);
    }

    @Test
    void 끝나는_시각까지는_공개_상태이고_지나면_종료된다() {
        Event event = event(7);
        event.updateStatus(SCHEDULED_AT);

        assertThat(event.updateStatus(event.endsAt())).isFalse();
        assertThat(event.getStatus()).isEqualTo(EventStatus.PUBLISHED);
        assertThat(event.isActiveAt(event.endsAt())).isTrue();

        assertThat(event.updateStatus(event.endsAt().plusSeconds(1))).isTrue();
        assertThat(event.getStatus()).isEqualTo(EventStatus.EXPIRED);
        assertThat(event.isActiveAt(event.endsAt().plusSeconds(1))).isFalse();
        assertThat(event.getPublishedAt()).isEqualTo(SCHEDULED_AT);
    }

    @Test
    void 오래_멈춰_있었으면_공개와_종료가_한_번에_일어나고_공개_시각은_남는다() {
        Event event = event(1);
        LocalDateTime late = SCHEDULED_AT.plusDays(3);

        assertThat(event.updateStatus(late)).isTrue();

        assertThat(event.getStatus()).isEqualTo(EventStatus.EXPIRED);
        assertThat(event.getPublishedAt()).isEqualTo(late);
    }

    @Test
    void 종료된_사건은_다시_바뀌지_않는다() {
        Event event = event(1);
        event.updateStatus(SCHEDULED_AT.plusDays(5));

        assertThat(event.updateStatus(SCHEDULED_AT.plusDays(10))).isFalse();
        assertThat(event.getStatus()).isEqualTo(EventStatus.EXPIRED);
    }

    @Test
    void 강도와_지속_기간이_범위를_벗어나면_만들_수_없다() {
        assertThatThrownBy(() -> new Event(DependencyType.INDEPENDENT, EventCategory.WAR, "t", "b", null, 6, 3,
                SCHEDULED_AT)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Event(DependencyType.INDEPENDENT, EventCategory.WAR, "t", "b", null, 3, 31,
                SCHEDULED_AT)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Event(DependencyType.INDEPENDENT, EventCategory.WAR, " ", "b", null, 3, 3,
                SCHEDULED_AT)).isInstanceOf(IllegalArgumentException.class);
    }
}
