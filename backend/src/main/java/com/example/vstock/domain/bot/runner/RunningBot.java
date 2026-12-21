package com.example.vstock.domain.bot.runner;

import com.example.vstock.domain.bot.decision.DecisionParameter;
import com.example.vstock.domain.bot.entity.Bot;
import com.example.vstock.domain.bot.entity.BotSide;
import com.example.vstock.domain.bot.entity.Persona;

/**
 * 장중에 돌아가는 봇 1개와 그날 적용된 파라미터.
 *
 * @param bot       봇 엔티티 (주문 저장에 쓴다)
 * @param parameter 그날 적용된 파라미터
 * @param priceBand 주문 가격이 현재가에서 벗어날 수 있는 최대 금액(원, 페르소나별 설정값)
 */
public record RunningBot(Bot bot, DecisionParameter parameter, long priceBand) {

    public String name() {
        return bot.getName();
    }

    public Persona persona() {
        return bot.getPersona();
    }

    public BotSide side() {
        return bot.getSide();
    }
}
