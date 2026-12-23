package com.example.vstock.infra.marketlog;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.vstock.domain.bot.decision.DecisionParameter;
import com.example.vstock.domain.bot.entity.BotSide;
import com.example.vstock.domain.bot.entity.Persona;
import com.example.vstock.domain.bot.event.BotOrderCreatedEvent;
import com.example.vstock.domain.trade.event.TradeSettledEvent;
import com.example.vstock.global.common.MarketTime;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class MarketLogRecorderTest {

    private static final LocalDateTime OPEN = LocalDateTime.of(2026, 12, 21, 9, 0, 0);
    private static final Map<Persona, Integer> HOLDINGS = Map.of(
            Persona.AGGRESSIVE, 30_000, Persona.CONSERVATIVE, 40_000, Persona.MOMENTUM, 30_000);

    @TempDir
    Path directory;

    private MarketLogRecorder recorder;

    @BeforeEach
    void setUp() {
        recorder = new MarketLogRecorder(true, new MarketCsvWriter(directory), () -> HOLDINGS, MarketTime.ZONE);
        recorder.startDay(OPEN, 10_000, Map.of(
                Persona.MOMENTUM, Map.of(BotSide.BUYER, new DecisionParameter(10_000, 20, 3),
                        BotSide.SELLER, new DecisionParameter(10_000, 20, 3))));
    }

    @Test
    void 분이_바뀌면_지난_분의_1분봉을_쓴다() throws IOException {
        recorder.recordFill(fill(OPEN.plusSeconds(5), 10_010, 2, Persona.MOMENTUM, Persona.AGGRESSIVE));
        recorder.recordFill(fill(OPEN.plusSeconds(20), 10_050, 1, Persona.MOMENTUM, Persona.AGGRESSIVE));
        recorder.recordFill(fill(OPEN.plusSeconds(40), 9_990, 3, Persona.MOMENTUM, Persona.AGGRESSIVE));

        recorder.onTick(OPEN.plusMinutes(1));

        assertThat(read("2026-12-21/candles.csv")).containsExactly(
                "minute,open,high,low,close,volume,fill_count",
                "2026-12-21 09:00,10010,10050,9990,9990,6,3");
    }

    @Test
    void 체결이_없는_분도_직전_가격과_거래량_0으로_남긴다() throws IOException {
        recorder.recordFill(fill(OPEN.plusSeconds(5), 10_010, 2, Persona.MOMENTUM, Persona.AGGRESSIVE));

        recorder.onTick(OPEN.plusMinutes(3));

        assertThat(read("2026-12-21/candles.csv")).containsExactly(
                "minute,open,high,low,close,volume,fill_count",
                "2026-12-21 09:00,10010,10010,10010,10010,2,1",
                "2026-12-21 09:01,10010,10010,10010,10010,0,0",
                "2026-12-21 09:02,10010,10010,10010,10010,0,0");
    }

    @Test
    void 첫_체결_전_빈_분은_기준가로_채운다() throws IOException {
        recorder.onTick(OPEN.plusMinutes(1));

        assertThat(read("2026-12-21/candles.csv")).containsExactly(
                "minute,open,high,low,close,volume,fill_count",
                "2026-12-21 09:00,10000,10000,10000,10000,0,0");
    }

    @Test
    void 페르소나별_주문_수_체결_수량_보유_확률을_쓴다() throws IOException {
        recorder.recordBotOrder(order(OPEN.plusSeconds(1), Persona.MOMENTUM, BotSide.BUYER));
        recorder.recordBotOrder(order(OPEN.plusSeconds(2), Persona.MOMENTUM, BotSide.BUYER));
        recorder.recordBotOrder(order(OPEN.plusSeconds(3), Persona.AGGRESSIVE, BotSide.SELLER));
        recorder.recordFill(fill(OPEN.plusSeconds(4), 9_990, 3, Persona.MOMENTUM, Persona.AGGRESSIVE));

        recorder.onTick(OPEN.plusMinutes(1));

        // 종가 9,990에서 MOMENTUM(P50 10,000 / step 20): 매수 50.5%, 매도 49.5%. 그날 쉬는 페르소나는 빈칸
        assertThat(read("2026-12-21/persona_stats.csv")).containsExactly(
                "minute,persona,buy_orders,sell_orders,bought_quantity,sold_quantity,holding,buy_probability,sell_probability",
                "2026-12-21 09:00,AGGRESSIVE,0,1,0,3,30000,,",
                "2026-12-21 09:00,CONSERVATIVE,0,0,0,0,40000,,",
                "2026-12-21 09:00,MOMENTUM,2,0,3,0,30000,50.5,49.5");
    }

    @Test
    void 폐장하면_일별_요약을_쓰고_자기체결_비율은_수량_기준이다() throws IOException {
        recorder.recordFill(fill(OPEN.plusSeconds(5), 10_100, 3, Persona.MOMENTUM, Persona.MOMENTUM));
        recorder.recordFill(fill(OPEN.plusMinutes(2), 9_900, 1, null, Persona.AGGRESSIVE));

        recorder.endDay(OPEN.plusMinutes(5), 9_900);

        assertThat(read("daily_summary.csv")).containsExactly(
                "date,base_price,close,high,low,volume,fill_count,self_trade_volume,self_trade_ratio",
                "2026-12-21,10000,9900,10100,9900,4,2,3,75.0");
        assertThat(read("2026-12-21/candles.csv")).hasSize(1 + 5);
    }

    @Test
    void 체결이_없던_날의_요약은_종가로_고가_저가를_채운다() throws IOException {
        recorder.endDay(OPEN.plusMinutes(1), 10_000);

        assertThat(read("daily_summary.csv")).containsExactly(
                "date,base_price,close,high,low,volume,fill_count,self_trade_volume,self_trade_ratio",
                "2026-12-21,10000,10000,10000,10000,0,0,0,0.0");
    }

    @Test
    void 늦게_도착한_체결은_현재_분에_합친다() throws IOException {
        recorder.onTick(OPEN.plusMinutes(1));
        recorder.recordFill(fill(OPEN.plusSeconds(59), 10_020, 1, Persona.MOMENTUM, Persona.AGGRESSIVE));

        recorder.onTick(OPEN.plusMinutes(2));

        assertThat(read("2026-12-21/candles.csv")).containsExactly(
                "minute,open,high,low,close,volume,fill_count",
                "2026-12-21 09:00,10000,10000,10000,10000,0,0",
                "2026-12-21 09:01,10020,10020,10020,10020,1,1");
    }

    @Test
    void 개장_전이나_폐장_뒤에는_기록하지_않는다() {
        recorder.endDay(OPEN.plusMinutes(1), 10_000);
        recorder.recordFill(fill(OPEN.plusMinutes(2), 10_000, 1, null, null));
        recorder.onTick(OPEN.plusMinutes(5));

        assertThat(directory.resolve("2026-12-21/candles.csv")).hasContent(
                "minute,open,high,low,close,volume,fill_count\n2026-12-21 09:00,10000,10000,10000,10000,0,0");
    }

    @Test
    void 꺼져_있으면_아무_파일도_만들지_않는다() throws IOException {
        MarketLogRecorder disabled = new MarketLogRecorder(false, new MarketCsvWriter(directory.resolve("off")),
                () -> HOLDINGS, MarketTime.ZONE);
        disabled.startDay(OPEN, 10_000, Map.of());
        disabled.onTick(OPEN.plusMinutes(3));
        disabled.endDay(OPEN.plusMinutes(4), 10_000);

        assertThat(directory.resolve("off")).doesNotExist();
    }

    @Test
    void 쓰기에_실패해도_예외를_던지지_않는다() throws IOException {
        Path file = Files.createFile(directory.resolve("not-a-directory"));
        MarketLogRecorder broken = new MarketLogRecorder(true, new MarketCsvWriter(file), () -> HOLDINGS,
                MarketTime.ZONE);
        broken.startDay(OPEN, 10_000, Map.of());

        broken.onTick(OPEN.plusMinutes(2));
        broken.endDay(OPEN.plusMinutes(3), 10_000);
    }

    private List<String> read(String path) throws IOException {
        return Files.readAllLines(directory.resolve(path));
    }

    private static TradeSettledEvent fill(LocalDateTime at, long price, long quantity, Persona buyer, Persona seller) {
        return new TradeSettledEvent(1, 1L, price, quantity, at.atZone(MarketTime.ZONE).toInstant(),
                10, buyer == null ? "USER#1" : buyer + "_BUYER", buyer,
                11, seller == null ? "USER#2" : seller + "_SELLER", seller);
    }

    private static BotOrderCreatedEvent order(LocalDateTime at, Persona persona, BotSide side) {
        return new BotOrderCreatedEvent(1, 1, persona + "_" + side, persona, side, 1, 10_000, 1, 10_000, 0.5, false,
                at.atZone(MarketTime.ZONE).toInstant());
    }
}
