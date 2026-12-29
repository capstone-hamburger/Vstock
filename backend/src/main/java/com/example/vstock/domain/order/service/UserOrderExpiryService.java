package com.example.vstock.domain.order.service;

import com.example.vstock.domain.order.repository.CancelableUserOrder;
import com.example.vstock.domain.order.repository.OrderRepository;
import com.example.vstock.global.common.MarketRules;
import com.example.vstock.infra.engine.EngineProperties;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Predicate;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

/**
 * 회원 미체결 주문의 유효 기간. 실제 증시의 일반 주문처럼 그날만 유효하다.
 *
 * <ul>
 *   <li>폐장 때 남은 수량을 모두 취소해 예약금·예약 수량을 돌려준다.</li>
 *   <li>봇을 시작하기 전에 그날 가격제한폭 밖의 주문을 취소한다. 서버가 폐장 시각에 꺼져 있었거나 엔진이 끊겨
 *       폐장 취소가 못 돈 경우의 안전장치다. 전날 가격 범위로 걸린 주문이 그대로 남으면 봇 주문과 만나 그날 범위 밖
 *       가격에 체결될 수 있다(12/28 20,000원 체결과 같은 구조).</li>
 * </ul>
 *
 * 취소는 회원이 직접 취소할 때와 같은 경로(DB 단계 뒤 엔진 취소)로 보낸다. 폐장 뒤에 넣은 주문은 다음 날 기준가로
 * 검사를 통과한 주문이라 다음 날까지 유효하다.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class UserOrderExpiryService {

    private final OrderRepository orderRepository;
    private final OrderEngineService orderEngineService;
    private final MarketRules marketRules;
    private final EngineProperties engineProperties;

    /** 폐장: 회원 미체결 주문을 모두 취소한다. @return 취소를 보낸 주문 수 */
    public int cancelAllOrders(Long stockId) {
        return cancel(stockId, order -> true, "폐장");
    }

    /** 봇 시작 전: 오늘 기준가의 가격제한폭 밖에 있는 회원 미체결 주문을 취소한다. @return 취소를 보낸 주문 수 */
    public int cancelOrdersOutsidePriceLimit(Long stockId, long basePrice) {
        return cancel(stockId, order -> order.price() != null
                && !marketRules.isWithinPriceLimit(order.price(), basePrice), "가격제한폭 밖");
    }

    private int cancel(Long stockId, Predicate<CancelableUserOrder> target, String reason) {
        List<CancelableUserOrder> orders = orderRepository.findCancelableUserOrders(stockId).stream()
                .filter(target).toList();
        if (orders.isEmpty()) {
            return 0;
        }
        List<CompletableFuture<Void>> cancellations = new ArrayList<>();
        for (CancelableUserOrder order : orders) {
            try {
                cancellations.add(orderEngineService.updateOrderCancellation(order.userId(), order.orderId()));
            } catch (RuntimeException e) {
                // 회원이 방금 직접 취소했거나 체결로 끝난 주문이면 건너뛴다
                log.warn("회원 주문 자동 취소 요청 실패 orderId={}: {}", order.orderId(), e.getMessage());
            }
        }
        await(CompletableFuture.allOf(cancellations.toArray(CompletableFuture[]::new)), stockId);
        log.info("회원 미체결 주문 자동 취소({}) stockId={} 요청 {}건 / 대상 {}건", reason, stockId, cancellations.size(),
                orders.size());
        return cancellations.size();
    }

    private void await(CompletableFuture<Void> all, Long stockId) {
        try {
            all.get(engineProperties.staleTimeout().toMillis(), TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (ExecutionException | TimeoutException e) {
            log.warn("회원 주문 자동 취소 결과를 모두 확인하지 못했습니다. stockId={}: {}", stockId, e.toString());
        }
    }
}
