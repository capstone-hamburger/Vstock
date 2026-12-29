package com.example.vstock.domain.notification.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.example.vstock.domain.event.event.NewsPublishedEvent;
import com.example.vstock.domain.notification.dto.NotificationResponse;
import com.example.vstock.domain.notification.entity.Notification;
import com.example.vstock.domain.notification.entity.NotificationType;
import com.example.vstock.domain.notification.repository.NotificationRepository;
import com.example.vstock.domain.stock.repository.StockRepository;
import com.example.vstock.domain.user.repository.UserRepository;
import com.example.vstock.global.sse.SseHub;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionTemplate;

class NotificationServiceTest {

    private final NotificationRepository repository = mock(NotificationRepository.class);
    private final UserRepository userRepository = mock(UserRepository.class);
    private final SseHub hub = mock(SseHub.class);
    private final TransactionTemplate transactions = mock(TransactionTemplate.class);
    private final NotificationService service = new NotificationService(repository, userRepository,
            mock(StockRepository.class), hub, transactions);

    @Test
    @SuppressWarnings("unchecked")
    void 저장한_알림을_연결_중인_회원에게만_SSE로_보낸다() {
        when(userRepository.findAllUserIds()).thenReturn(List.of(1L, 2L));
        when(transactions.execute(any())).thenAnswer(invocation ->
                ((TransactionCallback<Object>) invocation.getArgument(0)).doInTransaction(null));
        when(repository.saveAll(anyList())).thenAnswer(invocation -> {
            List<Notification> saved = invocation.getArgument(0);
            for (int i = 0; i < saved.size(); i++) {
                ReflectionTestUtils.setField(saved.get(i), "notificationId", 10L + i);
            }
            return saved;
        });
        when(hub.hasSubscribers("notifications:1")).thenReturn(true);

        service.onNewsPublished(new NewsPublishedEvent(7L, "금리 인하", "금리 변경", null));

        ArgumentCaptor<Object> payload = ArgumentCaptor.forClass(Object.class);
        verify(hub).send(eq("notifications:1"), payload.capture());
        verify(hub, never()).send(eq("notifications:2"), any());
        NotificationResponse sent = (NotificationResponse) payload.getValue();
        assertThat(sent.type()).isEqualTo(NotificationType.NEWS);
        assertThat(sent.title()).isEqualTo("새 뉴스 · 금리 변경");
        assertThat(sent.message()).isEqualTo("금리 인하");
        assertThat(sent.targetId()).isEqualTo(7L);
    }

    @Test
    void 알림을_만들다_실패해도_예외를_밖으로_던지지_않는다() {
        when(userRepository.findAllUserIds()).thenThrow(new IllegalStateException("db down"));

        service.onNewsPublished(new NewsPublishedEvent(7L, "금리 인하", "금리 변경", null));

        verify(hub, never()).send(any(), any());
    }

    @Test
    void 회원_주문만_알림_대상이다() {
        assertThat(NotificationService.userIdOf("USER#12")).isEqualTo(12L);
        assertThat(NotificationService.userIdOf("공격봇")).isNull();
        assertThat(NotificationService.userIdOf("USER#x")).isNull();
        assertThat(NotificationService.userIdOf(null)).isNull();
    }

    @Test
    void 너무_긴_제목과_내용은_자른다() {
        Notification notification = new Notification(1L, NotificationType.NEWS, "가".repeat(150), "나".repeat(400), 1L, null);

        assertThat(notification.getTitle()).hasSize(Notification.MAX_TITLE_LENGTH).endsWith("…");
        assertThat(notification.getMessage()).hasSize(Notification.MAX_MESSAGE_LENGTH).endsWith("…");
    }
}
