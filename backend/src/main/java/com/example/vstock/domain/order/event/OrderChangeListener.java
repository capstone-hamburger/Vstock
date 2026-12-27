package com.example.vstock.domain.order.event;

import com.example.vstock.domain.order.entity.Order;
import com.example.vstock.domain.order.service.OrderStreamPublisher;
import jakarta.persistence.PostPersist;
import jakarta.persistence.PostUpdate;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * 회원 주문이 저장·변경되면 커밋 뒤에 주문 알림 대상으로 표시한다.
 *
 * <p>주문 상태는 접수·취소·체결·거절·엔진 동기화 등 여러 곳에서 바뀌므로 엔티티에서 한 번에 잡는다.
 * 플러시 중에 불리므로 여기서는 조회하지 않고 ID만 넘긴다. 롤백된 변경은 알리지 않는다.
 * 벌크 업데이트(JPQL update)는 이 콜백을 거치지 않는다.
 *
 * <p>Hibernate가 Spring 빈 컨테이너로 만들어 생성자 주입을 받는다.
 */
public class OrderChangeListener {

    // JPA 슬라이스 테스트처럼 발행기가 없는 컨텍스트에서도 엔티티를 쓸 수 있게 있을 때만 쓴다
    private final ObjectProvider<OrderStreamPublisher> publisher;

    public OrderChangeListener(ObjectProvider<OrderStreamPublisher> publisher) {
        this.publisher = publisher;
    }

    @PostPersist
    @PostUpdate
    void onChange(Order order) {
        OrderStreamPublisher target = publisher.getIfAvailable();
        if (target == null || order.getUser() == null) {
            return; // 발행기 없음 또는 봇 주문
        }
        Long userId = order.getUser().getUserId();
        Long orderId = order.getOrderId();
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            target.markChanged(userId, orderId);
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                target.markChanged(userId, orderId);
            }
        });
    }
}
