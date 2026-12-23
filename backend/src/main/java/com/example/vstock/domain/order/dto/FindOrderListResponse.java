package com.example.vstock.domain.order.dto;

import java.util.List;

public record FindOrderListResponse(List<OrderSummaryResponse> orders, Long nextCursor) { }
