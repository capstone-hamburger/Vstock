package com.example.vstock.global.sse;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

class StreamTopicTest {

    @Test
    void 종목_체결가_호가_봉_토픽을_만든다() {
        assertThat(StreamTopic.stockPrice(1L)).isEqualTo("price:1");
        assertThat(StreamTopic.stockOrderbook(2L)).isEqualTo("orderbook:2");
        assertThat(StreamTopic.stockCandle(3L, "1m")).isEqualTo("candles:3:1m");
    }

    @Test
    void 종목_ID가_없거나_양수가_아니면_거절한다() {
        assertThatThrownBy(() -> StreamTopic.stockPrice(null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> StreamTopic.stockPrice(0L)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> StreamTopic.stockOrderbook(-1L)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void 봉_간격이_비어_있으면_거절한다() {
        assertThatThrownBy(() -> StreamTopic.stockCandle(1L, " ")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> StreamTopic.stockCandle(1L, null)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void 클라이언트가_보낸_토픽을_검증해_정규화한다() {
        assertThat(StreamTopic.parse("price:1")).isEqualTo("price:1");
        assertThat(StreamTopic.parse(" orderbook:7 ")).isEqualTo("orderbook:7");
        assertThat(StreamTopic.parse("candles:1:1M")).isEqualTo("candles:1:1M");
    }

    @Test
    void 지원하지_않는_토픽은_거절한다() {
        for (String bad : new String[]{"", "price", "price:", "price:abc", "price:1:2", "news:1",
                "candles:1", "candles:1:2m", "candles:x:1m", "candles:1:1m:extra", "price:0"}) {
            assertThatThrownBy(() -> StreamTopic.parse(bad))
                    .as(bad).isInstanceOf(IllegalArgumentException.class);
        }
        assertThatThrownBy(() -> StreamTopic.parse(null)).isInstanceOf(IllegalArgumentException.class);
    }

    @org.junit.jupiter.api.Test
    void 호가_토픽에서_종목_ID를_꺼낸다() {
        assertThat(StreamTopic.parseOrderbookStockId("orderbook:12")).isEqualTo(12L);
        assertThatThrownBy(() -> StreamTopic.parseOrderbookStockId("price:12")).isInstanceOf(IllegalArgumentException.class);
    }

    @org.junit.jupiter.api.Test
    void 주문_알림_토픽은_회원_ID로_만들고_클라이언트_토픽으로는_받지_않는다() {
        assertThat(StreamTopic.userOrders(3L)).isEqualTo("orders:3");
        assertThatThrownBy(() -> StreamTopic.userOrders(0L)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> StreamTopic.parse("orders:3")).isInstanceOf(IllegalArgumentException.class);
    }
}
