package com.example.vstock.domain.bot.runner;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.function.LongSupplier;

/**
 * 전체 봇 합산 주문 속도 제한. 최근 1초 동안 통과한 주문이 한도에 차면 이후 주문은 건너뛴다.
 *
 * <p>{@link java.time.Clock}이 아니라 실제 경과 시간({@code System.nanoTime})으로 잰다. 테스트에서 Clock을 고정하면
 * 1초가 지나지 않아 제한이 풀리지 않기 때문이다. 단위 테스트는 가짜 {@link LongSupplier}를 넣는다.
 */
public class OrderRateLimiter {

    private static final long WINDOW_NANOS = 1_000_000_000L;

    private final int limitPerSecond;
    private final LongSupplier nanoTime;
    // 최근 1초 안에 통과한 주문의 시각 (오래된 순)
    private final Deque<Long> passedAt = new ArrayDeque<>();

    public OrderRateLimiter(int limitPerSecond, LongSupplier nanoTime) {
        if (limitPerSecond <= 0) {
            throw new IllegalArgumentException("초당 주문 한도는 0보다 커야 합니다. limit=" + limitPerSecond);
        }
        this.limitPerSecond = limitPerSecond;
        this.nanoTime = nanoTime;
    }

    /** 통과하면 true를 돌려주고 이번 주문을 기록한다. 한도에 찼으면 false. */
    public synchronized boolean tryAcquire() {
        long now = nanoTime.getAsLong();
        while (!passedAt.isEmpty() && now - passedAt.peekFirst() >= WINDOW_NANOS) {
            passedAt.pollFirst();
        }
        if (passedAt.size() >= limitPerSecond) {
            return false;
        }
        passedAt.addLast(now);
        return true;
    }
}
