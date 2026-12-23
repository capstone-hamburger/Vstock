package com.example.vstock.global.sse;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import tools.jackson.databind.json.JsonMapper;

/** 테스트용 SSE 클라이언트. 응답 헤더를 받을 때까지 기다린 뒤 이벤트를 큐에 쌓는다. */
public final class SseTestClient implements AutoCloseable {

    public record Event(String name, String data) {
    }

    private static final JsonMapper MAPPER = JsonMapper.builder().build();

    private final HttpResponse<java.io.InputStream> response;
    private final BlockingQueue<Event> events = new LinkedBlockingQueue<>();
    private final BlockingQueue<String> comments = new LinkedBlockingQueue<>();
    private final Thread reader;

    private SseTestClient(HttpResponse<java.io.InputStream> response) {
        this.response = response;
        this.reader = Thread.ofVirtual().unstarted(this::readLoop);
        this.reader.start();
    }

    /** {@code /stream?topics=...}에 연결한다. 헤더까지 받으면 반환한다. */
    public static SseTestClient connect(int port, String topics) throws Exception {
        return connect(port, topics, 200);
    }

    public static SseTestClient connect(int port, String topics, int expectedStatus) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/stream?topics=" + topics))
                .header("Accept", "text/event-stream")
                .GET().build();
        HttpResponse<java.io.InputStream> response = HttpClient.newHttpClient()
                .send(request, HttpResponse.BodyHandlers.ofInputStream());
        if (response.statusCode() != expectedStatus) {
            throw new AssertionError("상태 코드가 " + expectedStatus + "가 아니라 " + response.statusCode());
        }
        return new SseTestClient(response);
    }

    public int status() {
        return response.statusCode();
    }

    public String contentType() {
        return response.headers().firstValue("Content-Type").orElse("");
    }

    /** 다음 이벤트. 시간 안에 없으면 null. */
    public Event next(long millis) throws InterruptedException {
        return events.poll(millis, TimeUnit.MILLISECONDS);
    }

    /** 다음 이벤트의 data를 type으로 읽는다. 시간 안에 없으면 null. */
    public <T> T next(String name, Class<T> type, long millis) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(millis);
        while (true) {
            long left = TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime());
            Event event = left <= 0 ? null : events.poll(left, TimeUnit.MILLISECONDS);
            if (event == null) {
                return null;
            }
            if (event.name().equals(name)) {
                return MAPPER.readValue(event.data(), type);
            }
        }
    }

    /** 주석 줄(`:connected`, `:keepalive`)이 올 때까지 기다린다. */
    public String nextComment(long millis) throws InterruptedException {
        return comments.poll(millis, TimeUnit.MILLISECONDS);
    }

    @Override
    public void close() {
        try {
            response.body().close();
        } catch (Exception ignored) {
            // 이미 닫힘
        }
        reader.interrupt();
    }

    private void readLoop() {
        try (BufferedReader in = new BufferedReader(new InputStreamReader(response.body(), StandardCharsets.UTF_8))) {
            String name = "message";
            StringBuilder data = new StringBuilder();
            String line;
            while ((line = in.readLine()) != null) {
                if (line.isEmpty()) {
                    if (data.length() > 0) {
                        events.add(new Event(name, data.toString()));
                    }
                    name = "message";
                    data.setLength(0);
                } else if (line.startsWith(":")) {
                    comments.add(line.substring(1).trim());
                } else if (line.startsWith("event:")) {
                    name = line.substring(6).trim();
                } else if (line.startsWith("data:")) {
                    if (data.length() > 0) {
                        data.append('\n');
                    }
                    data.append(line.substring(5).stripLeading());
                }
            }
        } catch (Exception ignored) {
            // 연결 종료
        }
    }
}
