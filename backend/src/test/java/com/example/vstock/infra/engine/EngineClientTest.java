package com.example.vstock.infra.engine;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.example.vstock.infra.engine.dto.EngineCancelRequest;
import com.example.vstock.infra.engine.dto.EngineCancelResult;
import com.example.vstock.infra.engine.dto.EngineCurrentPriceRequest;
import com.example.vstock.infra.engine.dto.EngineErrorReply;
import com.example.vstock.infra.engine.dto.EngineOrderRequest;
import com.example.vstock.infra.engine.dto.EngineOrderResult;
import com.example.vstock.infra.engine.dto.EngineResponse;
import java.net.URI;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

class EngineClientTest {

    private final EngineProperties properties = new EngineProperties(true, Map.of(),
            Duration.ofSeconds(1), Duration.ofSeconds(1), Duration.ofSeconds(1));

    @Test
    void 연결_전과_복구_중에는_일반_요청을_보내지_않는다() throws Exception {
        FakeMatchingEngine engine = new FakeMatchingEngine();
        EngineClient client = new EngineClient(1, URI.create("ws://fake/"), engine, new EngineJsonCodec(), properties);

        assertFailedWith(client.send(new EngineCurrentPriceRequest(1)), EngineUnavailableException.class);
        assertThat(client.connect()).isPresent();
        assertFailedWith(client.send(new EngineCurrentPriceRequest(1)), EngineUnavailableException.class);
        assertThat(client.sendForRecovery(new EngineCurrentPriceRequest(1)).get(1, TimeUnit.SECONDS)).isNotNull();
        client.markReady();
        assertThat(engine.receivedMessages()).hasSize(1);
    }

    @Test
    void 응답은_보낸_순서대로_대응되고_ID_없는_ERROR도_해당_요청에_돌아간다() throws Exception {
        FakeMatchingEngine engine = new FakeMatchingEngine();
        EngineClient client = new EngineClient(1, URI.create("ws://fake/"), engine, new EngineJsonCodec(), properties);
        client.connect();
        client.markReady();

        CompletableFuture<EngineResponse> sell = client.send(new EngineOrderRequest("SELL", 1, 11, 5, 100, 3));
        engine.internalErrorAfterProcessing(1);
        CompletableFuture<EngineResponse> buy = client.send(new EngineOrderRequest("BUY", 1, 12, 6, 100, 1));
        CompletableFuture<EngineResponse> cancel = client.send(new EngineCancelRequest(1, 11, 5));

        assertThat(sell.get(1, TimeUnit.SECONDS).reply()).isInstanceOf(EngineOrderResult.class);
        assertThat(buy.get(1, TimeUnit.SECONDS).reply()).isInstanceOf(EngineErrorReply.class);
        EngineCancelResult canceled = (EngineCancelResult) cancel.get(1, TimeUnit.SECONDS).reply();
        assertThat(canceled.canceledQuantity()).isEqualTo(2);     // 오류 응답이었지만 엔진은 1주를 체결했다
        assertThat(sell.get().engineSessionId()).isEqualTo(client.getSessionId());
    }

    @Test
    void 응답_전에_연결이_끊기면_유실로_알리고_재연결하면_새_세션을_쓴다() throws Exception {
        FakeMatchingEngine engine = new FakeMatchingEngine();
        EngineClient client = new EngineClient(1, URI.create("ws://fake/"), engine, new EngineJsonCodec(), properties);
        String first = client.connect().orElseThrow();
        client.markReady();
        engine.loseNextResponses(1);

        assertFailedWith(client.send(new EngineOrderRequest("SELL", 1, 21, 5, 100, 3)), EngineResponseLostException.class);
        assertThat(client.getState()).isEqualTo(EngineClient.State.DISCONNECTED);
        String second = client.connect().orElseThrow();
        assertThat(second).isNotEqualTo(first);
    }

    @Test
    void 엔진이_연결을_거부하면_연결하지_않는다() {
        FakeMatchingEngine engine = new FakeMatchingEngine();
        engine.setAvailable(false);
        EngineClient client = new EngineClient(1, URI.create("ws://fake/"), engine, new EngineJsonCodec(), properties);
        assertThat(client.connect()).isEmpty();
        assertThat(client.getState()).isEqualTo(EngineClient.State.DISCONNECTED);
    }

    private static void assertFailedWith(CompletableFuture<?> future, Class<? extends Throwable> type) {
        assertThatThrownBy(() -> future.get(2, TimeUnit.SECONDS)).isInstanceOf(ExecutionException.class)
                .hasCauseInstanceOf(type);
    }
}
