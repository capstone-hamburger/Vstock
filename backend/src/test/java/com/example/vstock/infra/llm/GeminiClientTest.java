package com.example.vstock.infra.llm;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import java.time.Duration;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

class GeminiClientTest {

    private static final LlmProperties PROPERTIES = new LlmProperties(
            "test-key", "test-model", "https://gemini.test", Duration.ofSeconds(1), 0.4, 2, Duration.ZERO);
    private static final Map<String, Object> SCHEMA = Map.of("type", "OBJECT");

    private final RestClient.Builder builder = RestClient.builder();
    private final MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
    private final GeminiClient client = new GeminiClient(builder, PROPERTIES);

    @Test
    void 키는_헤더로_보내고_JSON_형식을_요청한다() {
        server.expect(requestTo("https://gemini.test/v1beta/models/test-model:generateContent"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(header("x-goog-api-key", "test-key"))
                .andExpect(jsonPath("$.contents[0].parts[0].text").value("질문"))
                .andExpect(jsonPath("$.generationConfig.responseMimeType").value("application/json"))
                .andExpect(jsonPath("$.generationConfig.responseSchema.type").value("OBJECT"))
                .andRespond(withSuccess("""
                        {"candidates":[{"content":{"parts":[
                          {"text":"생각 중","thought":true},{"text":"{\\"a\\":"},{"text":"1}"}]}}]}
                        """, MediaType.APPLICATION_JSON));

        assertThat(client.generateJson("질문", SCHEMA)).isEqualTo("{\"a\":1}");
        server.verify();
    }

    @Test
    void 키나_모델_이름_오류는_다시_보내지_않게_알린다() {
        server.expect(requestTo("https://gemini.test/v1beta/models/test-model:generateContent"))
                .andRespond(withStatus(HttpStatus.FORBIDDEN).body("{\"error\":\"denied\"}"));

        LlmCallException error = catchThrowableOfType(LlmCallException.class,
                () -> client.generateJson("질문", SCHEMA));

        assertThat(error.isRetryable()).isFalse();
        assertThat(error).hasMessageContaining("403").hasMessageNotContaining("test-key");
    }

    @Test
    void 사용량_초과와_서버_오류는_다시_보낼_수_있다() {
        server.expect(requestTo("https://gemini.test/v1beta/models/test-model:generateContent"))
                .andRespond(withStatus(HttpStatus.TOO_MANY_REQUESTS));

        LlmCallException error = catchThrowableOfType(LlmCallException.class,
                () -> client.generateJson("질문", SCHEMA));

        assertThat(error.isRetryable()).isTrue();
    }

    @Test
    void 답변이_비어_있으면_실패로_알린다() {
        server.expect(requestTo("https://gemini.test/v1beta/models/test-model:generateContent"))
                .andRespond(withSuccess(
                        "{\"promptFeedback\":{\"blockReason\":\"SAFETY\"}}", MediaType.APPLICATION_JSON));

        LlmCallException error = catchThrowableOfType(LlmCallException.class,
                () -> client.generateJson("질문", SCHEMA));

        assertThat(error).hasMessageContaining("SAFETY");
    }

    @Test
    void 설정을_출력해도_키는_보이지_않는다() {
        assertThat(PROPERTIES.toString()).doesNotContain("test-key");
    }
}
