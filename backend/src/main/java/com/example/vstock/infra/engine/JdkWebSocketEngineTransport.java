package com.example.vstock.infra.engine;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.atomic.AtomicBoolean;

/** JDK {@link java.net.http.WebSocket}으로 엔진에 붙는다. 추가 의존성 없이 text 메시지만 쓴다. */
public class JdkWebSocketEngineTransport implements EngineTransport {

    private volatile WebSocket webSocket;

    @Override
    public CompletableFuture<Void> connect(URI uri, Duration timeout, Listener listener) {
        HttpClient client = HttpClient.newBuilder().connectTimeout(timeout).build();
        return client.newWebSocketBuilder()
                .connectTimeout(timeout)
                .buildAsync(uri, new Adapter(listener))
                .thenAccept(ws -> this.webSocket = ws);
    }

    @Override
    public CompletableFuture<Void> send(String text) {
        WebSocket ws = webSocket;
        if (ws == null) {
            return CompletableFuture.failedFuture(new IllegalStateException("연결되지 않았습니다."));
        }
        return ws.sendText(text, true).thenApply(ignored -> null);
    }

    @Override
    public void close() {
        WebSocket ws = webSocket;
        if (ws != null) {
            ws.abort();
        }
    }

    private static final class Adapter implements WebSocket.Listener {

        private final Listener listener;
        private final StringBuilder buffer = new StringBuilder();
        private final AtomicBoolean closed = new AtomicBoolean();

        private Adapter(Listener listener) {
            this.listener = listener;
        }

        @Override
        public CompletionStage<?> onText(WebSocket webSocket, CharSequence data, boolean last) {
            buffer.append(data);
            if (last) {
                String text = buffer.toString();
                buffer.setLength(0);
                listener.onMessage(text);
            }
            webSocket.request(1);
            return null;
        }

        @Override
        public CompletionStage<?> onClose(WebSocket webSocket, int statusCode, String reason) {
            if (closed.compareAndSet(false, true)) {
                listener.onClosed(statusCode == WebSocket.NORMAL_CLOSURE ? null
                        : new IllegalStateException("엔진 연결 종료 code=" + statusCode + " reason=" + reason));
            }
            return null;
        }

        @Override
        public void onError(WebSocket webSocket, Throwable error) {
            if (closed.compareAndSet(false, true)) {
                listener.onClosed(error);
            }
        }
    }
}
