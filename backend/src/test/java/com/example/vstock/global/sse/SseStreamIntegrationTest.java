package com.example.vstock.global.sse;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import com.example.vstock.domain.stock.dto.CandleResponse;
import com.example.vstock.domain.stock.dto.PriceResponse;
import com.example.vstock.domain.stock.entity.CandleInterval;
import com.example.vstock.domain.stock.event.TradeEvent;
import com.example.vstock.domain.stock.service.LatestPriceStore;
import com.example.vstock.domain.stock.service.StockMessagePublisher;
import com.example.vstock.domain.stock.service.StockPriceListener;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.hibernate.autoconfigure.HibernateJpaAutoConfiguration;
import org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration;
import org.springframework.boot.jdbc.autoconfigure.DataSourceTransactionManagerAutoConfiguration;
import org.springframework.boot.security.autoconfigure.UserDetailsServiceAutoConfiguration;
import org.springframework.boot.security.autoconfigure.web.servlet.ServletWebSecurityAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.transaction.annotation.EnableTransactionManagement;

/**
 * SSE 스트림 검증. 연결 → 토픽 구독 → 수신까지 실제 서버를 띄워 확인한다.
 * DB 자동설정은 제외하고 띄우므로 로컬 MySQL이 필요하지 않다.
 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        classes = SseStreamIntegrationTest.StreamOnlyApp.class,
        properties = "spring.profiles.active=test"
)
class SseStreamIntegrationTest {

    private static final long WAIT_MILLIS = 5_000L;
    private static final long SETTLE_MILLIS = 500L;

    @LocalServerPort
    private int port;

    @Autowired
    private StockMessagePublisher publisher;

    @Autowired
    private SseHub hub;

    @Autowired
    private ApplicationEventPublisher eventPublisher;

    @Test
    void 연결하면_event_stream으로_응답하고_연결_직후_주석을_보낸다() throws Exception {
        try (SseTestClient client = SseTestClient.connect(port, "price:1")) {
            assertThat(client.status()).isEqualTo(200);
            assertThat(client.contentType()).startsWith("text/event-stream");
            assertThat(client.nextComment(WAIT_MILLIS)).isEqualTo("connected");
        }
    }

    @Test
    void 구독한_종목의_체결가를_토픽_이름의_이벤트로_받는다() throws Exception {
        try (SseTestClient client = SseTestClient.connect(port, "price:1")) {
            publisher.publishPrice(1L, new PriceResponse(1L, 10_500L, 2L, 1_793_059_200_000L));

            PriceResponse message = client.next("price:1", PriceResponse.class, WAIT_MILLIS);

            assertThat(message).isNotNull();
            assertThat(message.price()).isEqualTo(10_500L);
            assertThat(message.quantity()).isEqualTo(2L);
        }
    }

    @Test
    void 호가_토픽도_같은_방식으로_받는다() throws Exception {
        try (SseTestClient client = SseTestClient.connect(port, "orderbook:1")) {
            publisher.publishOrderbook(1L, new PriceResponse(1L, 9_900L, 1L, 1L));

            assertThat(client.next("orderbook:1", PriceResponse.class, WAIT_MILLIS).price()).isEqualTo(9_900L);
        }
    }

    @Test
    void 한_연결에서_여러_토픽을_구독하면_각각_받고_구독하지_않은_종목은_받지_않는다() throws Exception {
        try (SseTestClient client = SseTestClient.connect(port, "price:1,price:2")) {
            publisher.publishPrice(3L, new PriceResponse(3L, 30_000L, 1L, 1L));
            publisher.publishPrice(2L, new PriceResponse(2L, 20_000L, 1L, 1L));
            publisher.publishPrice(1L, new PriceResponse(1L, 10_000L, 1L, 1L));

            SseTestClient.Event first = client.next(WAIT_MILLIS);
            SseTestClient.Event second = client.next(WAIT_MILLIS);

            assertThat(first.name()).isEqualTo("price:2");
            assertThat(second.name()).isEqualTo("price:1");
            assertThat(client.next(SETTLE_MILLIS)).as("종목 3은 구독하지 않았다").isNull();
        }
    }

    @Test
    void 체결이_발생하면_구독자에게_바뀐_현재가가_푸시된다() throws Exception {
        try (SseTestClient client = SseTestClient.connect(port, "price:4")) {
            Instant executedAt = Instant.parse("2026-10-27T01:00:00Z");

            eventPublisher.publishEvent(new TradeEvent(4L, 10_700L, 3L, executedAt));

            PriceResponse message = client.next("price:4", PriceResponse.class, WAIT_MILLIS);
            assertThat(message.stockId()).isEqualTo(4L);
            assertThat(message.price()).isEqualTo(10_700L);
            assertThat(message.quantity()).isEqualTo(3L);
            assertThat(message.executedAt()).isEqualTo(executedAt.toEpochMilli());
        }
    }

    @Test
    void 구독한_간격의_봉은_모아서_보내고_구독하지_않은_간격은_받지_않는다() throws Exception {
        try (SseTestClient client = SseTestClient.connect(port, "candles:8:1m")) {
            CandleResponse candle = new CandleResponse(1_793_059_200L, 100, 120, 90, 110, 7, false, 3);

            publisher.publishCandle(8L, CandleInterval.TEN_MINUTES, candle);
            publisher.publishCandle(8L, CandleInterval.ONE_MINUTE, candle);

            CandleResponse received = client.next("candles:8:1m", CandleResponse.class, WAIT_MILLIS);
            assertThat(received.time()).isEqualTo(1_793_059_200L);
            assertThat(received.close()).isEqualTo(110L);
            assertThat(received.finalized()).isFalse();
            assertThat(client.next(SETTLE_MILLIS)).isNull();
        }
    }

    @Test
    void 연결을_끊으면_그_연결의_구독이_정리된다() throws Exception {
        String topic = StreamTopic.stockCandle(9L, "1m");
        SseTestClient client = SseTestClient.connect(port, topic);
        assertThat(hub.hasSubscribers(topic)).isTrue();

        client.close();
        // 끊긴 연결은 다음 쓰기에서 실패해야 정리된다. 하트비트를 기다리지 않고 직접 보낸다.
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(WAIT_MILLIS);
        while (hub.hasSubscribers(topic) && System.nanoTime() < deadline) {
            hub.heartbeat();
            Thread.sleep(50L);
        }

        assertThat(hub.hasSubscribers(topic)).isFalse();
    }

    @Test
    void 같은_토픽을_구독한_연결이_둘이면_하나가_끊겨도_구독자로_남는다() throws Exception {
        String topic = StreamTopic.stockPrice(10L);
        try (SseTestClient stays = SseTestClient.connect(port, topic)) {
            SseTestClient leaves = SseTestClient.connect(port, topic);
            leaves.close();
            long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(WAIT_MILLIS);
            while (hub.connectionCount() > 1 && System.nanoTime() < deadline) {
                hub.heartbeat();
                Thread.sleep(50L);
            }

            assertThat(hub.hasSubscribers(topic)).isTrue();
            publisher.publishPrice(10L, new PriceResponse(10L, 1L, 1L, 1L));
            assertThat(stays.next(topic, PriceResponse.class, WAIT_MILLIS)).isNotNull();
        }
    }

    @Test
    void 잘못된_토픽이면_400으로_거절한다() throws Exception {
        for (String bad : new String[]{"news:1", "price:abc", "candles:1:2m", "price:1,bad"}) {
            SseTestClient.connect(port, bad, 400).close();
        }
    }

    @Test
    void 연결_하나에_담을_수_있는_토픽_수를_넘으면_400으로_거절한다() throws Exception {
        StringBuilder topics = new StringBuilder();
        for (int id = 1; id <= StreamController.MAX_TOPICS + 1; id++) {
            topics.append(id == 1 ? "" : ",").append("price:").append(id);
        }

        SseTestClient.connect(port, topics.toString(), 400).close();
    }

    @Test
    void 하트비트는_연결을_유지하는_주석을_보낸다() throws Exception {
        try (SseTestClient client = SseTestClient.connect(port, "price:11")) {
            client.nextComment(WAIT_MILLIS); // connected

            hub.heartbeat();

            assertThat(client.nextComment(WAIT_MILLIS)).isEqualTo("keepalive");
        }
    }

    @Test
    void 읽지_않는_클라이언트가_있어도_발행은_막히지_않고_그_연결은_정리된다() throws Exception {
        String topic = StreamTopic.stockPrice(12L);
        try (Socket stalled = new Socket()) {
            stalled.setReceiveBufferSize(1024);
            stalled.connect(new InetSocketAddress("127.0.0.1", port));
            stalled.getOutputStream().write(("GET /stream?topics=" + topic + " HTTP/1.1\r\nHost: localhost\r\n\r\n")
                    .getBytes(StandardCharsets.US_ASCII));
            long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(WAIT_MILLIS);
            while (!hub.hasSubscribers(topic) && System.nanoTime() < deadline) {
                Thread.sleep(20L);
            }
            assertThat(hub.hasSubscribers(topic)).isTrue();

            String large = "x".repeat(16 * 1024);
            assertTimeoutPreemptively(Duration.ofSeconds(5), () -> {
                for (int i = 0; i < 3_000; i++) {
                    hub.send(topic, large);
                }
            });

            assertThat(hub.hasSubscribers(topic)).isFalse();
        }
    }

    @Configuration
    @EnableScheduling
    @EnableTransactionManagement
    @EnableAutoConfiguration(exclude = {
            DataSourceAutoConfiguration.class,
            DataSourceTransactionManagerAutoConfiguration.class,
            HibernateJpaAutoConfiguration.class,
            ServletWebSecurityAutoConfiguration.class,
            UserDetailsServiceAutoConfiguration.class
    })
    @Import({
            SseHub.class,
            StreamController.class,
            StockMessagePublisher.class,
            LatestPriceStore.class,
            StockPriceListener.class
    })
    static class StreamOnlyApp {
    }
}
