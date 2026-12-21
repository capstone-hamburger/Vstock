package com.example.vstock.global.config;

import com.example.vstock.domain.bot.decision.BotDecisionMaker;
import com.example.vstock.domain.bot.runner.OrderRateLimiter;
import com.example.vstock.global.common.MarketRules;
import java.util.SplittableRandom;
import java.util.random.RandomGenerator;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 봇·장 운영 설정 등록. 장 규칙({@link MarketRules})은 설정값으로 한 번 만들어 빈으로 공유한다.
 *
 * <p>봇 난수는 봇 러너 스레드 1개에서만 쓰므로 스레드 안전하지 않은 {@link SplittableRandom} 하나를 의사결정과
 * 호출 간격에 같이 쓴다.
 */
@Configuration
@EnableConfigurationProperties(BotProperties.class)
public class BotConfig {

    @Bean
    public MarketRules marketRules(BotProperties properties) {
        return properties.market().toRules();
    }

    @Bean
    public RandomGenerator botRandom() {
        return new SplittableRandom();
    }

    @Bean
    public BotDecisionMaker botDecisionMaker(MarketRules marketRules, BotProperties properties,
                                             RandomGenerator botRandom) {
        return new BotDecisionMaker(marketRules, properties.repeatProbabilityCap(), botRandom);
    }

    @Bean
    public OrderRateLimiter orderRateLimiter(BotProperties properties) {
        return new OrderRateLimiter(properties.ordersPerSecond(), System::nanoTime);
    }
}
