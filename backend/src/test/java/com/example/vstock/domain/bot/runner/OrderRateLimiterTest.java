package com.example.vstock.domain.bot.runner;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

class OrderRateLimiterTest {

    private static final long MILLI = 1_000_000L;

    private final AtomicLong now = new AtomicLong(0);
    private final OrderRateLimiter limiter = new OrderRateLimiter(5, now::get);

    @Test
    void 일초_안에_한도까지만_통과한다() {
        for (int i = 0; i < 5; i++) {
            now.set(i * 100 * MILLI);
            assertThat(limiter.tryAcquire()).isTrue();
        }
        now.set(999 * MILLI);
        assertThat(limiter.tryAcquire()).isFalse();
    }

    @Test
    void 가장_오래된_통과가_일초_지나면_한_건이_풀린다() {
        for (int i = 0; i < 5; i++) {
            now.set(i * 100 * MILLI);
            limiter.tryAcquire();
        }

        // 첫 통과(0ms)로부터 정확히 1초
        now.set(1_000 * MILLI);
        assertThat(limiter.tryAcquire()).isTrue();
        assertThat(limiter.tryAcquire()).isFalse();

        // 두 번째 통과(100ms)로부터 1초
        now.set(1_100 * MILLI);
        assertThat(limiter.tryAcquire()).isTrue();
    }

    @Test
    void 건너뛴_주문은_한도를_차지하지_않는다() {
        for (int i = 0; i < 5; i++) {
            limiter.tryAcquire();
        }
        for (int i = 0; i < 10; i++) {
            assertThat(limiter.tryAcquire()).isFalse();
        }

        now.set(1_000 * MILLI);
        for (int i = 0; i < 5; i++) {
            assertThat(limiter.tryAcquire()).isTrue();
        }
        assertThat(limiter.tryAcquire()).isFalse();
    }

    @Test
    void 한도는_0보다_커야_한다() {
        assertThatThrownBy(() -> new OrderRateLimiter(0, now::get)).isInstanceOf(IllegalArgumentException.class);
    }
}
