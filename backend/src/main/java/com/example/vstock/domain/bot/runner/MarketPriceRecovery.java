package com.example.vstock.domain.bot.runner;

import com.example.vstock.domain.bot.decision.BotDecisionMaker;
import com.example.vstock.domain.bot.entity.BotSide;
import com.example.vstock.domain.stock.dto.PriceResponse;
import com.example.vstock.domain.stock.service.LatestPriceStore;
import com.example.vstock.domain.stock.service.StockMessagePublisher;
import com.example.vstock.global.common.MarketRules;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/**
 * 봇이 거래할 수 없는 가격에 현재가가 묶였을 때 되돌릴 가격을 정한다.
 *
 * <p>현재가는 체결이 있어야 움직인다. 현재가가 봇의 기준 가격(P50)에서 너무 멀거나 가격제한폭 밖이면 매수나 매도
 * 한쪽이 주문하지 않아 체결이 없고, 그래서 현재가도 그대로라 봇끼리는 빠져나올 수 없다. 재시작해도 마지막 체결가를
 * 다시 읽어 같은 상태가 된다.
 *
 * <p>거래가 뜸할 뿐인 시장을 건드리지 않도록, {@link #STALL_TIMEOUT} 동안 체결이 없고 그동안 한쪽의 예상 주문이
 * 1건도 안 되는 가격일 때만 되돌린다.
 */
@Component
@RequiredArgsConstructor
public class MarketPriceRecovery {

    static final Duration STALL_TIMEOUT = Duration.ofMinutes(5);

    private final MarketRules marketRules;
    private final LatestPriceStore latestPriceStore;
    private final StockMessagePublisher messagePublisher;

    /** 마지막 체결과 봇 시작 중 늦은 시각부터 {@link #STALL_TIMEOUT}이 지났는지. */
    public boolean isStalled(Long stockId, Instant botsStartedAt, Instant now) {
        Instant since = latestPriceStore.findExecutedAt(stockId)
                .filter(executedAt -> executedAt.isAfter(botsStartedAt)).orElse(botsStartedAt);
        return !now.isBefore(since.plus(STALL_TIMEOUT));
    }

    /**
     * 되돌릴 현재가. 봇들의 P50 평균이고, 가격제한폭 안이면 양쪽이 다 주문할 수 있게 상·하한가에서 band만큼 떨어뜨린다.
     * 평균이 가격제한폭 밖이면 그대로 반환하므로 기준가도 함께 바꿔야 한다.
     *
     * @return 지금 가격에서 양쪽이 다 거래할 수 있으면 비어 있다
     */
    public Optional<Long> findRecoveryPrice(List<RunningBot> bots, long currentPrice, long basePrice) {
        boolean bothSides = bots.stream().map(RunningBot::side).distinct().count() == BotSide.values().length;
        if (!bothSides || (canTrade(bots, BotSide.BUYER, currentPrice, basePrice)
                && canTrade(bots, BotSide.SELLER, currentPrice, basePrice))) {
            return Optional.empty();
        }
        long price = marketRules.roundDownToTick(
                bots.stream().mapToLong(bot -> bot.parameter().midPrice()).average().orElseThrow());
        if (marketRules.isWithinPriceLimit(price, basePrice)) {
            long band = bots.stream().mapToLong(RunningBot::priceBand).max().orElseThrow();
            long lowest = marketRules.lowerLimit(basePrice) + band;
            long highest = marketRules.upperLimit(basePrice) - band;
            if (lowest <= highest) {
                price = Math.clamp(price, lowest, highest);
            }
        }
        return price == currentPrice ? Optional.empty() : Optional.of(price);
    }

    /** 현재가를 바꾸고 화면에 알린다. 체결이 아니므로 봉과 거래량에는 반영되지 않는다. */
    public void updatePrice(Long stockId, long price, Instant now) {
        if (latestPriceStore.update(stockId, price, now)) {
            messagePublisher.publishPrice(stockId, new PriceResponse(stockId, price, 0, now.toEpochMilli()));
        }
    }

    private boolean canTrade(List<RunningBot> bots, BotSide side, long currentPrice, long basePrice) {
        double ordersPerMinute = bots.stream().filter(bot -> bot.side() == side)
                .mapToDouble(bot -> bot.parameter().ratePerMinute() * orderProbability(bot, currentPrice, basePrice))
                .sum();
        return ordersPerMinute * STALL_TIMEOUT.toMinutes() >= 1;
    }

    // BotDecisionMaker가 가격제한폭 안의 주문을 낼 확률
    private double orderProbability(RunningBot bot, long currentPrice, long basePrice) {
        long lower = marketRules.lowerLimit(basePrice);
        long upper = marketRules.upperLimit(basePrice);
        long tick = marketRules.tickSize();
        double probability;
        double outOfLimit;
        if (bot.side() == BotSide.BUYER) {
            long highest = currentPrice + bot.priceBand();
            if (highest < lower) {
                return 0;
            }
            probability = probabilityAt(bot, Math.max(currentPrice, lower));
            outOfLimit = highest > upper ? probabilityAt(bot, upper + tick) : 0;
        } else {
            long lowest = currentPrice - bot.priceBand();
            if (lowest > upper) {
                return 0;
            }
            probability = probabilityAt(bot, Math.min(currentPrice, upper));
            outOfLimit = lowest < lower ? probabilityAt(bot, lower - tick) : 0;
        }
        return Math.max(probability - outOfLimit, 0);
    }

    private static double probabilityAt(RunningBot bot, long price) {
        return BotDecisionMaker.orderProbability(bot.parameter(), bot.side(), price);
    }
}
