package com.example.vstock.domain.userstock.controller;

import com.example.vstock.domain.userstock.dto.FindUserStockListResponse;
import com.example.vstock.domain.userstock.service.UserStockService;
import com.example.vstock.global.security.CustomUserDetails;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequiredArgsConstructor
public class UserStockController {

    private final UserStockService userStockService;

    @GetMapping("/users/me/stocks")
    public FindUserStockListResponse findMyStocks(@AuthenticationPrincipal CustomUserDetails userDetails) {
        return userStockService.findUserStocks(userDetails.getUserId());
    }
}
