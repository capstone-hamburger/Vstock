package com.example.vstock.infra.llm;

import com.example.vstock.domain.bot.entity.Bot;
import com.example.vstock.domain.bot.entity.BotParameter;
import com.example.vstock.domain.bot.entity.BotSide;
import com.example.vstock.domain.bot.entity.Persona;
import com.example.vstock.domain.bot.repository.BotParameterRepository;
import com.example.vstock.domain.bot.repository.BotRepository;
import com.example.vstock.domain.bot.service.BotParameterProposal;
import com.example.vstock.domain.bot.service.BotParameterProvider;
import com.example.vstock.domain.event.service.ActiveEventReaction;
import com.example.vstock.domain.event.service.EventReactionProvider;
import com.example.vstock.infra.llm.BotParameterPrompt.EventLine;
import java.math.BigDecimal;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import org.springframework.beans.factory.ObjectProvider;
import com.example.vstock.domain.stock.entity.CandleInterval;
import com.example.vstock.domain.stock.entity.Stock;
import com.example.vstock.domain.stock.entity.StockCandle;
import com.example.vstock.domain.stock.repository.StockCandleRepository;
import com.example.vstock.domain.stock.service.LatestPriceStore;
import com.example.vstock.global.common.MarketRules;
import com.example.vstock.global.config.BotProperties;
import com.example.vstock.global.config.BotProperties.FixedParameter;
import com.example.vstock.infra.llm.BotParameterPrompt.Stance;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Primary;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 봇 파라미터를 Gemini에게 물어 정한다. 개장 때 한 번 호출해 모든 봇의 값을 받아 두고({@link #prepare}),
 * 봇마다 나눠 준다({@link #findProposal}).
 *
 * <ul>
 *   <li>API 키가 없으면 설정값({@link FixedBotParameterProvider})을 그대로 제안한다.</li>
 *   <li>LLM에게는 적정가에서 주문할 확률을 묻고, 기준 가격(P50)은 봇의 확률식을 거꾸로 풀어 계산한다.</li>
 *   <li>적정가의 중심은 현재가가 아니라 종목 가치({@code stocks.fair_price})다. 현재가에 묶으면 한 번 튄 체결가가
 *       다음 날 봇의 정상 가격이 돼 되돌아오지 않는다. 뉴스가 있는 날에는 LLM이 정한 뉴스 영향(%)만큼 중심을 더 옮긴다
 *       ({@link BotProperties.FairPrice}). 그래서 현재가가 중심에서 멀어지면 반대 주문이 늘어 가격이 돌아온다.</li>
 *   <li>범위를 벗어난 값은 허용 범위로 맞춘다({@link BotLimit}).</li>
 *   <li>호출에 실패했거나 응답에서 빠진 봇, 결론과 확률이 어긋난 봇은 예외를 던져 이전 값을 쓰게 한다
 *       ({@link com.example.vstock.domain.bot.service.BotParameterService}). 이전 값도 없으면 설정값을 제안한다.</li>
 * </ul>
 */
@Slf4j
@Primary
@Component
@RequiredArgsConstructor
public class GeminiBotParameterProvider implements BotParameterProvider {

    private static final int DAILY_CANDLE_COUNT = 5;
    private static final int DAILY_CANDLE_LOOKBACK_DAYS = 30;

    private final LlmProperties llmProperties;
    private final GeminiClient geminiClient;
    private final FixedBotParameterProvider fixedProvider;
    private final BotProperties botProperties;
    private final MarketRules marketRules;
    private final BotRepository botRepository;
    private final BotParameterRepository botParameterRepository;
    private final StockCandleRepository stockCandleRepository;
    private final LatestPriceStore latestPriceStore;
    private final Clock clock;
    private final ObjectProvider<EventReactionProvider> eventReactionProvider;

    private final JsonMapper mapper = JsonMapper.builder().build();

    private volatile Map<BotKey, BotParameterProposal> proposals = Map.of();
    private volatile Map<BotKey, BotParameter> previousParameters = Map.of();

    private record BotKey(Persona persona, BotSide side) {
    }

    @Override
    public void prepare(Stock stock) {
        proposals = Map.of();
        previousParameters = Map.of();
        if (!llmProperties.isEnabled()) {
            return;
        }
        previousParameters = findPreviousParameters();
        List<BotLimit> limits = previousAndFixedLimits();
        long currentPrice = latestPriceStore.findPrice(stock.getStockId()).orElse(stock.getCurrentPrice());
        long fairPrice = stock.getFairPriceOrBase();
        List<EventLine> events = findTodayEvents(stock);
        String prompt = BotParameterPrompt.build(stock, currentPrice, fairPrice, findDailyCandles(stock), limits,
                events);
        proposals = requestProposals(prompt, limits, fairPrice, !events.isEmpty(), stock.getBasePrice());
    }

    @Override
    public BotParameterProposal findProposal(Persona persona, BotSide side) {
        if (!llmProperties.isEnabled()) {
            return fixedProvider.findProposal(persona, side);
        }
        BotKey key = new BotKey(persona, side);
        BotParameterProposal proposal = proposals.get(key);
        if (proposal != null) {
            return proposal;
        }
        if (previousParameters.containsKey(key)) {
            throw new IllegalStateException("LLM이 정한 값이 없습니다.");
        }
        log.warn("LLM이 정한 값도 이전 값도 없어 설정값을 씁니다. bot={}_{}", persona, side);
        return fixedProvider.findProposal(persona, side);
    }

    // 응답을 읽을 수 없거나 일시적인 오류면 다시 보낸다. 끝내 실패하면 빈 결과
    private Map<BotKey, BotParameterProposal> requestProposals(String prompt, List<BotLimit> limits,
                                                               long fairPrice, boolean hasEvents, long basePrice) {
        for (int attempt = 1; attempt <= llmProperties.maxAttempts(); attempt++) {
            try {
                String answer = geminiClient.generateJson(prompt, BotParameterPrompt.responseSchema());
                return toProposals(answer, limits, fairPrice, hasEvents, basePrice);
            } catch (LlmCallException e) {
                log.warn("LLM 봇 파라미터 요청 실패 ({}/{}회): {}", attempt, llmProperties.maxAttempts(), e.getMessage());
                if (!e.isRetryable() || attempt == llmProperties.maxAttempts() || !waitBeforeRetry()) {
                    break;
                }
            }
        }
        return Map.of();
    }

    // 기다리는 중에 종료 요청(인터럽트)이 오면 false
    private boolean waitBeforeRetry() {
        try {
            Thread.sleep(llmProperties.retryWait());
            return true;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    private Map<BotKey, BotParameterProposal> toProposals(String answer, List<BotLimit> limits,
                                                          long fairPrice, boolean hasEvents, long basePrice) {
        Map<BotKey, JsonNode> answers = new HashMap<>();
        JsonNode root;
        try {
            root = mapper.readTree(answer);
            for (JsonNode bot : root.path("bots")) {
                findKey(bot, limits, answers);
            }
        } catch (JacksonException e) {
            throw new LlmCallException("JSON 형식이 아닙니다.", true, e);
        }
        if (answers.isEmpty()) {
            throw new LlmCallException("응답에 봇 값이 없습니다.", true);
        }
        long anchor = anchorOf(root, fairPrice, hasEvents);

        Map<BotKey, BotParameterProposal> result = new HashMap<>();
        for (BotLimit limit : limits) {
            BotKey key = new BotKey(limit.persona(), limit.side());
            JsonNode bot = answers.get(key);
            if (bot == null || !bot.path("orderProbability").isNumber() || !bot.path("priceStep").isNumber()
                    || !bot.path("ratePerMinute").isNumber()) {
                log.warn("LLM 응답에 값이 없거나 숫자가 아닙니다. bot={}_{}", limit.persona(), limit.side());
                continue;
            }
            String stance = bot.path("stance").asString("");
            if (!isConsistent(stance, bot.path("orderProbability").asDouble())) {
                log.warn("LLM의 결론과 주문 확률이 어긋나 쓰지 않습니다. bot={}_{}, stance={}, 확률={}", limit.persona(), limit.side(),
                        stance, bot.path("orderProbability").asDouble());
                continue;
            }
            double probability = limit.clampProbability(bot.path("orderProbability").asDouble());
            long step = limit.clampStep(bot.path("priceStep").asDouble());
            double rate = limit.clampRate(bot.path("ratePerMinute").asDouble());
            long midPrice = midPriceOf(limit.side(), probability, step, anchor, basePrice);
            result.put(key, new BotParameterProposal(midPrice, step, rate));
            log.info("LLM 봇 파라미터 {}_{}: 주문 확률 {}% → P50 {}원, step {}, 분당 {}회 | {}", limit.persona(), limit.side(),
                    probability, midPrice, step, rate, bot.path("reason").asString(""));
        }
        return result;
    }

    private static boolean isConsistent(String stance, double probability) {
        return Arrays.stream(Stance.values())
                .anyMatch(value -> value.name().equals(stance) && value.matches(probability));
    }

    private static void findKey(JsonNode bot, List<BotLimit> limits, Map<BotKey, JsonNode> answers) {
        limits.stream()
                .filter(limit -> limit.persona().name().equals(bot.path("persona").asString(""))
                        && limit.side().name().equals(bot.path("side").asString("")))
                .findFirst()
                .ifPresent(limit -> answers.put(new BotKey(limit.persona(), limit.side()), bot));
    }

    /**
     * 그날 적정가의 중심. 가치에 뉴스 영향(%)을 더한다. 사건이 없는 날이나 값이 없으면 가치 그대로다
     * (뉴스 없이 LLM이 가치를 옮기면 다시 현재가를 따라가게 된다).
     */
    private long anchorOf(JsonNode root, long fairPrice, boolean hasEvents) {
        JsonNode impact = root.path("newsImpactPercent");
        if (!hasEvents || !impact.isNumber()) {
            log.info("LLM 봇 파라미터: 적정가 중심 {}원 (뉴스 영향 없음)", fairPrice);
            return fairPrice;
        }
        double percent = botProperties.fairPrice().clampNewsImpactPercent(impact.asDouble());
        long anchor = botProperties.fairPrice().anchor(fairPrice, percent);
        log.info("LLM 봇 파라미터: 적정가 중심 {}원 → {}원 (뉴스 영향 {}%) | {}", fairPrice, anchor, percent,
                root.path("newsReason").asString(""));
        return anchor;
    }

    /**
     * 가격이 중심(anchor)일 때 주문 확률이 probability가 되는 P50.
     * 매수 {@code p = 50 + (P50 − A)/step}, 매도 {@code p = 50 + (A − P50)/step}를 P50에 대해 푼 것이다.
     */
    private long midPriceOf(BotSide side, double probability, long step, long anchor, long basePrice) {
        long distance = Math.round((probability - 50) * step);
        long midPrice = side == BotSide.BUYER ? anchor + distance : anchor - distance;
        return Math.clamp(midPrice, marketRules.lowerLimit(basePrice), marketRules.upperLimit(basePrice));
    }

    private Map<BotKey, BotParameter> findPreviousParameters() {
        Map<BotKey, BotParameter> result = new HashMap<>();
        for (Bot bot : botRepository.findAll()) {
            botParameterRepository.findTopByBotOrderByValidFromDesc(bot)
                    .ifPresent(parameter -> result.put(new BotKey(bot.getPersona(), bot.getSide()), parameter));
        }
        return result;
    }

    private List<BotLimit> previousAndFixedLimits() {
        return Arrays.stream(Persona.values())
                .flatMap(persona -> Arrays.stream(BotSide.values()).map(side -> {
                    FixedParameter fixed = botProperties.parameter(persona, side);
                    BotParameter previous = previousParameters.get(new BotKey(persona, side));
                    return previous == null
                            ? BotLimit.of(persona, side, fixed, fixed.priceStep(), fixed.ratePerMinute())
                            : BotLimit.of(persona, side, fixed, previous.getPriceStep(), previous.getRatePerMinute());
                }))
                .toList();
    }

    /**
     * 지금 진행 중인 사건 중 이 종목 섹터나 시장 전체에 해당하는 것과, 페르소나별 반응 강도.
     * 사건은 가격을 직접 바꾸지 않고 여기서 봇 값에만 반영된다. 조회에 실패해도 봇 값은 정한다(사건 없이).
     */
    private List<EventLine> findTodayEvents(Stock stock) {
        EventReactionProvider provider = eventReactionProvider.getIfAvailable();
        if (provider == null) {
            return List.of();
        }
        try {
            // 지금 공개 중인 사건. 장중에 뉴스가 공개되면 다시 불려 그 뉴스도 들어간다
            LocalDateTime now = LocalDateTime.now(clock);
            Map<Long, ActiveEventReaction> events = new LinkedHashMap<>();
            Map<Long, Map<Persona, BigDecimal>> sensitivities = new HashMap<>();
            for (Persona persona : Persona.values()) {
                for (ActiveEventReaction reaction : provider.findActiveReactions(persona, now)) {
                    if (reaction.affectedSector() != null && reaction.affectedSector() != stock.getSector()) {
                        continue;
                    }
                    events.putIfAbsent(reaction.eventId(), reaction);
                    sensitivities.computeIfAbsent(reaction.eventId(), id -> new EnumMap<>(Persona.class))
                            .put(persona, reaction.sensitivity());
                }
            }
            return events.values().stream().map(e -> new EventLine(e.category().name(), e.title(),
                    e.affectedSector() == null ? null : e.affectedSector().name(), e.intensity(),
                    sensitivities.get(e.eventId()))).toList();
        } catch (RuntimeException e) {
            log.warn("오늘의 사건을 읽지 못해 사건 없이 봇 값을 정합니다: {}", e.getMessage());
            return List.of();
        }
    }

    // 오늘 이전의 일봉을 오래된 순으로
    private List<StockCandle> findDailyCandles(Stock stock) {
        LocalDateTime today = LocalDate.now(clock).atStartOfDay();
        return stockCandleRepository.findCandlesBefore(stock.getStockId(), CandleInterval.ONE_DAY,
                today.minusDays(DAILY_CANDLE_LOOKBACK_DAYS), today, PageRequest.of(0, DAILY_CANDLE_COUNT)).reversed();
    }
}
