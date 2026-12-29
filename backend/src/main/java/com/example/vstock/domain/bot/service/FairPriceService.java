package com.example.vstock.domain.bot.service;

import com.example.vstock.domain.bot.event.MarketClosedEvent;
import com.example.vstock.domain.stock.entity.CandleInterval;
import com.example.vstock.domain.stock.entity.Stock;
import com.example.vstock.domain.stock.entity.StockCandle;
import com.example.vstock.domain.stock.repository.StockCandleRepository;
import com.example.vstock.domain.stock.repository.StockRepository;
import com.example.vstock.global.config.BotProperties;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.OptionalLong;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 봇 적정가의 기준값(종목 가치, {@code stocks.fair_price})을 폐장 때 갱신한다.
 *
 * <p>그날 1분봉으로 거래량 가중 평균가를 구해 {@link BotProperties.FairPrice#next}로 누적 반영한다. 체결가 한두 건이
 * 튀어도 거래량이 적으면 평균가가 거의 안 움직이고, 평균가가 튀어도 가치는 smoothing만큼(하루 한도 안)만 따라간다.
 * 체결이 없던 날은 가치를 그대로 둔다. 실패해도 장 운영은 계속된다(가치가 하루 늦게 반영될 뿐이다).
 */
@Slf4j
@Service
public class FairPriceService {

    private final StockRepository stockRepository;
    private final StockCandleRepository stockCandleRepository;
    private final BotProperties.FairPrice rule;
    private final Clock clock;
    private final TransactionTemplate transactions;

    public FairPriceService(StockRepository stockRepository, StockCandleRepository stockCandleRepository,
                            BotProperties botProperties, Clock clock, TransactionTemplate transactions) {
        this.stockRepository = stockRepository;
        this.stockCandleRepository = stockCandleRepository;
        this.rule = botProperties.fairPrice();
        this.clock = clock;
        this.transactions = transactions;
    }

    @EventListener
    public void onMarketClosed(MarketClosedEvent event) {
        try {
            updateFairPrice(event.stockId(), event.date());
        } catch (RuntimeException e) {
            log.error("폐장: 적정가 기준값 갱신 실패 stockId={}", event.stockId(), e);
        }
    }

    /** 거래일 date의 평균가를 가치에 누적 반영한다. @return 새 가치. 체결이 없었으면 빈 값 */
    public OptionalLong updateFairPrice(Long stockId, LocalDate date) {
        OptionalLong average = findAveragePrice(stockId, date.atStartOfDay(), LocalDateTime.now(clock));
        if (average.isEmpty()) {
            log.info("폐장: 체결이 없어 적정가 기준값을 그대로 둡니다. stockId={}", stockId);
            return OptionalLong.empty();
        }
        Long next = transactions.execute(status -> {
            Stock stock = stockRepository.findById(stockId)
                    .orElseThrow(() -> new IllegalStateException("종목이 없습니다. stockId=" + stockId));
            long before = stock.getFairPriceOrBase();
            long after = rule.next(before, average.getAsLong());
            stock.updateFairPrice(after);
            log.info("폐장: 적정가 기준값 {}원 → {}원 (오늘 평균가 {}원) stockId={}", before, after, average.getAsLong(),
                    stockId);
            return after;
        });
        return next == null ? OptionalLong.empty() : OptionalLong.of(next);
    }

    /** [from, to) 1분봉의 거래량 가중 평균가. 봉마다 (고가 + 저가 + 종가) / 3을 그 봉의 가격으로 본다. */
    OptionalLong findAveragePrice(Long stockId, LocalDateTime from, LocalDateTime to) {
        List<StockCandle> candles = stockCandleRepository.findCandlesAscending(stockId, CandleInterval.ONE_MINUTE,
                from, to);
        double amount = 0;
        long volume = 0;
        for (StockCandle candle : candles) {
            if (candle.getVolume() == null || candle.getVolume() <= 0) {
                continue;
            }
            double typical = (candle.getHighPrice() + candle.getLowPrice() + candle.getClosePrice()) / 3.0;
            amount += typical * candle.getVolume();
            volume += candle.getVolume();
        }
        return volume == 0 ? OptionalLong.empty() : OptionalLong.of(Math.round(amount / volume));
    }
}
