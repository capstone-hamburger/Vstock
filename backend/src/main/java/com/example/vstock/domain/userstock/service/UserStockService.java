package com.example.vstock.domain.userstock.service;

import com.example.vstock.domain.order.entity.OrderStatus;
import com.example.vstock.domain.order.entity.OrderType;
import com.example.vstock.domain.order.repository.OrderRepository;
import com.example.vstock.domain.order.repository.ReservedQuantity;
import com.example.vstock.domain.stock.service.LatestPriceStore;
import com.example.vstock.domain.userstock.dto.FindUserStockListResponse;
import com.example.vstock.domain.userstock.dto.UserStockResponse;
import com.example.vstock.domain.userstock.entity.UserStock;
import com.example.vstock.domain.userstock.repository.UserStockRepository;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class UserStockService {

    private final UserStockRepository userStockRepository;
    private final OrderRepository orderRepository;
    private final LatestPriceStore latestPriceStore;

    /**
     * 회원의 보유 종목과 평가 손익. 현재가는 종목 조회 API와 같이 메모리의 최근 체결가를 우선한다.
     * 묶인 수량은 주문 접수 검사와 같은 기준(미체결 매도 주문의 남은 수량)이다.
     */
    @Transactional(readOnly = true)
    public FindUserStockListResponse findUserStocks(Long userId) {
        Map<Long, Long> reserved = orderRepository
                .sumRemainingQuantityByStock(userId, OrderType.SELL, OrderStatus.PENDING).stream()
                .collect(Collectors.toMap(ReservedQuantity::stockId, ReservedQuantity::quantity));
        List<UserStockResponse> stocks = userStockRepository.findAllHoldingsByUserId(userId).stream()
                .map(holding -> toResponse(holding, reserved.getOrDefault(holding.getStock().getStockId(), 0L)))
                .toList();
        return new FindUserStockListResponse(stocks);
    }

    private UserStockResponse toResponse(UserStock holding, long reservedQuantity) {
        Long stockId = holding.getStock().getStockId();
        long currentPrice = latestPriceStore.findPrice(stockId).orElse(holding.getStock().getCurrentPrice());
        int quantity = holding.getQuantity();
        int reserved = (int) Math.min(reservedQuantity, quantity);
        long purchaseAmount = Math.multiplyExact(holding.getPrice(), (long) quantity);
        long valuation = Math.multiplyExact(currentPrice, (long) quantity);
        long profit = valuation - purchaseAmount;
        return new UserStockResponse(stockId, holding.getStock().getName(), quantity, reserved, quantity - reserved,
                holding.getPrice(), currentPrice, purchaseAmount, valuation, profit, rate(profit, purchaseAmount));
    }

    /** {@code profit / base × 100}, 소수 둘째 자리 반올림. base가 0 이하면 0. */
    public static BigDecimal rate(long profit, long base) {
        if (base <= 0) {
            return BigDecimal.ZERO.setScale(2);
        }
        return BigDecimal.valueOf(profit).multiply(BigDecimal.valueOf(100))
                .divide(BigDecimal.valueOf(base), 2, RoundingMode.HALF_UP);
    }
}
