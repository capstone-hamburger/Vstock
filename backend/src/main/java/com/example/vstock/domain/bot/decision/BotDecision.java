package com.example.vstock.domain.bot.decision;

import com.example.vstock.domain.bot.entity.BotSide;

/**
 * 봇 1회 호출의 판단 결과와 그 근거.
 *
 * @param side              매수 봇인지 매도 봇인지
 * @param u                 이번 호출의 난수. 0 이상 100 미만
 * @param intendedPrice     의향가 r (호가 단위로 맞추기 전)
 * @param probability       현재가에서의 이론 주문 확률 p (0~1)
 * @param repeatProbability 수량을 1씩 늘리는 반복 확률 p' = min(p, 상한)
 * @param price             주문 가격. 조건을 만족하지 않으면 null이고, 가격제한폭·보유 수량으로 빠진 경우에는
 *                          계산한 가격이 남는다
 * @param quantity          주문 수량. 주문하지 않으면 null
 * @param adjusted          주문 가격이 현재가 ± band로 잘렸는지. 거래 로그의 "→ 범위로 조정" 표시에 쓴다
 * @param skipReason        주문하지 않은 이유. 주문하면 null
 */
public record BotDecision(BotSide side, double u, double intendedPrice, double probability,
                          double repeatProbability, Long price, Integer quantity, boolean adjusted,
                          SkipReason skipReason) {

    public boolean isOrder() {
        return skipReason == null;
    }
}
