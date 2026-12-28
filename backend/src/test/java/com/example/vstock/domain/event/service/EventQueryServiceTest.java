package com.example.vstock.domain.event.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.example.vstock.domain.event.entity.DependencyType;
import com.example.vstock.domain.event.entity.Event;
import com.example.vstock.domain.event.entity.EventCategory;
import com.example.vstock.domain.event.entity.EventStatus;
import com.example.vstock.domain.event.repository.EventRepository;
import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.web.server.ResponseStatusException;

class EventQueryServiceTest {

    private static final LocalDateTime AT = LocalDateTime.of(2027, 3, 10, 9, 0);

    private final EventRepository eventRepository = mock(EventRepository.class);
    private final EventQueryService service = new EventQueryService(eventRepository);

    @SuppressWarnings("unchecked")
    @Test
    void 타임라인은_PUBLISHED와_EXPIRED만_요청하고_SCHEDULED는_넘기지_않는다() {
        Event published = new Event(DependencyType.INDEPENDENT, EventCategory.WAR, "공개", "본문", null, 3, 3, AT);
        published.updateStatus(AT);
        when(eventRepository.findTimeline(anyCollection(), any(), any(), any(), any()))
                .thenReturn(new PageImpl<>(List.of(published), PageRequest.of(0, 20), 1));

        var result = service.findEvents(null, null, null, null, null);

        ArgumentCaptor<Collection<EventStatus>> statuses = ArgumentCaptor.forClass(Collection.class);
        verify(eventRepository).findTimeline(statuses.capture(), eq(null), eq(null), eq(null), eq(PageRequest.of(0, 20)));
        assertThat(statuses.getValue()).containsExactlyInAnyOrder(EventStatus.PUBLISHED, EventStatus.EXPIRED)
                .doesNotContain(EventStatus.SCHEDULED);
        assertThat(result.events()).extracting("title").containsExactly("공개");
        assertThat(result.totalCount()).isEqualTo(1);
        assertThat(result.hasNext()).isFalse();
    }

    @Test
    void 상세는_공개된_상태로만_찾고_없으면_404다() {
        when(eventRepository.findByEventIdAndStatusIn(eq(7L), anyCollection())).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.findEvent(7L)).isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("404");
    }

    @Test
    void 저장소가_SCHEDULED_사건을_돌려줘도_상세에_내보내지_않는다() {
        Event scheduled = new Event(DependencyType.INDEPENDENT, EventCategory.WAR, "미래", "본문", null, 3, 3, AT);
        when(eventRepository.findByEventIdAndStatusIn(eq(8L), anyCollection())).thenReturn(Optional.of(scheduled));

        assertThatThrownBy(() -> service.findEvent(8L)).isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("404");
    }

    @Test
    void 잘못된_페이지나_기간은_조회하지_않고_400이다() {
        assertThatThrownBy(() -> service.findEvents(null, null, null, -1, 20)).hasMessageContaining("400");
        assertThatThrownBy(() -> service.findEvents(null, null, null, 0, 101)).hasMessageContaining("400");
        assertThatThrownBy(() -> service.findEvents(AT, AT.minusDays(1), null, 0, 20)).hasMessageContaining("400");
        verifyNoInteractions(eventRepository);
    }
}
