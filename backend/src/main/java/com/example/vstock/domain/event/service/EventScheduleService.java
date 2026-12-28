package com.example.vstock.domain.event.service;

import com.example.vstock.domain.event.entity.DependencyType;
import com.example.vstock.domain.event.entity.Event;
import com.example.vstock.domain.event.entity.EventCategory;
import com.example.vstock.domain.event.llm.EventDraft;
import com.example.vstock.domain.event.llm.EventLlmResponseValidator;
import com.example.vstock.domain.event.llm.dto.AnnualEventScheduleRequest;
import com.example.vstock.domain.event.repository.EventRepository;
import com.example.vstock.domain.llm.entity.LlmCallType;
import com.example.vstock.domain.llm.repository.LlmCallLogRepository;
import com.example.vstock.domain.stock.entity.Sector;
import com.example.vstock.global.config.BotProperties;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.Arrays;
import java.util.List;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/** 사건 일정 생성(연 1회)과 상태 전이. */
@Slf4j
@Service
@RequiredArgsConstructor
public class EventScheduleService {

    private final EventLlmCallExecutor llmCallExecutor;
    private final EventLlmResponseValidator validator;
    private final EventRepository eventRepository;
    private final LlmCallLogRepository llmCallLogRepository;
    private final BotProperties botProperties;
    private final TransactionTemplate transactions;

    /**
     * now부터 1년치 사건 일정을 LLM으로 만들어 SCHEDULED로 저장한다. 같은 해에 이미 반영한 일정이 있으면 만들지 않는다.
     * 사건은 그날 장 시작 시각에 공개되도록 맞춘다(봇이 하루치 값을 개장 때 정하기 때문). 이미 지난 시각이면 다음 날로 미룬다.
     *
     * @return 저장한 사건 수. 만들지 않았거나 실패하면 0
     */
    public int createAnnualSchedule(LocalDateTime now) {
        if (!llmCallExecutor.isAvailable()) {
            log.info("사건 LLM이 설정되지 않아 연간 일정을 만들지 않습니다.");
            return 0;
        }
        if (isAnnualScheduleCreated(now.getYear())) {
            log.info("{}년 사건 일정이 이미 있습니다.", now.getYear());
            return 0;
        }
        LocalTime openTime = botProperties.market().openTime();
        AnnualEventScheduleRequest request = new AnnualEventScheduleRequest(now, now.plusYears(1), openTime,
                names(DependencyType.values()), names(EventCategory.values()), names(Sector.values()),
                EventLlmResponseValidator.MIN_INDEPENDENT_RATIO);
        return llmCallExecutor.execute(LlmCallType.ANNUAL_EVENT_SCHEDULE, request,
                client -> client.generateAnnualSchedule(request),
                response -> validator.validateAnnualSchedule(response, now),
                drafts -> {
                    List<Event> events = drafts.stream().map(draft -> atMarketOpen(draft, now, openTime))
                            .map(EventDraft::toEntity).toList();
                    eventRepository.saveAll(events);
                    return events.size();
                });
    }

    /**
     * now 기준으로 사건 상태를 맞춘다. 예정 시각이 된 사건은 공개하고, 끝난 사건은 종료한다.
     *
     * @return 상태가 바뀐 사건 수
     */
    public int updateEventStatuses(LocalDateTime now) {
        Integer changed = transactions.execute(status -> (int) eventRepository.findStatusUpdateCandidates(now).stream()
                .filter(event -> event.updateStatus(now))
                .count());
        if (changed != null && changed > 0) {
            log.info("사건 상태 {}건 변경", changed);
        }
        return changed == null ? 0 : changed;
    }

    private boolean isAnnualScheduleCreated(int year) {
        LocalDateTime start = LocalDate.of(year, 1, 1).atStartOfDay();
        return llmCallLogRepository.existsByCallTypeAndAppliedTrueAndCreatedAtGreaterThanEqualAndCreatedAtLessThan(
                LlmCallType.ANNUAL_EVENT_SCHEDULE, start, start.plusYears(1));
    }

    private static EventDraft atMarketOpen(EventDraft draft, LocalDateTime now, LocalTime openTime) {
        LocalDateTime open = draft.scheduledAt().toLocalDate().atTime(openTime);
        if (open.isBefore(now)) {
            open = open.plusDays(1);
        }
        return new EventDraft(draft.dependencyType(), draft.category(), draft.title(), draft.body(),
                draft.affectedSector(), draft.intensity(), draft.durationDays(), open);
    }

    private static List<String> names(Enum<?>[] values) {
        return Arrays.stream(values).map(Enum::name).toList();
    }
}
