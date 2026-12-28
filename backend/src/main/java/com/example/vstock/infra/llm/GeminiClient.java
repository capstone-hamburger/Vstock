package com.example.vstock.infra.llm;

import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.http.MediaType;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Gemini {@code generateContent} 호출. 프롬프트와 응답 형식(JSON 스키마)을 보내고 모델이 쓴 JSON 문장을 받는다.
 *
 * <p>스키마를 지정해도 값이 적절하다는 보장은 없으므로, 받는 쪽에서 범위를 검증한다.
 * API 키는 헤더로만 보내 주소나 로그에 남지 않게 한다.
 */
public class GeminiClient {

    // 다시 보내도 결과가 같은 오류: 요청 형식, 인증, 권한, 모델 이름
    private static final Set<Integer> NOT_RETRYABLE = Set.of(400, 401, 403, 404);
    private static final int MAX_ERROR_LENGTH = 300;

    private final RestClient restClient;
    private final LlmProperties properties;
    private final JsonMapper mapper = JsonMapper.builder().build();

    GeminiClient(RestClient.Builder builder, LlmProperties properties) {
        this.restClient = builder.baseUrl(properties.baseUrl()).build();
        this.properties = properties;
    }

    /**
     * @param prompt         보낼 문장
     * @param responseSchema 응답 JSON의 스키마 (Gemini가 받는 OpenAPI 형식)
     * @return 모델이 쓴 JSON 문장
     * @throws LlmCallException 호출 실패나 빈 응답
     */
    public String generateJson(String prompt, Map<String, Object> responseSchema) {
        Map<String, Object> body = Map.of(
                "contents", List.of(Map.of("role", "user", "parts", List.of(Map.of("text", prompt)))),
                "generationConfig", Map.of(
                        "temperature", properties.temperature(),
                        "responseMimeType", MediaType.APPLICATION_JSON_VALUE,
                        "responseSchema", responseSchema));
        String response;
        try {
            response = restClient.post()
                    .uri("/v1beta/models/{model}:generateContent", properties.model())
                    .header("x-goog-api-key", properties.apiKey())
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(mapper.writeValueAsString(body))
                    .retrieve()
                    .body(String.class);
        } catch (RestClientResponseException e) {
            int status = e.getStatusCode().value();
            throw new LlmCallException("HTTP " + status + " " + abbreviate(e.getResponseBodyAsString()),
                    !NOT_RETRYABLE.contains(status), e);
        } catch (RestClientException e) {
            throw new LlmCallException("연결 실패: " + e.getMessage(), true, e);
        }
        return extractText(response);
    }

    // 생각 과정(thought) 조각은 빼고 답변 조각만 잇는다
    private String extractText(String response) {
        JsonNode root;
        try {
            root = mapper.readTree(response == null ? "" : response);
        } catch (JacksonException e) {
            throw new LlmCallException("응답을 읽을 수 없습니다: " + abbreviate(response), true, e);
        }
        JsonNode candidate = root.path("candidates").path(0);
        StringBuilder text = new StringBuilder();
        for (JsonNode part : candidate.path("content").path("parts")) {
            if (!part.path("thought").asBoolean(false)) {
                text.append(part.path("text").asString(""));
            }
        }
        if (text.toString().isBlank()) {
            throw new LlmCallException("응답이 비어 있습니다. finishReason=" + candidate.path("finishReason").asString("없음")
                    + ", blockReason=" + root.path("promptFeedback").path("blockReason").asString("없음"), true);
        }
        return text.toString();
    }

    private static String abbreviate(String text) {
        String oneLine = text == null ? "" : text.replaceAll("\\s+", " ").strip();
        return oneLine.length() <= MAX_ERROR_LENGTH ? oneLine : oneLine.substring(0, MAX_ERROR_LENGTH) + "...";
    }
}
