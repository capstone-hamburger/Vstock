package com.example.vstock.global.security;

import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

/**
 * 인증이 필요한 SSE 연결용 일회용 티켓.
 *
 * <p>브라우저 {@code EventSource}는 Authorization 헤더를 붙일 수 없다. 액세스 토큰을 URL에 넣으면 접근 로그 등에
 * 남으므로, 토큰으로 짧게 사는 티켓을 받아 URL에 붙이고 연결할 때 한 번 쓰고 버린다.
 * 서버 메모리에만 두므로 서버가 여러 대가 되면 공유 저장소로 옮겨야 한다.
 */
@Service
@RequiredArgsConstructor
public class StreamTicketService {

    public static final Duration TTL = Duration.ofSeconds(30);
    private static final int TICKET_BYTES = 32;
    private static final int MAX_TICKETS = 10_000;

    private final Clock clock;
    private final SecureRandom random = new SecureRandom();
    private final Map<String, Ticket> tickets = new ConcurrentHashMap<>();

    public String issue(Long userId) {
        Instant now = clock.instant();
        tickets.values().removeIf(ticket -> !ticket.expiresAt().isAfter(now));
        if (tickets.size() >= MAX_TICKETS) {
            throw new IllegalStateException("발급된 스트림 티켓이 너무 많습니다.");
        }
        byte[] bytes = new byte[TICKET_BYTES];
        random.nextBytes(bytes);
        String value = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        tickets.put(value, new Ticket(userId, now.plus(TTL)));
        return value;
    }

    /** 티켓을 쓰고 버린다. 없거나 만료됐거나 이미 쓴 티켓이면 빈 값. */
    public Optional<Long> consume(String value) {
        if (value == null) {
            return Optional.empty();
        }
        Ticket ticket = tickets.remove(value);
        if (ticket == null || !ticket.expiresAt().isAfter(clock.instant())) {
            return Optional.empty();
        }
        return Optional.of(ticket.userId());
    }

    private record Ticket(Long userId, Instant expiresAt) { }
}
