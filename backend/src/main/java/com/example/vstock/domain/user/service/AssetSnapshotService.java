package com.example.vstock.domain.user.service;

import com.example.vstock.domain.stock.service.LatestPriceStore;
import com.example.vstock.domain.user.dto.EquityHistoryResponse;
import com.example.vstock.domain.user.dto.FindEquityHistoryListResponse;
import com.example.vstock.domain.user.entity.User;
import com.example.vstock.domain.user.entity.UserAssetSnapshot;
import com.example.vstock.domain.user.repository.UserAssetSnapshotRepository;
import com.example.vstock.domain.user.repository.UserRepository;
import com.example.vstock.domain.userstock.entity.UserStock;
import com.example.vstock.domain.userstock.repository.UserStockRepository;
import java.time.Clock;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Service
@RequiredArgsConstructor
public class AssetSnapshotService {

    public static final int DEFAULT_DAYS = 30;
    public static final int MAX_DAYS = 365;

    private final UserRepository userRepository;
    private final UserStockRepository userStockRepository;
    private final UserAssetSnapshotRepository snapshotRepository;
    private final LatestPriceStore latestPriceStore;
    private final Clock clock;

    /**
     * 모든 회원의 그날 자산을 기록한다. 주식은 현재가(폐장 직후라 종가)로 평가한다.
     * 같은 날짜 기록이 있으면 덮어쓴다.
     *
     * @return 기록한 회원 수
     */
    @Transactional
    public int createDailySnapshots(LocalDate date) {
        Map<Long, Long> valuations = findStockValuations();
        Map<Long, UserAssetSnapshot> existing = snapshotRepository.findAllBySnapshotDate(date).stream()
                .collect(Collectors.toMap(snapshot -> snapshot.getUser().getUserId(), Function.identity()));
        int count = 0;
        for (User user : userRepository.findAll()) {
            long valuation = valuations.getOrDefault(user.getUserId(), 0L);
            UserAssetSnapshot snapshot = existing.get(user.getUserId());
            if (snapshot == null) {
                snapshotRepository.save(new UserAssetSnapshot(user, date, user.getBalance(), valuation,
                        user.getInvestment()));
            } else {
                snapshot.update(user.getBalance(), valuation, user.getInvestment());
            }
            count++;
        }
        return count;
    }

    /**
     * 회원 ID → 보유 주식 평가액. 현재가는 메모리의 최근 체결가, 없으면 DB 현재가다. 주식이 없는 회원은 빠진다.
     */
    @Transactional(readOnly = true)
    public Map<Long, Long> findStockValuations() {
        Map<Long, Long> valuations = new HashMap<>();
        for (UserStock holding : userStockRepository.findAllHoldings()) {
            Long stockId = holding.getStock().getStockId();
            long price = latestPriceStore.findPrice(stockId).orElse(holding.getStock().getCurrentPrice());
            valuations.merge(holding.getUser().getUserId(),
                    Math.multiplyExact(price, (long) holding.getQuantity()), Math::addExact);
        }
        return valuations;
    }

    /**
     * 최근 days일(오늘 포함) 동안의 기록.
     *
     * @param days null이면 {@value #DEFAULT_DAYS}, 1 이상 {@value #MAX_DAYS} 이하
     */
    @Transactional(readOnly = true)
    public FindEquityHistoryListResponse findEquityHistory(Long userId, Integer days) {
        int range = days == null ? DEFAULT_DAYS : days;
        if (range < 1 || range > MAX_DAYS) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "days는 1 이상 " + MAX_DAYS + " 이하여야 합니다.");
        }
        LocalDate from = LocalDate.now(clock).minusDays(range - 1L);
        return new FindEquityHistoryListResponse(snapshotRepository.findHistory(userId, from).stream()
                .map(EquityHistoryResponse::from)
                .toList());
    }
}
