package com.example.vstock.infra.engine;

import com.example.vstock.infra.engine.dto.EngineOrderBook;
import com.example.vstock.infra.engine.dto.EngineRequest;
import com.example.vstock.infra.engine.dto.EngineResponse;
import jakarta.annotation.PreDestroy;
import java.time.Clock;
import java.time.Instant;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 종목별 엔진 연결을 관리한다. 서버 기동 후와 연결이 끊겼을 때 다시 연결하고, 연결될 때마다
 * {@link EngineConnectedEvent}로 복구를 실행한 뒤에 일반 요청을 받는다.
 */
@Slf4j
@Component
public class EngineGateway {

    private final EngineProperties properties;
    private final ApplicationEventPublisher events;
    private final Clock clock;
    private final Map<Long, EngineClient> clients = new TreeMap<>();
    private final Map<Long, Instant> retryAfter = new ConcurrentHashMap<>();
    @Value("${vstock.engine.recovery-stock-id:0}")
    private long recoveryStockId;
    // 연결·복구는 수 초까지 걸릴 수 있어 공용 스케줄러(STOMP 하트비트·봉 발행과 같은 풀)를 막지 않도록 따로 돌린다.
    private final ExecutorService connector = Executors.newSingleThreadExecutor(
            Thread.ofPlatform().name("engine-connector").daemon(true).factory());
    private final AtomicBoolean connecting = new AtomicBoolean();
    private volatile boolean started;

    public EngineGateway(EngineProperties properties, EngineTransport.Factory transportFactory,
                         EngineJsonCodec codec, ApplicationEventPublisher events, Clock clock) {
        this.properties = properties;
        this.events = events;
        this.clock = clock;
        if (properties.enabled()) {
            properties.endpoints().forEach((stockId, uri) ->
                    clients.put(stockId, new EngineClient(stockId, uri, transportFactory, codec, properties)));
        }
    }

    public boolean isEnabled() {
        return properties.enabled();
    }

    public boolean isReady(long stockId) {
        EngineClient client = clients.get(stockId);
        return client != null && client.getState() == EngineClient.State.READY;
    }

    /** 응답 처리기를 등록한 future를 사용해 수신 순서대로 정산을 등록한다. */
    public boolean send(EngineRequest request, boolean recovery, CompletableFuture<EngineResponse> response) {
        EngineClient client = clients.get(request.stockId());
        if (client == null) {
            response.completeExceptionally(
                    new EngineUnavailableException("엔진이 설정되지 않은 종목입니다. stockId=" + request.stockId()));
            return false;
        }
        return client.send(request, recovery, response);
    }

    public CompletableFuture<EngineResponse> sendForRecovery(EngineRequest request) {
        EngineClient client = clients.get(request.stockId());
        if (client == null) {
            return CompletableFuture.failedFuture(
                    new EngineUnavailableException("엔진이 설정되지 않은 종목입니다. stockId=" + request.stockId()));
        }
        return client.sendForRecovery(request);
    }

    public CompletableFuture<EngineOrderBook> findOrderBook(long stockId) {
        return clients.get(stockId).findOrderBook();
    }

    public void updateToRecovering(long stockId, long engineResultId) {
        EngineClient client = clients.get(stockId);
        if (client != null) {
            if (client.updateToRecovering()) {
                log.error("정산 재시도 한도 도달, 주문 접수 중단. stockId={} engineResultId={}",
                        stockId, engineResultId);
            }
            retryAfter.putIfAbsent(stockId, clock.instant().plusSeconds(30));
        }
    }

    /** 결과를 알 수 없는 응답을 받았을 때처럼 상태를 다시 맞춰야 하면 연결을 끊는다. 다음 재연결 때 복구된다. */
    public void requestResync(long stockId, String reason) {
        EngineClient client = clients.get(stockId);
        if (client != null) {
            client.disconnect(new IllegalStateException(reason));
        }
    }

    @EventListener(ApplicationReadyEvent.class)
    public void start() {
        started = true;
        requestConnect();
    }

    /** 끊긴 연결을 다시 맺고, 응답이 오래 오지 않는 연결은 끊는다. */
    @Scheduled(fixedDelayString = "${vstock.engine.reconnect-interval-millis:2000}")
    public void maintain() {
        if (!started) {
            return;
        }
        for (EngineClient client : clients.values()) {
            if (client.getState() != EngineClient.State.DISCONNECTED) {
                client.closeIfStale(properties.staleTimeout());
            }
        }
        requestConnect();
    }

    private void requestConnect() {
        if (clients.isEmpty() || !connecting.compareAndSet(false, true)) {
            return;
        }
        try {
            connector.execute(() -> {
                try {
                    connectAll();
                } finally {
                    connecting.set(false);
                }
            });
        } catch (RuntimeException e) {
            connecting.set(false);
            throw e;
        }
    }

    /** 끊긴 연결을 모두 다시 맺는다. 같은 종목을 두 스레드가 동시에 복구하지 않도록 직렬화한다. */
    public synchronized void connectAll() {
        for (EngineClient client : clients.values()) {
            long stockId = client.getStockId();
            boolean reconnect = client.getState() == EngineClient.State.DISCONNECTED;
            if (reconnect && client.connect().isEmpty()) {
                continue;
            }
            Instant deadline = retryAfter.get(stockId);
            boolean retry = recoveryStockId == stockId || (deadline != null && !clock.instant().isBefore(deadline));
            if (client.getState() == EngineClient.State.RECOVERING && (reconnect || retry)) {
                if (recoveryStockId == stockId) {
                    recoveryStockId = 0;
                }
                if (retry) {
                    retryAfter.remove(stockId);
                }
                recover(client, retry);
            }
        }
    }

    private void recover(EngineClient client, boolean retry) {
        String session = client.getSessionId();
        try {
            events.publishEvent(new EngineConnectedEvent(client.getStockId(), session, retry, client.isInitialRecovery()));
            if (client.markReady()) {
                log.info("엔진 복구 완료, 주문 접수 시작 stockId={} session={}", client.getStockId(), session);
            }
        } catch (EngineRecoveryRequiredException e) {
            log.error("종목의 엔진 주문 접수를 보류한다. stockId={}: {}", client.getStockId(), e.getMessage());
        } catch (RuntimeException e) {
            log.error("엔진 복구 실패, 연결을 끊고 다시 시도한다. stockId={}", client.getStockId(), e);
            client.disconnect(e);
        }
    }

    @PreDestroy
    public void stop() {
        started = false;
        connector.shutdownNow();
        clients.values().forEach(client -> client.disconnect(null));
    }
}
