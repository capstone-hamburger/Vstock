package com.example.vstock.domain.market.controller;

import com.example.vstock.domain.market.dto.MarketHoursResponse;
import com.example.vstock.domain.market.dto.UpdateMarketHoursRequest;
import com.example.vstock.domain.market.service.MarketHoursService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * 운영 nginx가 정해진 경로만 백엔드로 넘기므로, 이미 넘기고 있는 {@code /stocks} 아래에 둔다.
 */
@RestController
@RequiredArgsConstructor
public class MarketHoursController {

    private final MarketHoursService marketHoursService;

    @GetMapping("/stocks/market-hours")
    public MarketHoursResponse findMarketHours() {
        return MarketHoursResponse.from(marketHoursService.findMarketHours());
    }

    /** 장 시간 연장을 켜거나 끈다. 로그인한 회원만 호출할 수 있고, 1초 안에 장 운영에 반영된다. */
    @PutMapping("/stocks/market-hours")
    public MarketHoursResponse updateMarketHours(@Valid @RequestBody UpdateMarketHoursRequest request) {
        return MarketHoursResponse.from(marketHoursService.updateMarketHours(request.extended()));
    }
}
