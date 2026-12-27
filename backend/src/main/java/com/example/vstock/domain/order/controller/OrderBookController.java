package com.example.vstock.domain.order.controller;

import com.example.vstock.domain.order.dto.OrderBookResponse;
import com.example.vstock.domain.order.service.OrderBookService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequiredArgsConstructor
public class OrderBookController {

    private final OrderBookService orderBookService;

    /** 호가창 스냅샷. 이후 변경은 {@code /stream}의 {@code orderbook:{stockId}} 토픽으로 같은 형태를 받는다. */
    @GetMapping("/stocks/{stockId}/orderbook")
    public OrderBookResponse findOrderBook(@PathVariable Long stockId) {
        return orderBookService.findOrderBook(stockId);
    }
}
