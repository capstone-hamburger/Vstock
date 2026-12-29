package com.example.vstock.domain.event.repository;

import com.example.vstock.domain.event.entity.Event;
import com.example.vstock.domain.event.entity.EventStatus;
import com.example.vstock.domain.stock.entity.Sector;
import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface EventRepository extends JpaRepository<Event, Long> {

    /**
     * 공개된 사건 타임라인(최근 공개 순). statuses에는 노출해도 되는 상태만 넘긴다.
     * from·to·sector가 null이면 그 조건을 쓰지 않는다.
     */
    @Query(value = """
            select e from Event e
            where e.status in :statuses and e.publishedAt is not null
              and (:from is null or e.publishedAt >= :from)
              and (:to is null or e.publishedAt <= :to)
              and (:sector is null or e.affectedSector = :sector)
            order by e.publishedAt desc, e.eventId desc
            """,
            countQuery = """
            select count(e) from Event e
            where e.status in :statuses and e.publishedAt is not null
              and (:from is null or e.publishedAt >= :from)
              and (:to is null or e.publishedAt <= :to)
              and (:sector is null or e.affectedSector = :sector)
            """)
    Page<Event> findTimeline(@Param("statuses") Collection<EventStatus> statuses,
                             @Param("from") LocalDateTime from, @Param("to") LocalDateTime to,
                             @Param("sector") Sector sector, Pageable pageable);

    Optional<Event> findByEventIdAndStatusIn(Long eventId, Collection<EventStatus> statuses);

    /** 상태를 바꿔야 할 수 있는 사건: 예정 시각이 지난 SCHEDULED와 아직 공개 중인 PUBLISHED. */
    @Query("""
            select e from Event e
            where (e.status = com.example.vstock.domain.event.entity.EventStatus.SCHEDULED and e.scheduledAt <= :now)
               or e.status = com.example.vstock.domain.event.entity.EventStatus.PUBLISHED
            """)
    List<Event> findStatusUpdateCandidates(@Param("now") LocalDateTime now);

    /**
     * now에 진행 중일 수 있는 사건(scheduledAt ≤ now, 종료되지 않음). 지속 기간은 사건마다 달라서
     * 최대 기간(30일)으로 좁힌 뒤 {@link Event#isActiveAt}으로 거른다.
     */
    @Query("""
            select e from Event e
            where e.scheduledAt <= :now and e.scheduledAt >= :earliest
              and e.status <> com.example.vstock.domain.event.entity.EventStatus.EXPIRED
            order by e.scheduledAt, e.eventId
            """)
    List<Event> findActiveCandidates(@Param("now") LocalDateTime now, @Param("earliest") LocalDateTime earliest);

    /** status이고 예정 시각이 after보다 뒤인 사건이 있는지. 연간 일정이 남아 있는지 볼 때 쓴다. */
    boolean existsByStatusAndScheduledAtAfter(EventStatus status, LocalDateTime after);

    default List<Event> findActiveAt(LocalDateTime now) {
        return findActiveCandidates(now, now.minusDays(Event.MAX_DURATION_DAYS)).stream()
                .filter(event -> event.isActiveAt(now))
                .toList();
    }
}
