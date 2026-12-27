package com.example.vstock.global.sse;

import java.io.IOException;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.atomic.AtomicBoolean;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.event.ContextClosedEvent;
import org.springframework.context.event.EventListener;
import org.springframework.http.MediaType;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/**
 * SSE 연결을 모아 두고 토픽별로 이벤트를 내보낸다.
 *
 * <p>연결 하나가 여러 토픽을 구독한다. 구독 토픽은 연결을 맺을 때 정해지고, 바꾸려면 새로 연결한다.
 * 토픽별 구독자 수를 세어 두므로, 발행하는 쪽은 {@link #hasSubscribers(String)}로 먼저 확인해
 * 아무도 보지 않는 메시지를 만들지 않을 수 있다.
 *
 * <p>발행하는 쪽은 연결별 큐에 넣기만 하고, 실제 쓰기는 연결마다 따로 한다. 읽지 않는 클라이언트가
 * 체결 처리나 봉 집계를 멈추게 하지 않기 위해서다. 큐가 가득 차면 그 연결을 버리고, 브라우저가 다시 연결해
 * REST로 최신 값을 받는다.
 *
 * <p>인메모리다. 서버를 여러 대로 늘리면 인스턴스별로 연결이 분리되므로 외부 브로커(Redis 등)가 필요하다.
 */
@Slf4j
@Component
public class SseHub {

    /** 연결이 살아 있는지 확인하는 주석 줄을 보내는 간격(ms). 끊긴 연결을 정리하고 프록시의 유휴 종료를 막는다. */
    static final long HEARTBEAT_MILLIS = 15_000L;
    /** 브라우저가 연결이 끊겼을 때 다시 연결을 시도하기까지 기다리는 시간(ms). */
    private static final long RECONNECT_MILLIS = 3_000L;

    /** 연결 하나에 쌓아 둘 수 있는 미전송 이벤트 수. */
    private static final int QUEUE_CAPACITY = 1_000;

    private final CopyOnWriteArrayList<Subscriber> subscribers = new CopyOnWriteArrayList<>();
    // 토픽 → 구독자 수. 읽기는 락 없이, 쓰기는 이 객체의 락 안에서만 한다.
    private final Map<String, Integer> subscriberCounts = new ConcurrentHashMap<>();
    private final ExecutorService senders = Executors.newVirtualThreadPerTaskExecutor();
    private volatile boolean closing;

    /** 연결을 하나 열고 토픽을 구독시킨다. 반환한 emitter를 컨트롤러가 그대로 돌려주면 된다. */
    public SseEmitter connect(Set<String> topics) {
        SseEmitter emitter = new SseEmitter(0L); // 시간 제한 없음. 끊김은 하트비트와 쓰기 실패로 감지한다.
        Subscriber subscriber = new Subscriber(emitter, Set.copyOf(topics));
        emitter.onCompletion(() -> remove(subscriber));
        emitter.onTimeout(() -> close(subscriber));
        emitter.onError(error -> remove(subscriber));

        // 헤더를 바로 내보내 브라우저의 open 이벤트를 앞당기고, 재연결 간격을 알려 준다.
        offer(subscriber, SseEmitter.event().reconnectTime(RECONNECT_MILLIS).comment("connected"));
        register(subscriber);
        if (closing) {
            close(subscriber);
        }
        return emitter;
    }

    /** 이 토픽을 구독 중인 연결이 하나라도 있는지. */
    public boolean hasSubscribers(String topic) {
        return subscriberCounts.containsKey(topic);
    }

    /** 구독자가 있는 토픽 중 prefix로 시작하는 것. 주기적으로 상태를 다시 계산해 보내는 발행자가 쓴다. */
    public Set<String> findSubscribedTopics(String prefix) {
        return subscriberCounts.keySet().stream()
                .filter(topic -> topic.startsWith(prefix))
                .collect(java.util.stream.Collectors.toUnmodifiableSet());
    }

    /** 이 토픽을 구독한 연결에 이벤트를 보낸다. 이벤트 이름은 토픽 이름이다. 전송을 기다리지 않는다. */
    public void send(String topic, Object payload) {
        for (Subscriber subscriber : subscribers) {
            if (subscriber.topics.contains(topic)) {
                offer(subscriber, SseEmitter.event().name(topic).data(payload, MediaType.APPLICATION_JSON));
            }
        }
    }

    @Scheduled(fixedDelay = HEARTBEAT_MILLIS)
    public void heartbeat() {
        for (Subscriber subscriber : subscribers) {
            offer(subscriber, SseEmitter.event().comment("keepalive"));
        }
    }

    /** 현재 열려 있는 연결 수. */
    public int connectionCount() {
        return subscribers.size();
    }

    // 열린 스트림은 끝나지 않는 요청이라, 먼저 닫지 않으면 graceful shutdown이 제한 시간(30초)을 다 기다린다.
    @EventListener(ContextClosedEvent.class)
    public void closeAll() {
        closing = true;
        subscribers.forEach(this::close);
    }

    @PreDestroy
    void shutdown() {
        senders.shutdown();
    }

    private synchronized void register(Subscriber subscriber) {
        subscribers.add(subscriber);
        subscriber.topics.forEach(topic -> subscriberCounts.merge(topic, 1, Integer::sum));
    }

    private synchronized void remove(Subscriber subscriber) {
        subscriber.closed = true;
        if (!subscribers.remove(subscriber)) {
            return;
        }
        subscriber.topics.forEach(topic ->
                subscriberCounts.computeIfPresent(topic, (key, count) -> count <= 1 ? null : count - 1));
    }

    // 쓰기가 막힌 연결의 complete()는 함께 막히므로, 호출한 스레드가 아니라 전송 스레드에서 끝낸다.
    private void close(Subscriber subscriber) {
        remove(subscriber);
        scheduleDrain(subscriber);
    }

    private void offer(Subscriber subscriber, SseEmitter.SseEventBuilder event) {
        if (subscriber.closed) {
            return;
        }
        if (!subscriber.queue.offer(event)) {
            log.warn("SSE 전송이 밀려 연결을 정리한다. topics={}", subscriber.topics);
            close(subscriber);
            return;
        }
        scheduleDrain(subscriber);
    }

    // 연결마다 동시에 하나만 돌게 해 이벤트 순서를 지킨다.
    private void scheduleDrain(Subscriber subscriber) {
        if (!senders.isShutdown() && subscriber.draining.compareAndSet(false, true)) {
            senders.execute(() -> drain(subscriber));
        }
    }

    private void drain(Subscriber subscriber) {
        try {
            SseEmitter.SseEventBuilder event;
            while (!subscriber.closed && (event = subscriber.queue.poll()) != null) {
                subscriber.emitter.send(event);
            }
        } catch (IOException | RuntimeException e) {
            log.debug("SSE 전송 실패, 연결을 정리한다. cause={}", e.toString());
            remove(subscriber);
        }
        boolean completed = subscriber.closed;
        if (completed) {
            subscriber.queue.clear();
            try {
                subscriber.emitter.complete();
            } catch (RuntimeException e) {
                log.debug("이미 끝난 SSE 연결 정리 중 예외", e);
            }
        }
        subscriber.draining.set(false);
        // 위 확인 뒤에 쌓인 이벤트나 닫기 요청을 놓치지 않는다.
        if (!completed && (subscriber.closed || !subscriber.queue.isEmpty())) {
            scheduleDrain(subscriber);
        }
    }

    private static final class Subscriber {
        private final SseEmitter emitter;
        private final Set<String> topics;
        private final LinkedBlockingQueue<SseEmitter.SseEventBuilder> queue =
                new LinkedBlockingQueue<>(QUEUE_CAPACITY);
        private final AtomicBoolean draining = new AtomicBoolean();
        private volatile boolean closed;

        private Subscriber(SseEmitter emitter, Set<String> topics) {
            this.emitter = emitter;
            this.topics = topics;
        }
    }
}
