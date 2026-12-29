package com.example.vstock.domain.notification.controller;

import com.example.vstock.domain.notification.dto.FindNotificationListResponse;
import com.example.vstock.domain.notification.service.NotificationService;
import com.example.vstock.global.security.CustomUserDetails;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * 내 알림. 새 알림은 주문 알림 스트림({@code GET /stream?ticket=})에 {@code notifications:{userId}} 이벤트로도 온다.
 */
@RestController
@RequiredArgsConstructor
public class NotificationController {

    private final NotificationService notificationService;

    /** 최근 알림 20개와 읽지 않은 알림 수. */
    @GetMapping("/users/me/notifications")
    public FindNotificationListResponse findNotifications(@AuthenticationPrincipal CustomUserDetails userDetails) {
        return notificationService.findNotifications(userDetails.getUserId());
    }

    /** 읽은 알림을 지운다. upTo(읽은 목록의 가장 큰 알림 ID) 이하만 지워 읽는 사이에 온 알림은 남긴다. */
    @DeleteMapping("/users/me/notifications")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deleteNotifications(@AuthenticationPrincipal CustomUserDetails userDetails,
                                    @RequestParam(required = false) Long upTo) {
        notificationService.deleteNotifications(userDetails.getUserId(), upTo);
    }
}
