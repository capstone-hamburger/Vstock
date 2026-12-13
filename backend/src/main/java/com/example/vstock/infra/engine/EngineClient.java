package com.example.vstock.infra.engine;

import com.example.vstock.infra.engine.dto.EngineCurrentPrice;
import com.example.vstock.infra.engine.dto.EngineOrderBook;
import com.example.vstock.infra.engine.dto.EngineOrderResult;
import com.example.vstock.infra.engine.dto.EngineReply;
import com.example.vstock.infra.engine.dto.EngineRequest;
import com.example.vstock.infra.engine.dto.EngineResponse;
import com.example.vstock.infra.engine.dto.EngineTrade;
import java.net.URI;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import lombok.extern.slf4j.Slf4j;

/**
 * 종목 하나를 맡은 엔진 서버와의 연결 하나.
 *
 * <p>엔진은 같은 연결의 요청을 순서대로 처리·응답하고, 응답(특히 {@code ERROR})에는 요청 ID가 없다.
 * 그래서 보낸 순서대로 대기열에 넣고, 요청과 짝이 있는 응답이 오면 맨 앞 요청에 대응시킨다.
 *
 * <p><b>엔진 세션 ID</b>: 연결이 새로 맺어질 때마다 UUID를 만든다. 엔진은 체결 응답을 그 주문을 보낸 연결에
 * 한 번만 보내고 재전송하지 않으므로, 같은 체결이 다른 연결로 다시 오는 일은 없다. 엔진을 재시작하면
 * {@code tradeId}가 1부터 다시 시작하는데, 재시작 뒤에는 반드시 새 연결이므로 (세션, tradeId)가 겹치지 않는다.
 * 같은 응답을 백엔드가 다시 처리하는 경우(수신함 재처리)에는 같은 세션 ID가 함께 저장돼 있어 중복이 걸러진다.
 */
@Slf4j
public class EngineClient {

    public enum State { DISCONNECTED, RECOVERING, READY }

    private final long stockId;
    private final URI uri;
    private final EngineTransport.Factory transportFactory;
    private final EngineJsonCodec codec;
    private final EngineProperties properties;

    private final Object lock = new Object();
    private final Deque<Pending> pending = new ArrayDeque<>();
    private EngineTransport transport;
    private String sessionId;
    private State state = State.DISCONNECTED;
    private long lastTradeId;
    private boolean initialRecovery;

    public EngineClient(long stockId, URI uri, EngineTransport.Factory transportFactory, EngineJsonCodec codec,
                        EngineProperties properties) {
        this.stockId = stockId;
        this.uri = uri;
        this.transportFactory = transportFactory;
        this.codec = codec;
        this.properties = properties;
    }

    public long getStockId() {
        return stockId;
    }

    public State getState() {
        synchronized (lock) {
            return state;
        }
    }

    public String getSessionId() {
        synchronized (lock) {
            return sessionId;
        }
    }

    /**
     * 연결한다. 성공하면 RECOVERING 상태로, 복구가 끝난 뒤 {@link #markReady()}를 불러야 일반 요청을 받는다.
     *
     * @return 새 세션 ID. 실패하면 빈 값
     */
    public Optional<String> connect() {
        synchronized (lock) {
            if (state != State.DISCONNECTED) {
                return Optional.empty();
            }
        }
        EngineTransport candidate = transportFactory.create();
        String newSession = UUID.randomUUID().toString();
        try {
            candidate.connect(uri, properties.connectTimeout(), new Listener(candidate))
                    .get(properties.connectTimeout().toMillis() + 500, TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            candidate.close();
            return Optional.empty();
        } catch (ExecutionException | TimeoutException | RuntimeException e) {
            candidate.close();
            log.warn("엔진 연결 실패 stockId={} uri={}: {}", stockId, uri, e.getMessage());
            return Optional.empty();
        }
        synchronized (lock) {
            transport = candidate;
            sessionId = newSession;
            state = State.RECOVERING;
            initialRecovery = true;
            lastTradeId = 0;
        }
        log.info("엔진 연결 stockId={} uri={} session={}", stockId, uri, newSession);
        return Optional.of(newSession);
    }

    boolean isInitialRecovery() {
        synchronized (lock) {
            return initialRecovery;
        }
    }

    public boolean markReady() {
        synchronized (lock) {
            if (state == State.RECOVERING) {
                state = State.READY;
                initialRecovery = false;
                return true;
            }
            return false;
        }
    }

    /** 새 요청만 막고 이미 전송한 요청의 응답은 계속 받는다. */
    boolean updateToRecovering() {
        synchronized (lock) {
            if (state != State.READY) {
                return false;
            }
            state = State.RECOVERING;
            return true;
        }
    }

    /** 주문 응답 대기열과 분리된 연결에서 새 스냅샷 하나만 받는다. */
    CompletableFuture<EngineOrderBook> findOrderBook() {
        EngineTransport subscription = transportFactory.create();
        CompletableFuture<EngineOrderBook> snapshot = new CompletableFuture<>();
        return subscription.connect(uri, properties.connectTimeout(), new EngineTransport.Listener() {
            @Override
            public void onMessage(String text) {
                try {
                    codec.findOrderBook(text, stockId).ifPresent(snapshot::complete);
                } catch (RuntimeException e) {
                    snapshot.completeExceptionally(e);
                }
            }

            @Override
            public void onClosed(Throwable error) {
                snapshot.completeExceptionally(new IllegalStateException("호가 구독 연결 종료", error));
            }
        }).thenCompose(ignored -> subscription.send(
                "{\"type\":\"SUBSCRIBE_ORDER_BOOK\",\"stockId\":" + stockId + "}"))
                .thenCompose(ignored -> snapshot)
                .orTimeout(properties.staleTimeout().toMillis(), TimeUnit.MILLISECONDS)
                .whenComplete((book, error) -> subscription.close());
    }

    /** 일반 요청. READY가 아니면 보내지 않고 {@link EngineUnavailableException}으로 실패한다. */
    public CompletableFuture<EngineResponse> send(EngineRequest request) {
        return send(request, false);
    }

    /** 복구 절차의 요청. RECOVERING 상태에서도 보낸다. */
    public CompletableFuture<EngineResponse> sendForRecovery(EngineRequest request) {
        return send(request, true);
    }

    private CompletableFuture<EngineResponse> send(EngineRequest request, boolean recovery) {
        CompletableFuture<EngineResponse> response = new CompletableFuture<>();
        send(request, recovery, response);
        return response;
    }

    boolean send(EngineRequest request, boolean recovery, CompletableFuture<EngineResponse> response) {
        String text = codec.toJson(request);
        synchronized (lock) {
            boolean usable = state == State.READY || (recovery && state == State.RECOVERING);
            if (!usable) {
                response.completeExceptionally(
                        new EngineUnavailableException("엔진에 연결되지 않았습니다. stockId=" + stockId + ", state=" + state));
                return false;
            }
            EngineTransport current = transport;
            pending.addLast(new Pending(response, System.nanoTime()));
            // 응답 순서와 대기열 순서를 맞추기 위해 전송도 잠금 안에서 끝낸다.
            try {
                current.send(text).get(properties.connectTimeout().toMillis(), TimeUnit.MILLISECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                disconnectLocked(current, e);
            } catch (ExecutionException | TimeoutException | RuntimeException e) {
                disconnectLocked(current, e);
            }
        }
        return true;
    }

    /** 가장 오래 기다린 요청이 제한 시간을 넘었으면 연결을 끊는다. 끊으면 재연결 후 복구가 다시 맞춘다. */
    public void closeIfStale(Duration staleTimeout) {
        synchronized (lock) {
            Pending head = pending.peekFirst();
            if (head != null && System.nanoTime() - head.sentAt() > staleTimeout.toNanos()) {
                log.error("엔진 응답 지연으로 연결을 끊는다. stockId={} session={}", stockId, sessionId);
                disconnectLocked(transport, new TimeoutException("엔진 응답 지연"));
            }
        }
    }

    public void disconnect(Throwable cause) {
        synchronized (lock) {
            disconnectLocked(transport, cause);
        }
    }

    private void disconnectLocked(EngineTransport target, Throwable cause) {
        if (target == null || target != transport) {
            return;
        }
        state = State.DISCONNECTED;
        transport = null;
        target.close();
        Pending item;
        while ((item = pending.pollFirst()) != null) {
            item.future().completeExceptionally(new EngineResponseLostException(
                    "엔진 응답을 받기 전에 연결이 끊겼습니다. stockId=" + stockId, cause));
        }
        log.warn("엔진 연결 해제 stockId={} session={}: {}", stockId, sessionId,
                cause == null ? "정상 종료" : cause.getMessage());
    }

    private void onMessage(EngineTransport source, String text) {
        Optional<EngineReply> reply;
        try {
            reply = codec.parseReply(text);
        } catch (EngineProtocolException e) {
            // 응답과 요청의 짝이 어긋났을 수 있으므로 연결을 끊고 복구로 맞춘다.
            log.error("엔진 응답 형식 오류 stockId={}: {}", stockId, e.getMessage());
            disconnect(source, e);
            return;
        }
        if (reply.isEmpty()) {
            return;
        }
        synchronized (lock) {
            if (source != transport) {
                return;
            }
            Pending item = pending.pollFirst();
            if (item == null) {
                log.error("요청 없이 도착한 엔진 응답을 버린다. stockId={} payload={}", stockId, text);
                return;
            }
            if (reply.get() instanceof EngineOrderResult result) {
                checkTradeSequence(result);
            }
            if (reply.get() instanceof EngineCurrentPrice price && price.price() == null && lastTradeId != 0) {
                item.future().completeExceptionally(new EngineRecoveryRequiredException("체결 이후 현재가 누락"));
                return;
            }
            item.future().complete(new EngineResponse(sessionId, reply.get(), text));
        }
    }

    // 백엔드 연결 하나로 모든 주문을 보내면 tradeId는 1씩 늘어난다. 건너뛰면 다른 연결의 주문이 체결됐거나 응답이 유실된 것이다.
    private void checkTradeSequence(EngineOrderResult result) {
        for (EngineTrade trade : result.trades()) {
            if (lastTradeId != 0 && trade.tradeId() != lastTradeId + 1) {
                log.warn("엔진 tradeId가 연속되지 않는다. stockId={} session={} 이전={} 현재={}",
                        stockId, sessionId, lastTradeId, trade.tradeId());
            }
            lastTradeId = trade.tradeId();
        }
    }

    private void disconnect(EngineTransport source, Throwable cause) {
        synchronized (lock) {
            disconnectLocked(source, cause);
        }
    }

    private record Pending(CompletableFuture<EngineResponse> future, long sentAt) {
    }

    private final class Listener implements EngineTransport.Listener {

        private final EngineTransport source;

        private Listener(EngineTransport source) {
            this.source = source;
        }

        @Override
        public void onMessage(String text) {
            EngineClient.this.onMessage(source, text);
        }

        @Override
        public void onClosed(Throwable error) {
            disconnect(source, error);
        }
    }
}
