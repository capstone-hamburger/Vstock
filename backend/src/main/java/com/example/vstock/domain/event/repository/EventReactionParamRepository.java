package com.example.vstock.domain.event.repository;

import com.example.vstock.domain.bot.entity.Persona;
import com.example.vstock.domain.event.entity.EventReactionParam;
import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface EventReactionParamRepository extends JpaRepository<EventReactionParam, Long> {

    boolean existsByAppliedDate(LocalDate appliedDate);

    /**
     * 사건들의 date 이전(date 포함) 반응값, 최근 날짜 순. 사건 × 페르소나마다 첫 행이 그날 적용할 값이다.
     * 오늘 갱신에 실패했으면 가장 최근 값이 그대로 쓰인다.
     */
    @Query("""
            select r from EventReactionParam r join fetch r.event
            where r.event.eventId in :eventIds and r.appliedDate <= :date
            order by r.appliedDate desc, r.eventReactionParamId desc
            """)
    List<EventReactionParam> findLatestFirstUpTo(@Param("eventIds") Collection<Long> eventIds,
                                                 @Param("date") LocalDate date);

    /** 위와 같지만 한 페르소나만. */
    @Query("""
            select r from EventReactionParam r join fetch r.event
            where r.event.eventId in :eventIds and r.persona = :persona and r.appliedDate <= :date
            order by r.appliedDate desc, r.eventReactionParamId desc
            """)
    List<EventReactionParam> findLatestFirstUpTo(@Param("eventIds") Collection<Long> eventIds,
                                                 @Param("persona") Persona persona, @Param("date") LocalDate date);
}
