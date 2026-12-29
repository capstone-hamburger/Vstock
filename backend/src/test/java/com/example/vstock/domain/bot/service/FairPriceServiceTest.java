package com.example.vstock.domain.bot.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.example.vstock.domain.bot.event.MarketClosedEvent;
import com.example.vstock.domain.stock.entity.CandleInterval;
import com.example.vstock.domain.stock.entity.Sector;
import com.example.vstock.domain.stock.entity.Stock;
import com.example.vstock.domain.stock.entity.StockCandle;
import com.example.vstock.domain.stock.repository.StockCandleRepository;
import com.example.vstock.domain.stock.repository.StockRepository;
import com.example.vstock.global.common.MarketTime;
import com.example.vstock.global.config.BotProperties;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

class FairPriceServiceTest {

    private static final LocalDate TODAY = LocalDate.of(2026, 12, 30);
    private static final LocalDateTime CLOSE = TODAY.atTime(17, 0);

    private final BotProperties.FairPrice rule = new BotProperties.FairPrice(0.2, 0.05, 0.05);
    private final StockRepository stockRepository = mock(StockRepository.class);
    private final StockCandleRepository candleRepository = mock(StockCandleRepository.class);
    private final Stock stock = new Stock("브이스톡", Sector.IT, 10_000L, 10_000L);
    private final FairPriceService service;

    FairPriceServiceTest() {
        BotProperties properties = mock(BotProperties.class);
        when(properties.fairPrice()).thenReturn(rule);
        Clock clock = Clock.fixed(CLOSE.atZone(MarketTime.ZONE).toInstant(), MarketTime.ZONE);
        service = new FairPriceService(stockRepository, candleRepository, properties, clock,
                new TransactionTemplate(mock(PlatformTransactionManager.class)));
        when(stockRepository.findById(1L)).thenReturn(Optional.of(stock));
    }

    @Test
    void 새_가치는_평균가_쪽으로_누적_비율만큼만_옮긴다() {
        assertThat(rule.next(10_000, 13_000)).isEqualTo(10_500); // 0.8×10,000 + 0.2×13,000 = 10,600 → 하루 한도 +5%
        assertThat(rule.next(10_000, 10_200)).isEqualTo(10_040);
        assertThat(rule.next(10_000, 9_000)).isEqualTo(9_800);
        assertThat(rule.next(10_000, 3_000)).isEqualTo(9_500);
    }

    @Test
    void 가격이_계속_머물면_가치가_천천히_따라간다() {
        long fair = 10_000;
        for (int day = 0; day < 10; day++) {
            fair = rule.next(fair, 12_000);
        }
        assertThat(fair).isBetween(11_700L, 12_000L);
    }

    @Test
    void 뉴스_영향은_한도_안에서_중심을_옮긴다() {
        assertThat(rule.anchor(10_000, 3)).isEqualTo(10_300);
        assertThat(rule.anchor(10_000, -2.5)).isEqualTo(9_750);
        assertThat(rule.anchor(10_000, 9)).isEqualTo(10_500);
    }

    @Test
    void 폐장하면_그날_1분봉의_거래량_가중_평균가를_가치에_반영한다() {
        // 9,990원대에서 990주, 상한가 13,000원 1주. 평균가는 거의 안 움직인다
        when(candleRepository.findCandlesAscending(eq(1L), eq(CandleInterval.ONE_MINUTE), eq(TODAY.atStartOfDay()),
                eq(CLOSE))).thenReturn(List.of(
                        candle(9, 10_000, 9_980, 9_990, 990),
                        candle(10, 13_000, 13_000, 13_000, 1)));

        service.onMarketClosed(new MarketClosedEvent(TODAY, 1L, 13_000));

        // 평균가 ≈ 9,993 → 0.8×10,000 + 0.2×9,993 ≈ 9,999
        assertThat(stock.getFairPriceOrBase()).isEqualTo(9_999L);
    }

    @Test
    void 체결이_없던_날은_가치를_그대로_둔다() {
        when(candleRepository.findCandlesAscending(any(), any(), any(), any())).thenReturn(List.of());

        assertThat(service.updateFairPrice(1L, TODAY)).isEmpty();

        assertThat(stock.getFairPrice()).isNull();
        assertThat(stock.getFairPriceOrBase()).isEqualTo(10_000L);
    }

    @Test
    void 갱신에_실패해도_예외를_던지지_않는다() {
        when(candleRepository.findCandlesAscending(any(), any(), any(), any())).thenThrow(new IllegalStateException("DB"));

        service.onMarketClosed(new MarketClosedEvent(TODAY, 1L, 10_000));

        assertThat(stock.getFairPrice()).isNull();
    }

    private StockCandle candle(int hour, long high, long low, long close, long volume) {
        return new StockCandle(stock, CandleInterval.ONE_MINUTE, TODAY.atTime(hour, 0), close, high, low, close,
                volume, 0L, 0L);
    }
}
