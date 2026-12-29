package com.example.vstock.infra.llm;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.example.vstock.domain.event.llm.EventLlmResponseValidator;
import com.example.vstock.domain.event.llm.dto.AnnualEventScheduleRequest;
import com.example.vstock.domain.event.llm.dto.AnnualEventScheduleResponse;
import com.example.vstock.domain.event.llm.dto.DailyReactionRequest;
import com.example.vstock.domain.event.llm.dto.DailyReactionRequest.ActiveEvent;
import com.example.vstock.domain.event.llm.dto.DailyReactionRequest.PreviousReaction;
import com.example.vstock.domain.event.llm.dto.DailyReactionResponse;
import com.example.vstock.domain.llm.entity.LlmValidationResult;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class GeminiEventLlmClientTest {

    private static final LocalDateTime NOW = LocalDateTime.of(2027, 1, 1, 8, 30);
    private static final AnnualEventScheduleRequest ANNUAL = new AnnualEventScheduleRequest(NOW, NOW.plusYears(1),
            LocalTime.of(9, 0), List.of("DEPENDENT", "INDEPENDENT"), List.of("POLICY", "RATE_CHANGE"),
            List.of("FINANCE", "IT", "MEDICAL"), 0.5);
    private static final DailyReactionRequest DAILY = new DailyReactionRequest(LocalDate.of(2027, 1, 5),
            List.of(new ActiveEvent(7L, "INDEPENDENT", "POLICY", "정부, 디지털 산업 지원", "IT", 3, 7, 4)),
            List.of("AGGRESSIVE", "CONSERVATIVE"),
            List.of(new PreviousReaction(7L, "AGGRESSIVE", new BigDecimal("1.200"), 20, LocalDate.of(2027, 1, 4))));

    private final GeminiClient gemini = mock(GeminiClient.class);

    private GeminiEventLlmClient client(String apiKey) {
        return new GeminiEventLlmClient(gemini, new LlmProperties(apiKey, "gemini-test", "http://localhost",
                Duration.ofSeconds(1), 0.4, 3, Duration.ZERO));
    }

    @Test
    void 연간_일정_응답을_DTO로_옮기고_검증기를_통과한다() {
        when(gemini.generateJson(anyString(), any())).thenReturn("""
                {"events": [
                  {"dependencyType": "INDEPENDENT", "category": "POLICY", "title": "정부, 디지털 산업 지원",
                   "body": "정부가 지원책을 발표했다.", "affectedSector": "IT", "intensity": 3, "durationDays": 7,
                   "scheduledAt": "2027-03-02T09:00:00"},
                  {"dependencyType": "DEPENDENT", "category": "RATE_CHANGE", "title": "기준금리 인상",
                   "body": "중앙은행이 금리를 올렸다.", "affectedSector": "", "intensity": 2, "durationDays": 10,
                   "scheduledAt": "2027-05-03T09:00:00"}
                ]}""");

        AnnualEventScheduleResponse response = client("key").generateAnnualSchedule(ANNUAL);

        assertThat(response.events()).hasSize(2);
        assertThat(response.events().get(1).affectedSector()).isEmpty();
        var validation = new EventLlmResponseValidator().validateAnnualSchedule(response, NOW);
        assertThat(validation.result()).isEqualTo(LlmValidationResult.PASS);
        assertThat(validation.values().get(1).affectedSector()).isNull();
    }

    @Test
    void 프롬프트에_비종속_비율과_범위를_적고_스키마로_형식을_정한다() {
        when(gemini.generateJson(anyString(), any())).thenReturn("{\"events\": []}");
        client("key").generateAnnualSchedule(ANNUAL);

        ArgumentCaptor<String> prompt = ArgumentCaptor.forClass(String.class);
        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<String, Object>> schema = ArgumentCaptor.forClass(Map.class);
        verify(gemini).generateJson(prompt.capture(), schema.capture());
        assertThat(prompt.getValue()).contains("절반 이상", "2027-01-01T08:30", "09:00", "FINANCE, IT, MEDICAL",
                "POLICY, RATE_CHANGE", "실존");
        assertThat(schema.getValue()).containsKey("properties");
        assertThat(schema.getValue().toString()).contains("events", "scheduledAt", "INTEGER");
    }

    @Test
    void 타입이_다른_값은_null로_두어_검증기가_형식_오류로_처리한다() {
        when(gemini.generateJson(anyString(), any())).thenReturn("""
                {"events": [{"dependencyType": "INDEPENDENT", "category": "POLICY", "title": "제목", "body": "본문",
                  "affectedSector": "IT", "intensity": "세다", "durationDays": 7.5, "scheduledAt": 20270302}]}""");

        AnnualEventScheduleResponse response = client("key").generateAnnualSchedule(ANNUAL);

        assertThat(response.events().getFirst().intensity()).isNull();
        assertThat(response.events().getFirst().durationDays()).isNull();
        assertThat(response.events().getFirst().scheduledAt()).isNull();
        assertThat(new EventLlmResponseValidator().validateAnnualSchedule(response, NOW).result())
                .isEqualTo(LlmValidationResult.FAIL_FORMAT);
    }

    @Test
    void 반응값_응답을_DTO로_옮기고_프롬프트에_사건과_직전_값을_적는다() {
        when(gemini.generateJson(anyString(), any())).thenReturn("""
                {"reactions": [{"eventId": 7, "persona": "AGGRESSIVE", "sensitivity": 1.35, "delayMinutes": 15},
                               {"eventId": 7, "persona": "CONSERVATIVE", "sensitivity": 0.6, "delayMinutes": 120}]}""");

        DailyReactionResponse response = client("key").generateDailyReactions(DAILY);

        assertThat(response.reactions()).hasSize(2);
        assertThat(response.reactions().getFirst().sensitivity()).isEqualByComparingTo("1.35");
        assertThat(new EventLlmResponseValidator().validateDailyReactions(response, Set.of(7L), Map.of()).result())
                .isEqualTo(LlmValidationResult.PASS);
        ArgumentCaptor<String> prompt = ArgumentCaptor.forClass(String.class);
        verify(gemini).generateJson(prompt.capture(), any());
        assertThat(prompt.getValue()).contains("eventId 7", "정부, 디지털 산업 지원", "7일 중 5일째",
                "sensitivity 1.200, delayMinutes 20", "AGGRESSIVE", "CONSERVATIVE");
    }

    @Test
    void 일시적인_오류는_설정한_횟수까지_다시_부르고_JSON이_아니어도_다시_부른다() {
        when(gemini.generateJson(anyString(), any()))
                .thenThrow(new LlmCallException("HTTP 503", true))
                .thenReturn("JSON 아님")
                .thenReturn("{\"reactions\": []}");

        assertThat(client("key").generateDailyReactions(DAILY).reactions()).isEmpty();
        verify(gemini, times(3)).generateJson(anyString(), any());
    }

    @Test
    void 끝내_실패하거나_다시_보내도_같은_오류면_예외를_던진다() {
        when(gemini.generateJson(anyString(), any())).thenThrow(new LlmCallException("HTTP 503", true));
        assertThatThrownBy(() -> client("key").generateDailyReactions(DAILY)).isInstanceOf(LlmCallException.class);
        verify(gemini, times(3)).generateJson(anyString(), any());

        GeminiClient other = mock(GeminiClient.class);
        when(other.generateJson(anyString(), any())).thenThrow(new LlmCallException("HTTP 400", false));
        GeminiEventLlmClient badRequest = new GeminiEventLlmClient(other, new LlmProperties("key", "m", "http://x",
                Duration.ofSeconds(1), 0.4, 3, Duration.ZERO));
        assertThatThrownBy(() -> badRequest.generateAnnualSchedule(ANNUAL)).isInstanceOf(LlmCallException.class);
        verify(other, times(1)).generateJson(anyString(), any());
    }

    @Test
    void 키가_없으면_부르지_않고_예외를_던진다() {
        assertThatThrownBy(() -> client("").generateAnnualSchedule(ANNUAL)).isInstanceOf(LlmCallException.class)
                .hasMessageContaining("GEMINI_API_KEY");
        verify(gemini, never()).generateJson(anyString(), any());
    }
}
