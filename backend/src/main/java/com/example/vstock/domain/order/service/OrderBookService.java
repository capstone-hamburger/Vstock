package com.example.vstock.domain.order.service;

import com.example.vstock.domain.order.dto.OrderBookLevel;
import com.example.vstock.domain.order.dto.OrderBookResponse;
import com.example.vstock.domain.order.entity.OrderStatus;
import com.example.vstock.domain.order.entity.OrderType;
import com.example.vstock.domain.order.repository.OrderRepository;
import com.example.vstock.domain.stock.repository.StockRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/**
 * 호가창 계산. 체결 엔진의 호가와 같은 기준(미체결 주문의 남은 수량을 가격별로 합산, 상위 5단계)이다.
 * 엔진 복구 때 엔진 호가를 DB 미체결 주문과 대조하므로, DB에서 계산해도 엔진과 같은 값이 된다.
 */
@Service
@RequiredArgsConstructor
public class OrderBookService {

    public static final int DEPTH = 5;

    private final OrderRepository orderRepository;
    private final StockRepository stockRepository;

    @Transactional(readOnly = true)
    public OrderBookResponse findOrderBook(Long stockId) {
        if (!stockRepository.existsById(stockId)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "존재하지 않는 종목입니다. stockId=" + stockId);
        }
        return calculate(stockId);
    }

    /** 종목 존재 여부를 확인하지 않고 계산한다. 구독 중인 종목을 주기적으로 다시 계산할 때 쓴다. */
    @Transactional(readOnly = true)
    public OrderBookResponse calculate(Long stockId) {
        PageRequest top = PageRequest.of(0, DEPTH);
        return new OrderBookResponse(stockId,
                orderRepository.findAskLevels(stockId, OrderType.SELL, OrderStatus.PENDING, top),
                orderRepository.findBidLevels(stockId, OrderType.BUY, OrderStatus.PENDING, top));
    }
}
