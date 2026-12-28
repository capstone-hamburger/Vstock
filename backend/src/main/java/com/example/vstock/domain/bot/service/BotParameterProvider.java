package com.example.vstock.domain.bot.service;

import com.example.vstock.domain.bot.entity.BotSide;
import com.example.vstock.domain.bot.entity.Persona;
import com.example.vstock.domain.stock.entity.Stock;

/**
 * 봇의 하루치 의사결정 파라미터를 제안한다. 개장 때 봇마다 한 번 호출된다.
 *
 * <p>설정값을 돌려주는 구현체와 LLM에게 묻는 구현체가 있다. LLM 구현체는 API 키가 있을 때만 LLM을 쓴다.
 * 반환값은 {@link BotParameterService}가 검증하므로 구현체는 검증하지 않아도 된다.
 */
public interface BotParameterProvider {

    BotParameterProposal findProposal(Persona persona, BotSide side);

    /**
     * 개장 때 {@link #findProposal}보다 먼저 한 번, 트랜잭션 밖에서 호출된다. LLM 호출처럼 오래 걸리는 준비를 여기서 한다.
     * 실패해도 개장은 계속된다.
     */
    default void prepare(Stock stock) {
    }
}
