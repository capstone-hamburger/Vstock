package com.example.vstock.domain.order.controller;

import com.example.vstock.domain.order.dto.StreamTicketResponse;
import com.example.vstock.domain.user.repository.UserRepository;
import com.example.vstock.global.security.CustomUserDetails;
import com.example.vstock.global.security.StreamTicketService;
import com.example.vstock.global.sse.SseHub;
import com.example.vstock.global.sse.StreamTopic;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/**
 * 내 주문 알림 스트림. 티켓을 받고({@code POST /users/me/stream-tickets}, Bearer 필요) 그 티켓으로 연결한다
 * ({@code GET /stream?ticket=}). 이벤트 이름은 {@code orders:{userId}}이고 데이터는 주문 목록 항목과 같다.
 * 같은 연결로 내 알림({@code notifications:{userId}}, 데이터는 알림 목록 항목)도 받는다.
 */
@RestController
@RequiredArgsConstructor
public class OrderStreamController {

    private final StreamTicketService ticketService;
    private final UserRepository userRepository;
    private final SseHub hub;

    @PostMapping("/users/me/stream-tickets")
    @ResponseStatus(HttpStatus.CREATED)
    public StreamTicketResponse createStreamTicket(@AuthenticationPrincipal CustomUserDetails userDetails) {
        return new StreamTicketResponse(ticketService.issue(userDetails.getUserId()),
                StreamTicketService.TTL.toSeconds());
    }

        // 운영 nginx가 /stream 경로만 백엔드로 넘기고 SSE 설정(버퍼링 끄기 등)도 그 경로에 있어, 같은 경로에서
    // ticket 파라미터 유무로 나눈다. ticket이 있으면 이 핸들러가 받고 topics는 무시한다.
    @GetMapping(value = "/stream", params = "ticket", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter streamMyOrders(@RequestParam String ticket) {
        Long userId = ticketService.consume(ticket)
                .filter(userRepository::existsById)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.UNAUTHORIZED, "유효하지 않은 스트림 티켓입니다."));
        return hub.connect(Set.of(StreamTopic.userOrders(userId), StreamTopic.userNotifications(userId)));
    }
}
