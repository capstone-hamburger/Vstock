package com.example.vstock.domain.notification.service;

import com.example.vstock.domain.event.event.NewsPublishedEvent;
import com.example.vstock.domain.notification.dto.FindNotificationListResponse;
import com.example.vstock.domain.notification.dto.NotificationResponse;
import com.example.vstock.domain.notification.entity.Notification;
import com.example.vstock.domain.notification.entity.NotificationType;
import com.example.vstock.domain.notification.repository.NotificationRepository;
import com.example.vstock.domain.stock.entity.Stock;
import com.example.vstock.domain.stock.repository.StockRepository;
import com.example.vstock.domain.trade.event.TradeSettledEvent;
import com.example.vstock.domain.user.repository.UserRepository;
import com.example.vstock.global.sse.SseHub;
import com.example.vstock.global.sse.StreamTopic;
import java.text.NumberFormat;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 회원 알림. 뉴스가 공개되면 모든 회원에게, 내 주문이 체결되면 나에게 알림을 저장하고
 * SSE({@code notifications:{userId}})로 바로 보낸다. 회원이 목록을 읽으면 읽은 것까지 지운다.
 * 알림을 만들다 실패해도 뉴스 공개나 체결 정산에는 영향을 주지 않는다.
 */
@Slf4j
@Service
public class NotificationService {

    public static final int LIST_SIZE = 20;
    private static final String USER_PREFIX = "USER#";

    private final NotificationRepository notificationRepository;
    private final UserRepository userRepository;
    private final StockRepository stockRepository;
    private final SseHub hub;
    // 체결 알림은 체결 트랜잭션이 커밋된 뒤(AFTER_COMMIT)에 만든다. 이때 기본 전파(REQUIRED)로 저장하면 이미 끝난
    // 트랜잭션에 합류해 커밋되지 않으므로, 항상 새 트랜잭션으로 저장한다.
    private final TransactionTemplate transactions;

    public NotificationService(NotificationRepository notificationRepository, UserRepository userRepository,
                               StockRepository stockRepository, SseHub hub, PlatformTransactionManager transactionManager) {
        this.notificationRepository = notificationRepository;
        this.userRepository = userRepository;
        this.stockRepository = stockRepository;
        this.hub = hub;
        this.transactions = new TransactionTemplate(transactionManager);
        this.transactions.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    @Transactional(readOnly = true)
    public FindNotificationListResponse findNotifications(Long userId) {
        List<NotificationResponse> notifications = notificationRepository
                .findTop20ByUserIdOrderByNotificationIdDesc(userId).stream()
                .map(NotificationResponse::from)
                .toList();
        return new FindNotificationListResponse(notifications, notificationRepository.countByUserId(userId));
    }

    /** 읽은 알림(upTo 이하)을 지운다. upTo가 없으면 모두 지운다. */
    @Transactional
    public int deleteNotifications(Long userId, Long upTo) {
        return notificationRepository.deleteByUserIdUpTo(userId, upTo == null ? Long.MAX_VALUE : upTo);
    }

    @EventListener
    public void onNewsPublished(NewsPublishedEvent event) {
        try {
            String title = event.sectorLabel() == null
                    ? "새 뉴스 · " + event.categoryLabel()
                    : "새 뉴스 · " + event.categoryLabel() + " · " + event.sectorLabel();
            List<Long> userIds = userRepository.findAllUserIds();
            save(userIds.stream()
                    .map(userId -> new Notification(userId, NotificationType.NEWS, title, event.title(),
                            event.eventId(), null))
                    .toList());
        } catch (RuntimeException e) {
            log.error("뉴스 알림 생성 실패 eventId={}", event.eventId(), e);
        }
    }

    // 커밋된 체결만 알린다. 회원 주문 쪽만 알림을 만든다(봇끼리 체결은 건너뜀)
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onTradeSettled(TradeSettledEvent event) {
        try {
            Long buyer = userIdOf(event.buyerName());
            Long seller = userIdOf(event.sellerName());
            if (buyer == null && seller == null) {
                return;
            }
            String stockName = stockRepository.findById(event.stockId()).map(Stock::getName).orElse("주식");
            String message = NumberFormat.getIntegerInstance(Locale.KOREA).format(event.quantity()) + "주 · "
                    + NumberFormat.getIntegerInstance(Locale.KOREA).format(event.price()) + "원";
            List<Notification> notifications = new ArrayList<>();
            if (buyer != null) {
                notifications.add(new Notification(buyer, NotificationType.TRADE, stockName + " 매수 체결", message,
                        event.buyOrderId(), event.stockId()));
            }
            if (seller != null) {
                notifications.add(new Notification(seller, NotificationType.TRADE, stockName + " 매도 체결", message,
                        event.sellOrderId(), event.stockId()));
            }
            save(notifications);
        } catch (RuntimeException e) {
            log.error("체결 알림 생성 실패 tradeId={}", event.engineTradeId(), e);
        }
    }

    /** 새 트랜잭션에 저장하고, 커밋된 뒤 연결 중인 회원에게 보낸다. */
    private void save(List<Notification> notifications) {
        if (notifications.isEmpty()) {
            return;
        }
        List<Notification> saved = transactions.execute(status -> notificationRepository.saveAll(notifications));
        if (saved == null) {
            return;
        }
        for (Notification notification : saved) {
            String topic = StreamTopic.userNotifications(notification.getUserId());
            if (hub.hasSubscribers(topic)) {
                hub.send(topic, NotificationResponse.from(notification));
            }
        }
    }

    static Long userIdOf(String traderName) {
        if (traderName == null || !traderName.startsWith(USER_PREFIX)) {
            return null;
        }
        try {
            return Long.parseLong(traderName.substring(USER_PREFIX.length()));
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
