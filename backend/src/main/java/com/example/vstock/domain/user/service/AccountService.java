package com.example.vstock.domain.user.service;

import com.example.vstock.domain.order.entity.OrderStatus;
import com.example.vstock.domain.order.entity.OrderType;
import com.example.vstock.domain.order.repository.OrderRepository;
import com.example.vstock.domain.user.dto.AccountResponse;
import com.example.vstock.domain.user.entity.User;
import com.example.vstock.domain.user.repository.UserRepository;
import com.example.vstock.domain.userstock.dto.UserStockResponse;
import com.example.vstock.domain.userstock.service.UserStockService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Service
@RequiredArgsConstructor
public class AccountService {

    private final UserRepository userRepository;
    private final OrderRepository orderRepository;
    private final UserStockService userStockService;

    /** 현금·묶인 금액·주식 평가액·총자산·수익률. 묶인 금액은 주문 접수 검사와 같은 기준이다. */
    @Transactional(readOnly = true)
    public AccountResponse findAccount(Long userId) {
        User user = userRepository.findById(userId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "회원을 찾을 수 없습니다."));
        long reservedCash = orderRepository.sumReservedAmount(userId, OrderType.BUY, OrderStatus.PENDING);
        long stockValuation = userStockService.findUserStocks(userId).stocks().stream()
                .mapToLong(UserStockResponse::valuation)
                .reduce(0L, Math::addExact);
        long balance = user.getBalance();
        long totalAsset = Math.addExact(balance, stockValuation);
        long profit = totalAsset - user.getInvestment();
        return new AccountResponse(balance, reservedCash, balance - reservedCash, stockValuation, totalAsset,
                user.getInvestment(), profit, UserStockService.rate(profit, user.getInvestment()));
    }
}
