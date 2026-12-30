package com.example.vstock.domain.event.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.example.vstock.domain.bot.entity.Persona;
import com.example.vstock.domain.event.entity.Event;
import com.example.vstock.domain.event.entity.EventReactionParam;
import com.example.vstock.domain.event.entity.EventStatus;
import com.example.vstock.domain.event.service.EventReactionService;
import com.example.vstock.domain.stock.entity.Sector;
import com.example.vstock.domain.event.entity.EventCategory;
import com.example.vstock.domain.event.entity.DependencyType;
import com.example.vstock.domain.event.repository.EventReactionParamRepository;
import com.example.vstock.domain.event.repository.EventRepository;
import com.example.vstock.domain.event.scheduler.AnnualEventScheduler;
import com.example.vstock.domain.event.scheduler.DailyReactionScheduler;
import com.example.vstock.domain.event.service.ActiveEventReaction;
import com.example.vstock.domain.event.service.EventReactionProvider;
import com.example.vstock.domain.event.service.EventScheduleService;
import com.example.vstock.domain.llm.entity.LlmCallLog;
import com.example.vstock.domain.llm.entity.LlmCallType;
import com.example.vstock.domain.llm.repository.LlmCallLogRepository;
import jakarta.persistence.EntityManager;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Comparator;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

/** 고정 샘플 LLM(FakeEventLlmClient)으로 연간 일정 → 상태 전이 → 반응값 → 조회 흐름을 확인한다. */
@SpringBootTest
@AutoConfigureMockMvc
@Transactional
class EventIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private EntityManager em;

    @Autowired
    private AnnualEventScheduler annualScheduler;

    @Autowired
    private DailyReactionScheduler dailyScheduler;

    @Autowired
    private EventRepository eventRepository;

    @Autowired
    private EventReactionParamRepository reactionRepository;

    @Autowired
    private LlmCallLogRepository llmCallLogRepository;

    @Autowired
    private EventReactionProvider eventReactionProvider;

    @Autowired
    private EventScheduleService eventScheduleService;

    @BeforeEach
    void clear() {
        em.createNativeQuery("delete from event_reaction_params").executeUpdate();
        em.createNativeQuery("delete from events").executeUpdate();
        em.createNativeQuery("delete from llm_call_logs").executeUpdate();
    }

    private Event first() {
        return eventRepository.findAll().stream().min(Comparator.comparing(Event::getScheduledAt)).orElseThrow();
    }

    @Test
    void 연간_일정은_만들어도_보이지_않다가_예정_시각에_공개되면_조회된다() throws Exception {
        int created = annualScheduler.run();

        assertThat(created).isEqualTo(8);
        assertThat(eventRepository.findAll()).allMatch(e -> e.getStatus() == EventStatus.SCHEDULED)
                .allMatch(e -> e.getScheduledAt().toLocalTime().toString().equals("09:00"));
        Event first = first();
        mockMvc.perform(get("/events")).andExpect(status().isOk())
                .andExpect(jsonPath("$.events", hasSize(0))).andExpect(jsonPath("$.totalCount").value(0));
        mockMvc.perform(get("/events/{id}", first.getEventId())).andExpect(status().isNotFound());

        // 예정 시각 1분 전에는 아직 공개되지 않는다
        dailyScheduler.updateStatuses(first.getScheduledAt().minusMinutes(1));
        mockMvc.perform(get("/events")).andExpect(jsonPath("$.events", hasSize(0)));

        LocalDateTime openAt = first.getScheduledAt();
        int reactions = dailyScheduler.run(openAt);
        em.flush();
        em.clear();

        assertThat(reactions).isEqualTo(Persona.values().length);
        mockMvc.perform(get("/events")).andExpect(status().isOk())
                .andExpect(jsonPath("$.events", hasSize(1)))
                .andExpect(jsonPath("$.events[0].eventId").value(first.getEventId()))
                .andExpect(jsonPath("$.events[0].title").value(first.getTitle()))
                .andExpect(jsonPath("$.events[0].body").doesNotExist())
                .andExpect(jsonPath("$.events[0].publishedAt").exists());
        mockMvc.perform(get("/events/{id}", first.getEventId())).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("PUBLISHED"))
                .andExpect(jsonPath("$.body").value(first.getBody()))
                .andExpect(jsonPath("$.dependencyType").value(first.getDependencyType().name()));
        mockMvc.perform(get("/events").param("sector", "MEDICAL")).andExpect(jsonPath("$.events", hasSize(0)));
        mockMvc.perform(get("/events").param("sector", "SHIPPING")).andExpect(status().isBadRequest());

        // 봇 연결 지점: 그날 진행 중인 사건과 페르소나 반응값
        List<ActiveEventReaction> active = eventReactionProvider.findActiveReactions(Persona.AGGRESSIVE, openAt);
        assertThat(active).singleElement().satisfies(reaction -> {
            assertThat(reaction.eventId()).isEqualTo(first.getEventId());
            assertThat(reaction.delayMinutes()).isEqualTo(10);
            assertThat(reaction.sensitivity()).isGreaterThan(BigDecimal.ONE);
        });

        // 끝나는 시각이 지나면 종료되지만 상세와 목록에는 남는다
        dailyScheduler.updateStatuses(first.endsAt().plusMinutes(1));
        em.flush();
        em.clear();
        mockMvc.perform(get("/events/{id}", first.getEventId())).andExpect(jsonPath("$.status").value("EXPIRED"));
        mockMvc.perform(get("/events")).andExpect(jsonPath("$.events", hasSize(1)));
    }

    @Test
    void 연말에_만든_일정이_남아_있으면_다음_해_1월_1일_정기_실행은_건너뛰고_다_지나면_다시_만든다() {
        LocalDateTime now = LocalDateTime.now();
        assertThat(eventScheduleService.createAnnualSchedule(now)).isEqualTo(8);

        LocalDateTime nextNewYear = LocalDate.of(now.getYear() + 1, 1, 1).atTime(8, 30);
        assertThat(eventScheduleService.createAnnualSchedule(nextNewYear)).isZero();
        assertThat(eventRepository.count()).isEqualTo(8);

        assertThat(eventScheduleService.createAnnualSchedule(now.plusYears(1).plusDays(1))).isEqualTo(8);
        assertThat(eventRepository.count()).isEqualTo(16);
    }

    @Test
    void 공개_전_일정이_남아_있으면_연간_일정을_다시_만들지_않는다() {
        assertThat(annualScheduler.run()).isEqualTo(8);

        assertThat(annualScheduler.run()).isZero();
        assertThat(eventRepository.count()).isEqualTo(8);
        assertThat(llmCallLogRepository.findAll()).filteredOn(log -> log.getCallType() == LlmCallType.ANNUAL_EVENT_SCHEDULE)
                .extracting(LlmCallLog::isApplied).containsExactly(true);
    }

    @Test
    void 일정을_다_공개했으면_1년이_안_지났어도_새_1년치를_만든다() {
        LocalDateTime now = LocalDateTime.now();
        assertThat(eventScheduleService.createAnnualSchedule(now)).isEqualTo(8);
        // 운영 테스트처럼 예정 시각을 모두 앞당겨 오늘 다 공개했다
        em.createNativeQuery("update events set scheduled_at = :at").setParameter("at", now.minusMinutes(30))
                .executeUpdate();
        em.clear();
        dailyScheduler.updateStatuses(now);
        em.flush();
        em.clear();
        assertThat(eventRepository.findAll()).noneMatch(e -> e.getStatus() == EventStatus.SCHEDULED);

        assertThat(eventScheduleService.createAnnualSchedule(now.plusMinutes(1))).isEqualTo(8);
        assertThat(eventRepository.count()).isEqualTo(16);
    }

    @Test
    void 같은_날_반응값은_다시_만들지_않고_다음_날은_변경_폭을_제한해_새로_쌓는다() {
        annualScheduler.run();
        Event first = first();
        LocalDateTime openAt = first.getScheduledAt();
        dailyScheduler.run(openAt);

        // 다음 날 비교를 위해 오늘 값을 크게 낮춰 둔다
        em.flush();
        em.createNativeQuery("update event_reaction_params set sensitivity = 0.100, delay_minutes = 200")
                .executeUpdate();
        em.clear();

        assertThat(dailyScheduler.run(openAt.plusHours(3))).isZero();
        assertThat(reactionRepository.count()).isEqualTo(3);

        assertThat(dailyScheduler.run(openAt.plusDays(1))).isEqualTo(3);
        em.flush();
        em.clear();
        List<EventReactionParam> today = reactionRepository.findLatestFirstUpTo(List.of(first.getEventId()),
                Persona.AGGRESSIVE, openAt.toLocalDate().plusDays(1));
        assertThat(today.getFirst().getAppliedDate()).isEqualTo(openAt.toLocalDate().plusDays(1));
        assertThat(today.getFirst().getSensitivity()).isEqualByComparingTo("0.400");
        assertThat(today.getFirst().getDelayMinutes()).isEqualTo(140);
        assertThat(llmCallLogRepository.findAll()).filteredOn(log -> log.getCallType() == LlmCallType.DAILY_EVENT_REACTION)
                .extracting(LlmCallLog::getValidationResult).extracting(Enum::name)
                .containsExactly("PASS", "FAIL_DELTA");
    }

    @Test
    void 장중에_공개된_사건은_그_시각부터_기본_반응값으로_봇에게_간다() {
        LocalDateTime tenAm = LocalDateTime.of(2031, 3, 4, 10, 0);
        Event news = new Event(DependencyType.INDEPENDENT, EventCategory.TECHNOLOGY, "장중 뉴스", "본문", Sector.IT, 3, 2,
                tenAm);
        em.persist(news);
        em.flush();

        assertThat(eventReactionProvider.findActiveReactions(Persona.MOMENTUM, tenAm.minusMinutes(30))).isEmpty();
        assertThat(eventReactionProvider.findActiveReactions(Persona.MOMENTUM, tenAm.plusMinutes(1)))
                .singleElement().satisfies(reaction -> {
                    assertThat(reaction.eventId()).isEqualTo(news.getEventId());
                    assertThat(reaction.sensitivity()).isEqualByComparingTo(EventReactionService.DEFAULT_SENSITIVITY);
                });
    }

    @Test
    void 진행_중인_사건이_없으면_반응값을_만들지_않는다() {
        assertThat(dailyScheduler.run(LocalDateTime.now())).isZero();
        assertThat(reactionRepository.count()).isZero();
        assertThat(eventReactionProvider.findActiveReactions(Persona.MOMENTUM, LocalDateTime.now()))
                .isEmpty();
    }

    @Test
    void 잘못된_조회_조건은_400이다() throws Exception {
        mockMvc.perform(get("/events").param("from", "2027-03-02T00:00:00").param("to", "2027-03-01T00:00:00"))
                .andExpect(status().isBadRequest());
        mockMvc.perform(get("/events").param("size", "500")).andExpect(status().isBadRequest());
        mockMvc.perform(get("/events").param("from", "어제")).andExpect(status().isBadRequest());
        mockMvc.perform(get("/events/{id}", 999_999)).andExpect(status().isNotFound());
    }
}
