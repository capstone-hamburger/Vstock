package com.example.vstock.infra.marketlog;

import com.example.vstock.domain.bot.entity.BotHolding;
import com.example.vstock.domain.bot.entity.Persona;
import com.example.vstock.domain.bot.repository.BotHoldingRepository;
import com.example.vstock.global.common.MarketTime;
import com.example.vstock.global.config.BotProperties;
import java.util.EnumMap;
import java.util.Map;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 시장 검증 로그 기록기 등록. 설정은 {@code vstock.bot.market-log}({@link BotProperties#marketLog()})를 쓴다.
 */
@Configuration
public class MarketLogConfig {

    @Bean
    public MarketLogRecorder marketLogRecorder(BotProperties botProperties, BotHoldingRepository botHoldingRepository) {
        BotProperties.MarketLog marketLog = botProperties.marketLog();
        return new MarketLogRecorder(marketLog.enabled(), new MarketCsvWriter(marketLog.directory()),
                () -> sumHoldingsByPersona(botHoldingRepository), MarketTime.ZONE);
    }

    private static Map<Persona, Integer> sumHoldingsByPersona(BotHoldingRepository botHoldingRepository) {
        Map<Persona, Integer> holdings = new EnumMap<>(Persona.class);
        for (BotHolding holding : botHoldingRepository.findAll()) {
            holdings.merge(holding.getPersona(), holding.getQuantity(), Integer::sum);
        }
        return holdings;
    }
}
