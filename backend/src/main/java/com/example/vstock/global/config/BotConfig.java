package com.example.vstock.global.config;

import com.example.vstock.global.common.MarketRules;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 봇·장 운영 설정 등록. 장 규칙({@link MarketRules})은 설정값으로 한 번 만들어 빈으로 공유한다.
 */
@Configuration
@EnableConfigurationProperties(BotProperties.class)
public class BotConfig {

    @Bean
    public MarketRules marketRules(BotProperties properties) {
        return properties.market().toRules();
    }
}
