package com.example.vstock.infra.engine;

import java.net.URI;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;

/**
 * 엔진과 주고받는 text 메시지 통로. 연결 하나는 요청을 받은 순서대로 응답한다(엔진 명세 1장).
 * 테스트는 이 인터페이스로 가짜 엔진을 끼운다.
 */
public interface EngineTransport {

    CompletableFuture<Void> connect(URI uri, Duration timeout, Listener listener);

    /** 이전 전송이 끝난 뒤에 호출해야 한다. */
    CompletableFuture<Void> send(String text);

    void close();

    interface Listener {

        void onMessage(String text);

        /** 연결이 끊겼다. 정상 종료면 error는 null이다. 한 번만 호출된다. */
        void onClosed(Throwable error);
    }

    @FunctionalInterface
    interface Factory {
        EngineTransport create();
    }
}
