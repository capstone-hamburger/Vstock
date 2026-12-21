package com.example.vstock.infra.marketlog;

import com.example.vstock.domain.bot.decision.BotDecisionMaker;
import com.example.vstock.domain.bot.decision.DecisionParameter;
import com.example.vstock.domain.bot.entity.BotSide;
import com.example.vstock.domain.bot.entity.Persona;
import com.example.vstock.domain.bot.event.BotOrderCreatedEvent;
import com.example.vstock.domain.trade.event.TradeSettledEvent;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Supplier;

/**
 * 장중 체결과 봇 주문을 분 단위로 집계해 CSV로 남긴다 (시장 검증용).
 *
 * <ul>
 *   <li>분이 바뀌면(1초 확인 또는 다음 분의 체결·주문) 지난 분의 1분봉과 페르소나 집계를 쓴다.</li>
 *   <li>체결이 없는 분도 직전 가격·거래량 0으로 행을 남긴다 (Q13).</li>
 *   <li>폐장 때 일별 요약을 쓴다. {@code self_trade_ratio}는 수량 기준 % (Q14).</li>
 * </ul>
 *
 * <p>집계는 메모리에만 있어 재시작하면 그날 앞부분은 요약에서 빠진다. 여러 스레드(정산, 봇 러너, 장 운영)가
 * 호출하므로 모든 메서드를 동기화한다.
 */
public class MarketLogRecorder {

    private static final DateTimeFormatter MINUTE_FORMAT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");

    private final boolean enabled;
    private final MarketCsvWriter writer;
    private final Supplier<Map<Persona, Integer>> holdingsSupplier;
    private final ZoneId zone;

    // 하루 단위 상태 (date == null이면 기록하지 않는다)
    private LocalDate date;
    private long basePrice;
    private Map<Persona, Map<BotSide, DecisionParameter>> parameters = Map.of();
    private long lastPrice;
    private long dayHigh;
    private long dayLow;
    private long dayVolume;
    private int dayFillCount;
    private long selfTradeVolume;

    // 분 단위 상태
    private LocalDateTime minute;
    private MinuteBar bar;
    private Map<Persona, PersonaMinute> personaMinutes;

    /**
     * @param holdingsSupplier 페르소나별 현재 보유 수량 (분 행을 쓸 때 읽는다)
     */
    public MarketLogRecorder(boolean enabled, MarketCsvWriter writer,
                             Supplier<Map<Persona, Integer>> holdingsSupplier, ZoneId zone) {
        this.enabled = enabled;
        this.writer = writer;
        this.holdingsSupplier = holdingsSupplier;
        this.zone = zone;
    }

    /**
     * @param parameters 그날 적용된 봇 파라미터 (쉬는 봇은 빠져 있다)
     */
    public synchronized void startDay(LocalDateTime openedAt, long basePrice,
                                      Map<Persona, Map<BotSide, DecisionParameter>> parameters) {
        if (!enabled) {
            return;
        }
        this.date = openedAt.toLocalDate();
        this.basePrice = basePrice;
        this.parameters = parameters;
        this.lastPrice = basePrice;
        this.dayHigh = Long.MIN_VALUE;
        this.dayLow = Long.MAX_VALUE;
        this.dayVolume = 0;
        this.dayFillCount = 0;
        this.selfTradeVolume = 0;
        this.minute = openedAt.truncatedTo(ChronoUnit.MINUTES);
        resetMinute();
    }

    public synchronized void recordFill(TradeSettledEvent event) {
        if (!isRecording()) {
            return;
        }
        advanceTo(toMinute(event.executedAt()));

        long price = event.price();
        long quantity = event.quantity();
        bar.add(price, quantity);
        lastPrice = price;
        dayHigh = Math.max(dayHigh, price);
        dayLow = Math.min(dayLow, price);
        dayVolume += quantity;
        dayFillCount++;
        if (event.isSelfTrade()) {
            selfTradeVolume += quantity;
        }
        if (event.buyerPersona() != null) {
            personaMinutes.get(event.buyerPersona()).boughtQuantity += quantity;
        }
        if (event.sellerPersona() != null) {
            personaMinutes.get(event.sellerPersona()).soldQuantity += quantity;
        }
    }

    public synchronized void recordBotOrder(BotOrderCreatedEvent event) {
        if (!isRecording()) {
            return;
        }
        advanceTo(toMinute(event.createdAt()));
        PersonaMinute stats = personaMinutes.get(event.persona());
        if (event.side() == BotSide.BUYER) {
            stats.buyOrders++;
        } else {
            stats.sellOrders++;
        }
    }

    /** 현재 시각 이전의 분을 모두 파일에 쓴다. */
    public synchronized void onTick(LocalDateTime now) {
        if (!isRecording()) {
            return;
        }
        advanceTo(now.truncatedTo(ChronoUnit.MINUTES));
    }

    /**
     * 남은 분을 쓰고 일별 요약을 남긴다.
     *
     * @param closePrice 종가 (다음 날 기준가로 저장된 값)
     */
    public synchronized void endDay(LocalDateTime now, long closePrice) {
        if (!isRecording()) {
            return;
        }
        advanceTo(now.truncatedTo(ChronoUnit.MINUTES));
        // 폐장 시각이 속한 분은 활동이 있었을 때만 남긴다
        if (bar.fillCount > 0 || personaMinutes.values().stream().anyMatch(PersonaMinute::hasOrders)) {
            flushMinutes(minute.plusMinutes(1));
        }

        boolean traded = dayFillCount > 0;
        double selfTradeRatio = dayVolume == 0 ? 0 : 100.0 * selfTradeVolume / dayVolume;
        writer.appendDailySummary(String.format(Locale.ROOT, "%s,%d,%d,%d,%d,%d,%d,%d,%.1f",
                date, basePrice, closePrice, traded ? dayHigh : closePrice, traded ? dayLow : closePrice,
                dayVolume, dayFillCount, selfTradeVolume, selfTradeRatio));
        date = null;
    }

    private boolean isRecording() {
        return enabled && date != null;
    }

    private LocalDateTime toMinute(Instant instant) {
        return LocalDateTime.ofInstant(instant, zone).truncatedTo(ChronoUnit.MINUTES);
    }

    // 대상 분이 현재 분보다 뒤면 그 사이 분을 모두 쓰고 넘어간다. 앞이면(늦게 도착한 체결) 현재 분에 합친다.
    private void advanceTo(LocalDateTime target) {
        if (target.isAfter(minute)) {
            flushMinutes(target);
        }
    }

    private void flushMinutes(LocalDateTime until) {
        Map<Persona, Integer> holdings = holdingsSupplier.get();
        List<String> candleRows = new ArrayList<>();
        List<String> personaRows = new ArrayList<>();
        while (minute.isBefore(until)) {
            String time = minute.format(MINUTE_FORMAT);
            candleRows.add(bar.toRow(time, lastPrice));
            long close = bar.fillCount > 0 ? bar.close : lastPrice;
            for (Persona persona : Persona.values()) {
                personaRows.add(personaMinutes.get(persona).toRow(time, persona, holdings.getOrDefault(persona, 0),
                        probability(persona, BotSide.BUYER, close), probability(persona, BotSide.SELLER, close)));
            }
            minute = minute.plusMinutes(1);
            resetMinute();
        }
        writer.appendCandles(date, candleRows);
        writer.appendPersonaStats(date, personaRows);
    }

    // 그 분 종가에서의 이론 주문 확률(%). 그날 쉬는 봇은 빈칸
    private String probability(Persona persona, BotSide side, long price) {
        DecisionParameter parameter = parameters.getOrDefault(persona, Map.of()).get(side);
        if (parameter == null) {
            return "";
        }
        return String.format(Locale.ROOT, "%.1f", BotDecisionMaker.orderProbability(parameter, side, price) * 100);
    }

    private void resetMinute() {
        bar = new MinuteBar();
        personaMinutes = new EnumMap<>(Persona.class);
        for (Persona persona : Persona.values()) {
            personaMinutes.put(persona, new PersonaMinute());
        }
    }

    private static final class MinuteBar {
        private long open;
        private long high;
        private long low;
        private long close;
        private long volume;
        private int fillCount;

        void add(long price, long quantity) {
            if (fillCount == 0) {
                open = price;
                high = price;
                low = price;
            }
            high = Math.max(high, price);
            low = Math.min(low, price);
            close = price;
            volume += quantity;
            fillCount++;
        }

        // 체결이 없는 분은 직전 가격으로 채우고 거래량 0
        String toRow(String time, long lastPrice) {
            if (fillCount == 0) {
                String price = String.valueOf(lastPrice);
                return String.join(",", time, price, price, price, price, "0", "0");
            }
            return String.join(",", time, String.valueOf(open), String.valueOf(high), String.valueOf(low),
                    String.valueOf(close), String.valueOf(volume), String.valueOf(fillCount));
        }
    }

    private static final class PersonaMinute {
        private int buyOrders;
        private int sellOrders;
        private long boughtQuantity;
        private long soldQuantity;

        boolean hasOrders() {
            return buyOrders > 0 || sellOrders > 0;
        }

        String toRow(String time, Persona persona, int holding, String buyProbability, String sellProbability) {
            return String.join(",", time, persona.name(), String.valueOf(buyOrders), String.valueOf(sellOrders),
                    String.valueOf(boughtQuantity), String.valueOf(soldQuantity), String.valueOf(holding),
                    buyProbability, sellProbability);
        }
    }
}
