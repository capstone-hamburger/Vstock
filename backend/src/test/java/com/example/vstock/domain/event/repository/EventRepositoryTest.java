package com.example.vstock.domain.event.repository;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.vstock.domain.event.entity.DependencyType;
import com.example.vstock.domain.event.entity.Event;
import com.example.vstock.domain.event.entity.EventCategory;
import com.example.vstock.domain.event.entity.EventStatus;
import com.example.vstock.domain.stock.entity.Sector;
import com.example.vstock.support.RepositoryTestSupport;
import java.time.LocalDateTime;
import java.util.EnumSet;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;

class EventRepositoryTest extends RepositoryTestSupport {

    private static final LocalDateTime OPEN = LocalDateTime.of(2027, 3, 10, 9, 0);
    private static final EnumSet<EventStatus> VISIBLE = EnumSet.of(EventStatus.PUBLISHED, EventStatus.EXPIRED);

    @Autowired
    private EventRepository eventRepository;

    private Event persist(String title, Sector sector, int durationDays, LocalDateTime scheduledAt, LocalDateTime now) {
        Event event = new Event(DependencyType.INDEPENDENT, EventCategory.POLICY, title, "본문", sector, 3,
                durationDays, scheduledAt);
        if (now != null) {
            event.updateStatus(now);
        }
        return em.persist(event);
    }

    @Test
    void 타임라인은_SCHEDULED를_빼고_최근_공개_순으로_준다() {
        persist("공개1", Sector.IT, 10, OPEN.minusDays(2), OPEN.minusDays(2));
        persist("공개2", null, 10, OPEN.minusDays(1), OPEN.minusDays(1));
        persist("종료", Sector.FINANCE, 1, OPEN.minusDays(10), OPEN.minusDays(5));
        persist("예정", Sector.IT, 3, OPEN.plusDays(1), null);
        flushAndClear();

        Page<Event> page = eventRepository.findTimeline(VISIBLE, null, null, null, PageRequest.of(0, 10));

        assertThat(page.getContent()).extracting(Event::getTitle).containsExactly("공개2", "공개1", "종료");
        assertThat(page.getTotalElements()).isEqualTo(3);
    }

    @Test
    void 타임라인은_기간과_섹터로_거른다() {
        persist("IT-이틀전", Sector.IT, 10, OPEN.minusDays(2), OPEN.minusDays(2));
        persist("IT-어제", Sector.IT, 10, OPEN.minusDays(1), OPEN.minusDays(1));
        persist("전체-어제", null, 10, OPEN.minusDays(1), OPEN.minusDays(1));
        flushAndClear();

        assertThat(eventRepository.findTimeline(VISIBLE, OPEN.minusDays(1).minusMinutes(1), OPEN, Sector.IT,
                PageRequest.of(0, 10)).getContent()).extracting(Event::getTitle).containsExactly("IT-어제");
        assertThat(eventRepository.findTimeline(EnumSet.of(EventStatus.PUBLISHED), null, OPEN.minusDays(2), null,
                PageRequest.of(0, 10)).getContent()).extracting(Event::getTitle).containsExactly("IT-이틀전");
    }

    @Test
    void 상세는_넘긴_상태일_때만_찾는다() {
        Event scheduled = persist("예정", null, 3, OPEN.plusDays(1), null);
        Event published = persist("공개", null, 3, OPEN.minusDays(1), OPEN.minusDays(1));
        flushAndClear();

        assertThat(eventRepository.findByEventIdAndStatusIn(scheduled.getEventId(), VISIBLE)).isEmpty();
        assertThat(eventRepository.findByEventIdAndStatusIn(published.getEventId(), VISIBLE)).isPresent();
    }

    @Test
    void 진행_중인_사건은_시작했고_아직_끝나지_않은_것이다() {
        persist("진행", null, 5, OPEN.minusDays(2), null);
        persist("오늘시작", null, 1, OPEN, null);
        persist("방금끝남", null, 1, OPEN.minusDays(1).minusSeconds(1), null);
        persist("내일", null, 5, OPEN.plusDays(1), null);
        persist("한달전", null, 30, OPEN.minusDays(30), null);
        flushAndClear();

        List<Event> active = eventRepository.findActiveAt(OPEN);

        assertThat(active).extracting(Event::getTitle).containsExactly("한달전", "진행", "오늘시작");
    }

    @Test
    void 상태를_바꿀_후보는_시각이_된_SCHEDULED와_PUBLISHED다() {
        persist("시각됨", null, 3, OPEN, null);
        persist("아직", null, 3, OPEN.plusMinutes(1), null);
        persist("공개중", null, 3, OPEN.minusDays(1), OPEN.minusDays(1));
        persist("종료", null, 1, OPEN.minusDays(5), OPEN.minusDays(2));
        flushAndClear();

        assertThat(eventRepository.findStatusUpdateCandidates(OPEN)).extracting(Event::getTitle)
                .containsExactlyInAnyOrder("시각됨", "공개중");
    }
}
