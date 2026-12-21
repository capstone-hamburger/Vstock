package com.example.vstock.domain.bot.service;

import com.example.vstock.domain.bot.entity.BotSide;
import com.example.vstock.domain.bot.entity.Persona;

/**
 * 봇의 하루치 의사결정 파라미터를 제안한다. 개장 때 봇마다 한 번 호출된다.
 *
 * <p>지금은 설정값을 돌려주는 구현체만 있고, LLM 연동 시 이 인터페이스의 구현체를 바꾼다.
 * 반환값은 {@link BotParameterService}가 검증하므로 구현체는 검증하지 않아도 된다.
 */
public interface BotParameterProvider {

    BotParameterProposal findProposal(Persona persona, BotSide side);
}
