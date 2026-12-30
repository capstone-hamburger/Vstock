package com.example.vstock.domain.event.service;

import com.example.vstock.domain.bot.entity.Persona;
import com.example.vstock.domain.event.entity.Event;
import com.example.vstock.domain.event.entity.EventReactionParam;
import com.example.vstock.domain.event.llm.EventLlmResponseValidator;
import com.example.vstock.domain.event.llm.ReactionDraft.PreviousValue;
import com.example.vstock.domain.event.llm.ReactionDraft.ReactionKey;
import com.example.vstock.domain.event.llm.dto.DailyReactionRequest;
import com.example.vstock.domain.event.llm.dto.DailyReactionRequest.ActiveEvent;
import com.example.vstock.domain.event.llm.dto.DailyReactionRequest.PreviousReaction;
import com.example.vstock.domain.event.repository.EventReactionParamRepository;
import com.example.vstock.domain.event.repository.EventRepository;
import com.example.vstock.domain.llm.entity.LlmCallType;
import com.example.vstock.global.config.BotProperties;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/** 사건 × 페르소나별 반응값. 매일 LLM으로 새로 정해 쌓고, 봇에게는 그날 적용할 값을 준다. */
@Slf4j
@Service
@RequiredArgsConstructor
public class EventReactionService implements EventReactionProvider {

    public static final BigDecimal DEFAULT_SENSITIVITY = new BigDecimal("1.000");
    public static final int DEFAULT_DELAY_MINUTES = 0;

    private final EventLlmCallExecutor llmCallExecutor;
    private final EventLlmResponseValidator validator;
    private final EventRepository eventRepository;
    private final EventReactionParamRepository reactionRepository;
    private final BotProperties botProperties;
    private final TransactionTemplate transactions;

    /**
     * date의 장 시작 시각에 진행 중인 사건마다 페르소나별 반응값을 LLM으로 정해 저장한다.
     * 그날 값이 이미 있으면 다시 만들지 않는다. 실패하면 저장하지 않아 직전 값이 그대로 쓰인다.
     *
     * @return 저장한 반응값 수
     */
    public int createDailyReactions(LocalDate date) {
        if (!llmCallExecutor.isAvailable()) {
            log.info("사건 LLM이 설정되지 않아 반응값을 만들지 않습니다.");
            return 0;
        }
        LocalDateTime open = date.atTime(botProperties.market().openTime());
        DailyReactionRequest request = transactions.execute(status -> {
            if (reactionRepository.existsByAppliedDate(date)) {
                log.info("{} 사건 반응값이 이미 있습니다.", date);
                return null;
            }
            List<Event> active = eventRepository.findActiveAt(open);
            if (active.isEmpty()) {
                return null;
            }
            List<PreviousReaction> previous = latestByKey(reactionRepository.findLatestFirstUpTo(
                    active.stream().map(Event::getEventId).toList(), date.minusDays(1))).values().stream()
                    .map(r -> new PreviousReaction(r.getEvent().getEventId(), r.getPersona().name(), r.getSensitivity(),
                            r.getDelayMinutes(), r.getAppliedDate()))
                    .toList();
            return new DailyReactionRequest(date, active.stream().map(e -> toActiveEvent(e, open)).toList(),
                    Arrays.stream(Persona.values()).map(Enum::name).toList(), previous);
        });
        if (request == null) {
            return 0;
        }

        Set<Long> activeIds = request.events().stream().map(ActiveEvent::eventId).collect(Collectors.toSet());
        Map<ReactionKey, PreviousValue> previous = request.previousReactions().stream().collect(Collectors.toMap(
                r -> new ReactionKey(r.eventId(), Persona.valueOf(r.persona())),
                r -> new PreviousValue(r.sensitivity(), r.delayMinutes())));
        return llmCallExecutor.execute(LlmCallType.DAILY_EVENT_REACTION, request,
                client -> client.generateDailyReactions(request),
                response -> validator.validateDailyReactions(response, activeIds, previous),
                drafts -> {
                    reactionRepository.saveAll(drafts.stream().map(draft -> new EventReactionParam(
                            eventRepository.getReferenceById(draft.eventId()), draft.persona(), draft.sensitivity(),
                            draft.delayMinutes(), date)).toList());
                    return drafts.size();
                });
    }

    @Override
    @Transactional(readOnly = true)
    public List<ActiveEventReaction> findActiveReactions(Persona persona, LocalDateTime at) {
        LocalDate date = at.toLocalDate();
        List<Event> active = eventRepository.findActiveAt(at);
        if (active.isEmpty()) {
            return List.of();
        }
        Map<Long, EventReactionParam> latest = reactionRepository.findLatestFirstUpTo(
                        active.stream().map(Event::getEventId).toList(), persona, date).stream()
                .collect(Collectors.toMap(r -> r.getEvent().getEventId(), Function.identity(), (first, older) -> first));
        return active.stream().map(event -> {
            EventReactionParam reaction = latest.get(event.getEventId());
            return new ActiveEventReaction(event.getEventId(), event.getCategory(), event.getTitle(),
                    event.getAffectedSector(),
                    event.getIntensity(),
                    reaction == null ? DEFAULT_SENSITIVITY : reaction.getSensitivity(),
                    reaction == null ? DEFAULT_DELAY_MINUTES : reaction.getDelayMinutes());
        }).toList();
    }

    // 최근 날짜 순 목록에서 사건 × 페르소나마다 첫 행
    private static Map<ReactionKey, EventReactionParam> latestByKey(List<EventReactionParam> latestFirst) {
        Map<ReactionKey, EventReactionParam> result = new LinkedHashMap<>();
        for (EventReactionParam reaction : latestFirst) {
            result.putIfAbsent(new ReactionKey(reaction.getEvent().getEventId(), reaction.getPersona()), reaction);
        }
        return result;
    }

    private static ActiveEvent toActiveEvent(Event event, LocalDateTime open) {
        return new ActiveEvent(event.getEventId(), event.getDependencyType().name(), event.getCategory().name(),
                event.getTitle(), event.getAffectedSector() == null ? null : event.getAffectedSector().name(),
                event.getIntensity(), event.getDurationDays(),
                (int) ChronoUnit.DAYS.between(event.getScheduledAt().toLocalDate(), open.toLocalDate()));
    }
}
