package com.example.vstock.infra.llm;

import com.example.vstock.domain.bot.entity.BotSide;
import com.example.vstock.domain.bot.entity.Persona;
import com.example.vstock.domain.stock.entity.Stock;
import com.example.vstock.domain.stock.entity.StockCandle;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * 봇 파라미터를 묻는 프롬프트와 응답 형식.
 *
 * <p>기준 가격(P50)을 직접 묻지 않고 <b>적정가에서 주문할 확률</b>을 묻는다. 가격을 물으면 매도 봇에서
 * "더 팔겠다"고 하면서 P50을 올려(실제로는 덜 팔게 됨) 이유와 값이 반대가 되는 일이 반복됐다.
 * 확률은 클수록 많이 주문한다는 뜻이 매수·매도에 똑같아서 헷갈릴 여지가 없다.
 */
final class BotParameterPrompt {

    /** 봇의 주문을 늘릴지 줄일지. 이유와 확률 사이에 결론을 한 번 더 고르게 해 둘이 어긋나는 것을 줄인다. */
    enum Stance {
        MORE, LESS, NEUTRAL;

        /** 주문 확률(%)이 이 결론과 맞는지. */
        boolean matches(double probability) {
            return switch (this) {
                case MORE -> probability >= 50;
                case LESS -> probability <= 50;
                case NEUTRAL -> true;
            };
        }
    }

    private BotParameterPrompt() {
    }

    /**
     * @param stock        종목
     * @param currentPrice 현재가
     * @param dailyCandles 최근 일봉 (오래된 순, 없으면 빈 목록)
     * @param limits       봇마다 지금 값과 허용 범위
     */
    static String build(Stock stock, long currentPrice, List<StockCandle> dailyCandles, List<BotLimit> limits) {
        return build(stock, currentPrice, stock.getFairPriceOrBase(), dailyCandles, limits, List.of());
    }

    /**
     * @param fairPrice 적정가(종목 가치). 봇 P50의 중심이다
     * @param events    오늘 이 종목에 영향을 주는 사건(뉴스)과 페르소나별 반응 강도. 없으면 빈 목록
     */
    static String build(Stock stock, long currentPrice, long fairPrice, List<StockCandle> dailyCandles,
                        List<BotLimit> limits, List<EventLine> events) {
        return """
                너는 가상 주식시장에서 거래하는 AI 투자자 봇들의 하루 매매 성향을 정한다.
                가상 기업만 있는 시장이며 실제 시세와는 관계가 없다.

                [봇이 주문하는 방식]
                - 페르소나마다 매수 봇(BUYER)과 매도 봇(SELLER)이 하나씩 있다.
                - 적정가: 봇들이 생각하는 이 종목의 가치다. 가격이 적정가보다 비싸면 매도가, 싸면 매수가 저절로 늘어 가격이 적정가 쪽으로 돌아온다.
                - orderProbability: 가격이 적정가일 때 봇이 한 번 판단하며 주문을 낼 확률(%%). 매수 봇은 클수록 많이 사고, 매도 봇은 클수록 많이 판다.
                - 매수 봇의 확률이 같은 페르소나의 매도 봇보다 높으면 가격을 올리는 힘이, 낮으면 내리는 힘이 생긴다.
                - priceStep: 가격이 몇 원 움직여야 확률이 1%%p 바뀌는지. 작을수록 가격 변화에 민감하다.
                - ratePerMinute: 봇이 1분에 판단하는 평균 횟수. 클수록 거래가 잦다.

                [페르소나]
                %s

                [종목]
                %s

                [지금 값과 허용 범위]
                %s

                [오늘의 사건(뉴스)]
                %s

                [규칙]
                - 봇 %d개를 하나도 빠뜨리지 않고 정한다.
                - 페르소나의 성향과 최근 시세에 맞게 정한다. 모든 봇이 같은 방향으로 움직이지 않게 한다.
                - reason에 이 봇의 주문을 늘릴지 줄일지와 이유를 한국어 한 문장으로 쓴다.
                - stance는 reason의 결론이다. 주문을 늘리면 MORE, 줄이면 LESS, 그대로면 NEUTRAL.
                - orderProbability는 stance에 맞춘다. MORE면 50보다 크게, LESS면 50보다 작게, NEUTRAL이면 50 근처.
                - 매도 봇의 MORE는 더 많이 판다는 뜻이다. 차익 실현이나 손절을 하려는 매도 봇은 MORE다.
                - newsImpactPercent는 오늘의 사건이 이 종목 가치에 주는 영향(%%)이다. 호재면 +, 악재면 −. 강도 1당 약 1%%, -5~+5 사이. 사건이 없으면 0.
                - newsReason에 newsImpactPercent의 이유를 한국어 한 문장으로 쓴다. 사건이 없으면 "없음".
                - 뉴스의 가치 영향은 newsImpactPercent로 이미 반영된다. orderProbability에는 페르소나가 뉴스에 얼마나 민감하게 반응하는지만 더한다. 호재면 매수 봇을, 악재면 매도 봇을 MORE 쪽으로 조금 움직인다.
                - 반응 강도는 그 페르소나가 사건에 얼마나 반응하는지다(1.0이 보통, 0이면 무시, 2.0이면 매우 강하게). 강할수록 확률을 50에서 더 멀리 둔다.
                """.formatted(personaLines(), stockLines(stock, currentPrice, fairPrice, dailyCandles), limitLines(limits),
                eventLines(events), limits.size());
    }

    /**
     * 프롬프트에 넣을 사건 한 줄.
     *
     * @param sector       영향 섹터 이름. null이면 시장 전체
     * @param sensitivities 페르소나별 반응 강도
     */
    record EventLine(String category, String title, String sector, int intensity,
                     java.util.Map<Persona, java.math.BigDecimal> sensitivities) {
    }

    private static String eventLines(List<EventLine> events) {
        if (events.isEmpty()) {
            return "- 없음";
        }
        return events.stream()
                .map(e -> "- [%s] %s (%s, 강도 %d/5) | 반응 강도 %s".formatted(e.category(), e.title(),
                        e.sector() == null ? "시장 전체" : e.sector() + " 섹터", e.intensity(),
                        e.sensitivities().entrySet().stream()
                                .map(entry -> entry.getKey() + " " + entry.getValue().toPlainString())
                                .collect(Collectors.joining(", "))))
                .collect(Collectors.joining("\n"));
    }

    static Map<String, Object> responseSchema() {
        List<String> fields = List.of("persona", "side", "reason", "stance", "orderProbability",
                "priceStep", "ratePerMinute");
        Map<String, Object> bot = Map.of(
                "type", "OBJECT",
                "properties", Map.of(
                        "persona", enumOf(Persona.values()),
                        "side", enumOf(BotSide.values()),
                        "reason", Map.of("type", "STRING"),
                        "stance", enumOf(Stance.values()),
                        "orderProbability", Map.of("type", "NUMBER"),
                        "priceStep", Map.of("type", "NUMBER"),
                        "ratePerMinute", Map.of("type", "NUMBER")),
                "required", fields,
                "propertyOrdering", fields);
        List<String> rootFields = List.of("newsReason", "newsImpactPercent", "bots");
        return Map.of(
                "type", "OBJECT",
                "properties", Map.of(
                        "newsReason", Map.of("type", "STRING"),
                        "newsImpactPercent", Map.of("type", "NUMBER"),
                        "bots", Map.of("type", "ARRAY", "items", bot)),
                "required", rootFields,
                "propertyOrdering", rootFields);
    }

    private static Map<String, Object> enumOf(Enum<?>[] values) {
        return Map.of("type", "STRING", "enum", Arrays.stream(values).map(Enum::name).toList());
    }

    private static String personaLines() {
        return Arrays.stream(Persona.values())
                .map(persona -> "- %s(%s): %s".formatted(persona, persona.getDescription(), traits(persona)))
                .collect(Collectors.joining("\n"));
    }

    static String traits(Persona persona) {
        return switch (persona) {
            case AGGRESSIVE -> "거래가 잦고 보유 기간이 짧다. 단기 가격 변화에 크게 반응한다.";
            case CONSERVATIVE -> "거래가 드물고, 가치보다 싸면 사서 오래 보유한다. 급한 가격 변화에는 신중하다.";
            case MOMENTUM -> "오르는 종목을 따라 사고, 내리기 시작하면 빨리 판다. 최근 가격 흐름을 중시한다.";
        };
    }

    private static String stockLines(Stock stock, long currentPrice, long fairPrice, List<StockCandle> dailyCandles) {
        String head = "- %s(%s): 현재가 %,d원, 적정가 %,d원, 오늘 기준가 %,d원".formatted(
                stock.getName(), stock.getSector().getDescription(), currentPrice, fairPrice, stock.getBasePrice());
        if (dailyCandles.isEmpty()) {
            return head + "\n- 지난 거래 기록 없음";
        }
        return head + "\n" + dailyCandles.stream()
                .map(candle -> "- %s: 시가 %,d 고가 %,d 저가 %,d 종가 %,d, 거래량 %,d주".formatted(
                        candle.getTimestamp().toLocalDate(), candle.getOpenPrice(), candle.getHighPrice(),
                        candle.getLowPrice(), candle.getClosePrice(), candle.getVolume()))
                .collect(Collectors.joining("\n"));
    }

    private static String limitLines(List<BotLimit> limits) {
        return limits.stream()
                .map(limit -> ("- %s %s: priceStep 지금 %d (%d~%d), ratePerMinute 지금 %.1f (%.1f~%.1f), "
                        + "orderProbability %.0f~%.0f").formatted(limit.persona(), limit.side(),
                        limit.currentStep(), limit.minStep(), limit.maxStep(),
                        limit.currentRate(), limit.minRate(), limit.maxRate(),
                        BotLimit.MIN_PROBABILITY, BotLimit.MAX_PROBABILITY))
                .collect(Collectors.joining("\n"));
    }
}
