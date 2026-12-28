package com.example.vstock.infra.llm;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * LLM(Gemini) 설정 ({@code vstock.llm.*}).
 *
 * <p>API 키가 없으면 LLM을 쓰지 않는다({@link #isEnabled()}). LLM은 봇 값을 정하는 보조 수단이라, 키가 없거나
 * 잘못돼도 앱은 기동해야 한다.
 *
 * @param apiKey      Gemini API 키. 환경변수 {@code GEMINI_API_KEY}로 주입한다
 * @param model       모델 이름
 * @param baseUrl     Gemini API 주소
 * @param timeout     연결과 응답을 각각 기다리는 시간
 * @param temperature 답변의 무작위성. 낮을수록 같은 입력에 비슷한 값이 나온다
 * @param maxAttempts 첫 호출을 포함한 최대 시도 횟수. 무료 등급은 붐빌 때 503이 자주 나와 여러 번 시도한다
 * @param retryWait   다시 부르기 전에 기다리는 시간
 */
@ConfigurationProperties("vstock.llm")
public record LlmProperties(
        String apiKey,
        @DefaultValue("gemini-3.5-flash-lite") String model,
        @DefaultValue("https://generativelanguage.googleapis.com") String baseUrl,
        @DefaultValue("20s") Duration timeout,
        @DefaultValue("0.4") double temperature,
        @DefaultValue("3") int maxAttempts,
        @DefaultValue("3s") Duration retryWait) {

    public LlmProperties {
        apiKey = apiKey == null ? "" : apiKey.strip();
        if (timeout.isNegative() || timeout.isZero()) {
            throw new IllegalArgumentException("vstock.llm.timeout은 0보다 커야 합니다.");
        }
        if (maxAttempts <= 0) {
            throw new IllegalArgumentException("vstock.llm.max-attempts는 0보다 커야 합니다.");
        }
        if (retryWait.isNegative()) {
            throw new IllegalArgumentException("vstock.llm.retry-wait는 0 이상이어야 합니다.");
        }
    }

    public boolean isEnabled() {
        return !apiKey.isEmpty();
    }

    @Override
    public String toString() {
        return "LlmProperties[apiKey=" + (isEnabled() ? "****" : "없음") + ", model=" + model + ", timeout=" + timeout
                + ", temperature=" + temperature + ", maxAttempts=" + maxAttempts + "]";
    }
}
