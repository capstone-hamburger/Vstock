package com.example.vstock.infra.llm;

import com.example.vstock.domain.bot.entity.BotSide;
import com.example.vstock.domain.bot.entity.Persona;
import com.example.vstock.domain.bot.service.BotParameterProposal;
import com.example.vstock.domain.bot.service.BotParameterProvider;
import com.example.vstock.global.config.BotProperties;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/**
 * 설정값({@code vstock.bot.parameters})을 그대로 제안한다. 실제 LLM 호출은 하지 않는다.
 * LLM 연동 시 이 클래스를 대신할 {@link BotParameterProvider} 구현체를 만든다.
 */
@Component
@RequiredArgsConstructor
public class FixedBotParameterProvider implements BotParameterProvider {

    private final BotProperties botProperties;

    @Override
    public BotParameterProposal findProposal(Persona persona, BotSide side) {
        BotProperties.FixedParameter parameter = botProperties.parameter(persona, side);
        return new BotParameterProposal(parameter.midPrice(), parameter.priceStep(), parameter.ratePerMinute());
    }
}
