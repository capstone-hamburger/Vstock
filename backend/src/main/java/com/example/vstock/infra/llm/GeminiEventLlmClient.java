package com.example.vstock.infra.llm;

import com.example.vstock.domain.event.llm.EventLlmClient;
import com.example.vstock.domain.event.llm.dto.AnnualEventScheduleRequest;
import com.example.vstock.domain.event.llm.dto.AnnualEventScheduleResponse;
import com.example.vstock.domain.event.llm.dto.AnnualEventScheduleResponse.EventItem;
import com.example.vstock.domain.event.llm.dto.DailyReactionRequest;
import com.example.vstock.domain.event.llm.dto.DailyReactionResponse;
import com.example.vstock.domain.event.llm.dto.DailyReactionResponse.ReactionItem;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Gemini로 사건 일정과 반응값을 만든다. {@code vstock.event.llm-provider=gemini}일 때 등록되고, API 키는 봇 파라미터와 같은
 * {@code vstock.llm.api-key}(GEMINI_API_KEY)를 쓴다.
 *
 * <ul>
 *   <li>일시적인 오류(503 등)는 {@code vstock.llm.max-attempts}번까지 {@code retry-wait} 간격으로 다시 부른다.</li>
 *   <li>응답 JSON의 값은 타입만 맞춰 DTO로 옮긴다. 타입이 다르면 null로 두어 검증기가 형식 오류로 처리한다.</li>
 *   <li>키가 없거나 끝내 실패하면 {@link LlmCallException}을 던진다. 호출한 쪽이 기록하고 이전 값을 유지한다.</li>
 * </ul>
 */
@Slf4j
@Component
@ConditionalOnProperty(prefix = "vstock.event", name = "llm-provider", havingValue = "gemini")
@RequiredArgsConstructor
public class GeminiEventLlmClient implements EventLlmClient {

    private final GeminiClient geminiClient;
    private final LlmProperties llmProperties;

    private final JsonMapper mapper = JsonMapper.builder().build();

    @Override
    public AnnualEventScheduleResponse generateAnnualSchedule(AnnualEventScheduleRequest request) {
        JsonNode root = request(EventPrompt.annual(request), EventPrompt.annualSchema(), "연간 사건 일정");
        return new AnnualEventScheduleResponse(items(root.path("events"), node -> new EventItem(
                text(node, "dependencyType"), text(node, "category"), text(node, "title"), text(node, "body"),
                text(node, "affectedSector"), integer(node, "intensity"), integer(node, "durationDays"),
                text(node, "scheduledAt"))));
    }

    @Override
    public DailyReactionResponse generateDailyReactions(DailyReactionRequest request) {
        JsonNode root = request(EventPrompt.daily(request), EventPrompt.dailySchema(), "사건 반응값");
        return new DailyReactionResponse(items(root.path("reactions"), node -> new ReactionItem(
                node.path("eventId").isIntegralNumber() ? node.path("eventId").asLong() : null,
                text(node, "persona"),
                node.path("sensitivity").isNumber() ? node.path("sensitivity").decimalValue() : null,
                integer(node, "delayMinutes"))));
    }

    private JsonNode request(String prompt, Map<String, Object> schema, String purpose) {
        if (!llmProperties.isEnabled()) {
            throw new LlmCallException("GEMINI_API_KEY가 없어 " + purpose + "을 만들 수 없습니다.", false);
        }
        for (int attempt = 1; ; attempt++) {
            try {
                String answer = geminiClient.generateJson(prompt, schema);
                try {
                    return mapper.readTree(answer);
                } catch (JacksonException e) {
                    throw new LlmCallException("JSON 형식이 아닙니다.", true, e);
                }
            } catch (LlmCallException e) {
                log.warn("LLM {} 요청 실패 ({}/{}회): {}", purpose, attempt, llmProperties.maxAttempts(), e.getMessage());
                if (!e.isRetryable() || attempt >= llmProperties.maxAttempts()) {
                    throw e;
                }
                waitBeforeRetry(e);
            }
        }
    }

    private void waitBeforeRetry(LlmCallException cause) {
        try {
            Thread.sleep(llmProperties.retryWait());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw cause;
        }
    }

    private static <T> List<T> items(JsonNode array, Function<JsonNode, T> mapper) {
        if (!array.isArray()) {
            return null;
        }
        List<T> result = new ArrayList<>();
        for (JsonNode node : array) {
            result.add(node.isObject() ? mapper.apply(node) : null);
        }
        return result;
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node.path(field);
        return value.isString() ? value.asString() : null;
    }

    private static Integer integer(JsonNode node, String field) {
        JsonNode value = node.path(field);
        return value.isIntegralNumber() && value.canConvertToInt() ? value.asInt() : null;
    }
}
