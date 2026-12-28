package com.example.vstock.domain.event.llm;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.vstock.domain.bot.entity.Persona;
import com.example.vstock.domain.event.entity.DependencyType;
import com.example.vstock.domain.event.llm.ReactionDraft.PreviousValue;
import com.example.vstock.domain.event.llm.ReactionDraft.ReactionKey;
import com.example.vstock.domain.event.llm.dto.AnnualEventScheduleRequest;
import com.example.vstock.domain.event.llm.dto.AnnualEventScheduleResponse;
import com.example.vstock.domain.event.llm.dto.AnnualEventScheduleResponse.EventItem;
import com.example.vstock.domain.event.llm.dto.DailyReactionRequest;
import com.example.vstock.domain.event.llm.dto.DailyReactionRequest.ActiveEvent;
import com.example.vstock.domain.event.llm.dto.DailyReactionResponse;
import com.example.vstock.domain.event.llm.dto.DailyReactionResponse.ReactionItem;
import com.example.vstock.domain.llm.entity.LlmValidationResult;
import com.example.vstock.domain.stock.entity.Sector;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

class EventLlmResponseValidatorTest {

    private static final LocalDateTime NOW = LocalDateTime.of(2027, 1, 1, 8, 30);
    private static final String VALID_AT = "2027-07-14T09:00:00";

    private final EventLlmResponseValidator validator = new EventLlmResponseValidator();

    private static EventItem item(String type, String category, String sector, Integer intensity, Integer days,
                                  String at) {
        return new EventItem(type, category, "제목", "본문", sector, intensity, days, at);
    }

    private static EventItem independent() {
        return item("INDEPENDENT", "DISASTER", "IT", 4, 7, VALID_AT);
    }

    private static EventItem dependent() {
        return item("DEPENDENT", "RATE_CHANGE", "FINANCE", 3, 10, VALID_AT);
    }

    private EventLlmValidation<EventDraft> annual(EventItem... items) {
        return validator.validateAnnualSchedule(new AnnualEventScheduleResponse(List.of(items)), NOW);
    }

    @Nested
    class 연간_일정 {

        @Test
        void 올바른_응답은_PASS이고_값을_그대로_쓴다() {
            EventLlmValidation<EventDraft> result = annual(independent(), dependent());

            assertThat(result.result()).isEqualTo(LlmValidationResult.PASS);
            assertThat(result.values()).hasSize(2);
            EventDraft first = result.values().getFirst();
            assertThat(first.dependencyType()).isEqualTo(DependencyType.INDEPENDENT);
            assertThat(first.affectedSector()).isEqualTo(Sector.IT);
            assertThat(first.scheduledAt()).isEqualTo(LocalDateTime.parse(VALID_AT));
        }

        @Test
        void 섹터가_비어_있으면_시장_전체_사건이다() {
            EventLlmValidation<EventDraft> result = annual(item("INDEPENDENT", "WAR", null, 5, 3, VALID_AT),
                    item("INDEPENDENT", "WAR", " ", 5, 3, VALID_AT));

            assertThat(result.result()).isEqualTo(LlmValidationResult.PASS);
            assertThat(result.values()).allMatch(draft -> draft.affectedSector() == null);
        }

        @Test
        void 필수_값_누락이나_enum에_없는_값이나_날짜_형식_오류는_FAIL_FORMAT이다() {
            assertThat(annual(item("INDEPENDENT", "DISASTER", "IT", null, 7, VALID_AT)).result())
                    .isEqualTo(LlmValidationResult.FAIL_FORMAT);
            assertThat(annual(item("SOMETIMES", "DISASTER", "IT", 3, 7, VALID_AT)).result())
                    .isEqualTo(LlmValidationResult.FAIL_FORMAT);
            assertThat(annual(item("INDEPENDENT", "ALIENS", "IT", 3, 7, VALID_AT)).result())
                    .isEqualTo(LlmValidationResult.FAIL_FORMAT);
            assertThat(annual(item("INDEPENDENT", "DISASTER", "SHIPPING", 3, 7, VALID_AT)).result())
                    .isEqualTo(LlmValidationResult.FAIL_FORMAT);
            assertThat(annual(item("INDEPENDENT", "DISASTER", "IT", 3, 7, "7월 14일")).result())
                    .isEqualTo(LlmValidationResult.FAIL_FORMAT);
            assertThat(annual(new EventItem("INDEPENDENT", "DISASTER", "", "본문", null, 3, 7, VALID_AT)).result())
                    .isEqualTo(LlmValidationResult.FAIL_FORMAT);
            assertThat(validator.validateAnnualSchedule(new AnnualEventScheduleResponse(List.of()), NOW).result())
                    .isEqualTo(LlmValidationResult.FAIL_FORMAT);
            assertThat(validator.validateAnnualSchedule(null, NOW).result()).isEqualTo(LlmValidationResult.FAIL_FORMAT);
        }

        @Test
        void 형식_오류가_하나라도_있으면_응답_전체를_쓰지_않는다() {
            EventLlmValidation<EventDraft> result = annual(independent(),
                    item("INDEPENDENT", "DISASTER", "IT", 3, 7, null));

            assertThat(result.isUsable()).isFalse();
            assertThat(result.values()).isEmpty();
        }

        @Test
        void 범위를_벗어난_값은_경계값으로_보정하고_FAIL_RANGE로_남긴다() {
            EventLlmValidation<EventDraft> result = annual(
                    item("INDEPENDENT", "DISASTER", "IT", 9, 0, "2026-06-01T09:00:00"),
                    item("INDEPENDENT", "POLICY", "IT", 0, 45, "2029-01-01T09:00:00"));

            assertThat(result.result()).isEqualTo(LlmValidationResult.FAIL_RANGE);
            assertThat(result.isUsable()).isTrue();
            EventDraft past = result.values().get(0);
            EventDraft far = result.values().get(1);
            assertThat(past.intensity()).isEqualTo(5);
            assertThat(past.durationDays()).isEqualTo(1);
            assertThat(past.scheduledAt()).isEqualTo(NOW);
            assertThat(far.intensity()).isEqualTo(1);
            assertThat(far.durationDays()).isEqualTo(30);
            assertThat(far.scheduledAt()).isEqualTo(NOW.plusYears(1));
        }

        @Test
        void 비종속_사건이_절반_미만이면_FAIL_FORMAT이고_절반이면_통과한다() {
            assertThat(annual(independent(), dependent(), dependent()).result())
                    .isEqualTo(LlmValidationResult.FAIL_FORMAT);
            assertThat(annual(dependent()).result()).isEqualTo(LlmValidationResult.FAIL_FORMAT);
            assertThat(annual(independent(), dependent()).result()).isEqualTo(LlmValidationResult.PASS);
        }
    }

    @Nested
    class 일일_반응값 {

        private static final Set<Long> ACTIVE = Set.of(101L, 102L);

        private EventLlmValidation<ReactionDraft> daily(Map<ReactionKey, PreviousValue> previous,
                                                       ReactionItem... items) {
            return validator.validateDailyReactions(new DailyReactionResponse(List.of(items)), ACTIVE, previous);
        }

        private static ReactionItem reaction(Long eventId, String persona, String sensitivity, Integer delay) {
            return new ReactionItem(eventId, persona, sensitivity == null ? null : new BigDecimal(sensitivity), delay);
        }

        @Test
        void 올바른_응답은_PASS다() {
            EventLlmValidation<ReactionDraft> result = daily(Map.of(), reaction(101L, "AGGRESSIVE", "1.25", 30),
                    reaction(102L, "CONSERVATIVE", "0.4", 120));

            assertThat(result.result()).isEqualTo(LlmValidationResult.PASS);
            assertThat(result.values()).containsExactly(
                    new ReactionDraft(101L, Persona.AGGRESSIVE, new BigDecimal("1.250"), 30),
                    new ReactionDraft(102L, Persona.CONSERVATIVE, new BigDecimal("0.400"), 120));
        }

        @Test
        void 없는_페르소나나_진행_중이_아닌_사건이나_누락이나_중복은_FAIL_FORMAT이다() {
            assertThat(daily(Map.of(), reaction(101L, "TREND_FOLLOWER", "1.0", 30)).result())
                    .isEqualTo(LlmValidationResult.FAIL_FORMAT);
            assertThat(daily(Map.of(), reaction(999L, "AGGRESSIVE", "1.0", 30)).result())
                    .isEqualTo(LlmValidationResult.FAIL_FORMAT);
            assertThat(daily(Map.of(), reaction(null, "AGGRESSIVE", "1.0", 30)).result())
                    .isEqualTo(LlmValidationResult.FAIL_FORMAT);
            assertThat(daily(Map.of(), reaction(101L, "AGGRESSIVE", null, 30)).result())
                    .isEqualTo(LlmValidationResult.FAIL_FORMAT);
            assertThat(daily(Map.of(), reaction(101L, "AGGRESSIVE", "1.0", null)).result())
                    .isEqualTo(LlmValidationResult.FAIL_FORMAT);
            assertThat(daily(Map.of(), reaction(101L, "AGGRESSIVE", "1.0", 30), reaction(101L, "AGGRESSIVE", "1.1", 20))
                    .result()).isEqualTo(LlmValidationResult.FAIL_FORMAT);
            assertThat(validator.validateDailyReactions(new DailyReactionResponse(List.of()), ACTIVE, Map.of())
                    .result()).isEqualTo(LlmValidationResult.FAIL_FORMAT);
        }

        @Test
        void 범위를_벗어난_값은_경계값으로_보정하고_FAIL_RANGE로_남긴다() {
            EventLlmValidation<ReactionDraft> result = daily(Map.of(), reaction(101L, "AGGRESSIVE", "3.5", -10),
                    reaction(102L, "MOMENTUM", "-0.2", 500));

            assertThat(result.result()).isEqualTo(LlmValidationResult.FAIL_RANGE);
            assertThat(result.values()).containsExactly(
                    new ReactionDraft(101L, Persona.AGGRESSIVE, new BigDecimal("2.000"), 0),
                    new ReactionDraft(102L, Persona.MOMENTUM, new BigDecimal("0.000"), 240));
        }

        @Test
        void 직전_값_대비_변경_폭을_제한하고_FAIL_DELTA로_남긴다() {
            Map<ReactionKey, PreviousValue> previous = Map.of(
                    new ReactionKey(101L, Persona.AGGRESSIVE), new PreviousValue(new BigDecimal("1.000"), 30),
                    new ReactionKey(102L, Persona.AGGRESSIVE), new PreviousValue(new BigDecimal("1.000"), 100));

            EventLlmValidation<ReactionDraft> result = daily(previous, reaction(101L, "AGGRESSIVE", "1.8", 200),
                    reaction(102L, "AGGRESSIVE", "0.5", 10));

            assertThat(result.result()).isEqualTo(LlmValidationResult.FAIL_DELTA);
            assertThat(result.values()).containsExactly(
                    new ReactionDraft(101L, Persona.AGGRESSIVE, new BigDecimal("1.300"), 90),
                    new ReactionDraft(102L, Persona.AGGRESSIVE, new BigDecimal("0.700"), 40));
        }

        @Test
        void 변경_폭_안이거나_직전_값이_없으면_그대로_쓴다() {
            Map<ReactionKey, PreviousValue> previous = Map.of(
                    new ReactionKey(101L, Persona.AGGRESSIVE), new PreviousValue(new BigDecimal("1.000"), 30));

            EventLlmValidation<ReactionDraft> result = daily(previous, reaction(101L, "AGGRESSIVE", "1.3", 90),
                    reaction(101L, "CONSERVATIVE", "1.9", 200));

            assertThat(result.result()).isEqualTo(LlmValidationResult.PASS);
            assertThat(result.values()).extracting(ReactionDraft::sensitivity)
                    .containsExactly(new BigDecimal("1.300"), new BigDecimal("1.900"));
        }

        @Test
        void 범위_보정_뒤에_변경_폭을_제한한다() {
            Map<ReactionKey, PreviousValue> previous = Map.of(
                    new ReactionKey(101L, Persona.AGGRESSIVE), new PreviousValue(new BigDecimal("1.900"), 230));

            EventLlmValidation<ReactionDraft> result = daily(previous, reaction(101L, "AGGRESSIVE", "5.0", 999));

            assertThat(result.result()).isEqualTo(LlmValidationResult.FAIL_RANGE);
            assertThat(result.values().getFirst()).isEqualTo(
                    new ReactionDraft(101L, Persona.AGGRESSIVE, new BigDecimal("2.000"), 240));
        }
    }

    @Test
    void Fake_응답은_검증을_그대로_통과한다() {
        FakeEventLlmClient fake = new FakeEventLlmClient();
        AnnualEventScheduleResponse schedule = fake.generateAnnualSchedule(new AnnualEventScheduleRequest(NOW,
                NOW.plusYears(1), LocalTime.of(9, 0), List.of(), List.of(), List.of(), 0.5));
        EventLlmValidation<EventDraft> annual = validator.validateAnnualSchedule(schedule, NOW);

        assertThat(annual.result()).isEqualTo(LlmValidationResult.PASS);
        assertThat(annual.values().getFirst().scheduledAt()).isEqualTo(LocalDateTime.of(2027, 1, 1, 9, 0));

        DailyReactionResponse reactions = fake.generateDailyReactions(new DailyReactionRequest(LocalDate.of(2027, 1, 1),
                List.of(new ActiveEvent(101L, "INDEPENDENT", "POLICY", "제목", "IT", 5, 7, 0)),
                List.of("AGGRESSIVE", "CONSERVATIVE", "MOMENTUM"), List.of()));
        EventLlmValidation<ReactionDraft> daily = validator.validateDailyReactions(reactions, Set.of(101L), Map.of());

        assertThat(daily.result()).isEqualTo(LlmValidationResult.PASS);
        assertThat(daily.values()).hasSize(3);
    }
}
