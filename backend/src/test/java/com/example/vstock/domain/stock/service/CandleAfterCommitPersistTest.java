package com.example.vstock.domain.stock.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.vstock.domain.stock.event.TradeEvent;
import java.time.Instant;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;

/** 실제 체결처럼 트랜잭션 커밋 뒤에 전달된 이벤트로도 봉이 DB에 저장되는지 확인한다. */
@SpringBootTest
class CandleAfterCommitPersistTest {

    private static final long STOCK_ID = 920001L;

    @Autowired
    private TransactionTemplate transactions;

    @Autowired
    private ApplicationEventPublisher events;

    @Autowired
    private JdbcTemplate jdbc;

    @BeforeEach
    void createStock() {
        jdbc.update("insert ignore into stocks (stock_id, name, sector, current_price, base_price, created_at, updated_at) "
                + "values (?, '봉저장테스트', 'IT', 10000, 10000, now(), now())", STOCK_ID);
    }

    @AfterEach
    void cleanUp() {
        jdbc.update("delete from stock_candles where stock_id = ?", STOCK_ID);
        jdbc.update("delete from stocks where stock_id = ?", STOCK_ID);
    }

    @Test
    void 커밋_뒤_체결로_마감된_봉과_늦은_체결_보정이_저장된다() {
        Instant now = Instant.now();

        publishAfterCommit(new TradeEvent(STOCK_ID, 100, 1, now));
        publishAfterCommit(new TradeEvent(STOCK_ID, 110, 1, now.plusSeconds(60)));

        assertThat(oneMinuteVolume()).isEqualTo(1L);

        publishAfterCommit(new TradeEvent(STOCK_ID, 90, 5, now));

        assertThat(oneMinuteVolume()).isEqualTo(6L);
    }

    private void publishAfterCommit(TradeEvent event) {
        transactions.executeWithoutResult(status -> events.publishEvent(event));
    }

    private Long oneMinuteVolume() {
        return jdbc.queryForObject("select coalesce(sum(volume), 0) from stock_candles "
                + "where stock_id = ? and candle_interval = 'ONE_MINUTE'", Long.class, STOCK_ID);
    }
}
