package com.example.vstock.domain.bot.service;

import com.example.vstock.domain.bot.decision.DecisionParameter;
import com.example.vstock.domain.bot.entity.Bot;
import com.example.vstock.domain.bot.entity.BotParameter;
import com.example.vstock.domain.bot.repository.BotParameterRepository;
import com.example.vstock.domain.bot.repository.BotRepository;
import com.example.vstock.domain.stock.entity.Stock;
import com.example.vstock.global.common.MarketRules;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 개장 절차 ②단계: 봇별 파라미터를 받아 검증하고 그날 적용할 값을 저장한다.
 *
 * <ul>
 *   <li>검증: {@code step > 0}, {@code rate > 0}, {@code midPrice}가 기준가의 가격제한폭 안</li>
 *   <li>검증 실패(공급자 예외 포함) → 그 봇의 가장 최근 값을 그대로 쓰고 경고 로그 (Q12). 최근 값은 다시 검증하지 않는다</li>
 *   <li>최근 값도 없으면 그 봇은 그날 쉰다 (Q10)</li>
 *   <li>적용한 값은 항상 오늘 날짜(validFrom~validTo)로 새 행을 추가한다. 기존 행은 덮어쓰지 않는다</li>
 *   <li>비활성 봇은 제외한다</li>
 * </ul>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class BotParameterService {

    private final BotRepository botRepository;
    private final BotParameterRepository botParameterRepository;
    private final BotParameterProvider botParameterProvider;
    private final MarketRules marketRules;

    /**
     * 공급자가 오늘의 값을 준비하게 한다(LLM 호출 등). 응답을 기다리는 동안 DB 연결을 잡고 있지 않도록 트랜잭션 밖에서
     * {@link #applyTodayParameters}보다 먼저 호출한다. 실패하면 경고만 남기고, 봇은 이전 값으로 돈다.
     */
    public void prepareTodayParameters(Stock stock) {
        try {
            botParameterProvider.prepare(stock);
        } catch (RuntimeException e) {
            log.warn("봇 파라미터 준비 실패", e);
        }
    }

    /**
     * @param stock     파라미터를 적용할 종목. 기준가로 midPrice를 검증한다
     * @param validFrom 오늘 개장 시각
     * @param validTo   오늘 폐장 시각
     * @return 봇 ID → 오늘 적용할 파라미터. 쉬는 봇은 들어 있지 않다
     */
    @Transactional
    public Map<Long, DecisionParameter> applyTodayParameters(Stock stock, LocalDateTime validFrom, LocalDateTime validTo) {
        long basePrice = stock.getBasePrice();
        Map<Long, DecisionParameter> applied = new LinkedHashMap<>();
        for (Bot bot : botRepository.findAll()) {
            if (!bot.isActive()) {
                continue;
            }
            resolveParameter(bot, basePrice).ifPresent(parameter -> {
                botParameterRepository.save(new BotParameter(bot, parameter.midPrice(), parameter.priceStep(),
                        parameter.ratePerMinute(), validFrom, validTo));
                applied.put(bot.getBotId(), parameter);
            });
        }
        log.info("오늘의 봇 파라미터 적용: {}개 봇, 기준가={}", applied.size(), basePrice);
        return applied;
    }

    private Optional<DecisionParameter> resolveParameter(Bot bot, long basePrice) {
        BotParameterProposal proposal = null;
        String error;
        try {
            proposal = botParameterProvider.findProposal(bot.getPersona(), bot.getSide());
            error = validate(proposal, basePrice);
        } catch (RuntimeException e) {
            error = "파라미터 공급 실패: " + e.getMessage();
        }
        if (error == null) {
            return Optional.of(new DecisionParameter(proposal.midPrice(), proposal.priceStep(), proposal.ratePerMinute()));
        }

        Optional<BotParameter> previous = botParameterRepository.findTopByBotOrderByValidFromDesc(bot);
        if (previous.isEmpty()) {
            log.warn("봇 파라미터 검증 실패, 이전 값도 없어 오늘은 쉽니다. bot={}, 이유={}, 제안={}",
                    bot.getName(), error, proposal);
            return Optional.empty();
        }
        BotParameter last = previous.get();
        log.warn("봇 파라미터 검증 실패, 이전 값을 사용합니다. bot={}, 이유={}, 제안={}, 이전 값=(mid={}, step={}, rate={})",
                bot.getName(), error, proposal, last.getMidPrice(), last.getPriceStep(), last.getRatePerMinute());
        return Optional.of(new DecisionParameter(last.getMidPrice(), last.getPriceStep(), last.getRatePerMinute()));
    }

    // 문제가 없으면 null, 있으면 이유
    private String validate(BotParameterProposal proposal, long basePrice) {
        if (proposal == null) {
            return "제안이 없습니다";
        }
        if (proposal.priceStep() <= 0) {
            return "priceStep은 0보다 커야 합니다";
        }
        if (!(proposal.ratePerMinute() > 0) || Double.isInfinite(proposal.ratePerMinute())) {
            return "ratePerMinute은 0보다 커야 합니다";
        }
        if (!marketRules.isWithinPriceLimit(proposal.midPrice(), basePrice)) {
            return "midPrice가 기준가의 가격제한폭(" + marketRules.lowerLimit(basePrice)
                    + "~" + marketRules.upperLimit(basePrice) + ")을 벗어났습니다";
        }
        return null;
    }
}
