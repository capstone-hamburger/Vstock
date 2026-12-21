package com.example.vstock.domain.bot.service;

import com.example.vstock.domain.bot.entity.BotHolding;
import com.example.vstock.domain.bot.repository.BotHoldingRepository;
import com.example.vstock.domain.order.entity.Order;
import com.example.vstock.domain.order.entity.OrderType;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 봇 주문의 상태 변화를 페르소나별 보유 풀({@link BotHolding})에 반영한다.
 *
 * <p>회원은 예약 수량을 미체결 주문 합으로 계산하지만, 봇은 {@code reserved_quantity}에 저장하므로 주문 상태가
 * 바뀌는 곳(체결·취소 확정·거절·미전송)에서 이 클래스를 호출해야 한다. 모두 호출한 쪽의 트랜잭션 안에서 실행되고,
 * 회원 주문이 들어오면 아무것도 하지 않는다. 예약은 매도 주문만 잡는다.
 *
 * <p>잠금 순서: 호출한 쪽이 주문을 잠근 뒤 보유 행을 잠근다. 봇 주문 접수는 보유 행만 잠그고 새 주문을 넣으므로
 * 기존 주문 잠금과 엇갈리지 않는다.
 */
@Service
@RequiredArgsConstructor
@Transactional(propagation = Propagation.MANDATORY)
public class BotHoldingService {

    private final BotHoldingRepository botHoldingRepository;

    /** 매수 체결: 보유 수량을 늘린다. */
    public void applyBuyFill(Order buy, int quantity) {
        if (buy.isUserOrder()) {
            return;
        }
        lock(buy).increase(quantity);
    }

    /**
     * 매도 체결: 예약과 보유를 함께 줄인다.
     *
     * @param reserved 체결 전 주문이 아직 PENDING이라 예약이 남아 있었는지. 취소가 확정된 뒤 늦게 반영되는 체결이면
     *                 false이고, 이때는 보유 수량만 줄인다
     */
    public void applySellFill(Order sell, int quantity, boolean reserved) {
        if (sell.isUserOrder()) {
            return;
        }
        BotHolding holding = lock(sell);
        if (reserved) {
            holding.decrease(quantity);
        } else {
            holding.decreaseUnreserved(quantity);
        }
    }

    /** 매도 주문이 취소·거절돼 남은 수량의 예약을 푼다. 매수 주문이면 아무것도 하지 않는다. */
    public void releaseReservation(Order order, int quantity) {
        if (order.isUserOrder() || order.getType() != OrderType.SELL || quantity <= 0) {
            return;
        }
        lock(order).release(quantity);
    }

    private BotHolding lock(Order order) {
        return botHoldingRepository.findForUpdateByPersonaAndStock(order.getBot().getPersona(), order.getStock())
                .orElseThrow(() -> new IllegalStateException("봇 보유 행이 없습니다. persona="
                        + order.getBot().getPersona() + ", orderId=" + order.getOrderId()));
    }
}
