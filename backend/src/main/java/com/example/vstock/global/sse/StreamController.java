package com.example.vstock.global.sse;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/**
 * 실시간 시세 스트림(SSE).
 *
 * <p>종목 화면은 진입 시 REST로 스냅샷을 받고, 이 연결로 변경분만 받는다.
 * 받을 토픽은 {@code GET /stream?topics=price:1,price:2,candles:1:1m}처럼 연결할 때 정한다
 * (토픽 형식은 {@link StreamTopic}). 서버에서 클라이언트로만 흐르며, 클라이언트가 보내는 메시지는 없다.
 */
@RestController
@RequiredArgsConstructor
public class StreamController {

    /** 한 연결이 구독할 수 있는 토픽 수. 전 종목 현재가와 봉 몇 개를 담기에 충분하고, 터무니없는 요청은 막는다. */
    static final int MAX_TOPICS = 100;

    private final SseHub hub;

    @GetMapping(value = "/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter stream(@RequestParam List<String> topics) {
        if (topics.isEmpty() || topics.size() > MAX_TOPICS) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "토픽은 1~" + MAX_TOPICS + "개여야 합니다.");
        }
        Set<String> parsed = new LinkedHashSet<>();
        try {
            topics.forEach(topic -> parsed.add(StreamTopic.parse(topic)));
        } catch (IllegalArgumentException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, e.getMessage());
        }
        return hub.connect(parsed);
    }
}
