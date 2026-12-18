package com.example.vstock.domain.order.dto;

import java.util.List;

public record FindTradeListResponse(Long orderId, List<TradeResponse> trades) { }
