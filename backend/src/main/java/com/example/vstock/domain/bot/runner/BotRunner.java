package com.example.vstock.domain.bot.runner;

import com.example.vstock.domain.bot.decision.BotDecision;
import com.example.vstock.domain.bot.decision.BotDecisionMaker;
import com.example.vstock.domain.bot.entity.BotHolding;
import com.example.vstock.domain.bot.entity.BotSide;
import com.example.vstock.domain.bot.repository.BotHoldingRepository;
import com.example.vstock.domain.bot.service.BotOrderService;
import com.example.vstock.domain.stock.entity.Stock;
import com.example.vstock.domain.stock.service.LatestPriceStore;
import jakarta.annotation.PreDestroy;
import java.util.List;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.random.RandomGenerator;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;

/**
 * 모든 봇을 스레드 1개짜리 스케줄러 하나로 돌린다. 봇마다 스레드를 만들지 않고, 각 봇의 다음 호출을
 * 평균 60/N초의 지수분포 간격(포아송 도착)으로 예약한다.
 *
 * <ul>
 *   <li>스케줄러는 개장 때 만들고({@link #start}) 폐장 때 종료한다({@link #stop}).</li>
 *   <li>종료 시 예약만 된 호출은 버리고, 실행 중인 호출은 끝까지 마친다. 10초 안에 끝나지 않으면 강제 종료한다.</li>
 *   <li>한 번의 호출이 실패해도 다음 호출은 계속 예약한다.</li>
 * </ul>
 *
 * <p>현재가는 메모리의 {@link LatestPriceStore}에서 읽고, 비어 있으면(재시작 직후) 개장 때 읽은
 * {@code stocks.current_price}를 쓴다. 기준가는 개장 때 읽은 값을 그날 계속 쓴다.
 */
@Slf4j
@Component
public class BotRunner {

    private static final String THREAD_NAME = "bot-runner";
    private static final long STOP_TIMEOUT_SECONDS = 10;

    private final LatestPriceStore latestPriceStore;
    private final BotHoldingRepository botHoldingRepository;
    private final BotDecisionMaker botDecisionMaker;
    private final BotOrderService botOrderService;
    private final OrderRateLimiter orderRateLimiter;
    private final RandomGenerator random;

    private ScheduledThreadPoolExecutor executor;
    private volatile boolean running;
    private Stock stock;

    public BotRunner(LatestPriceStore latestPriceStore, BotHoldingRepository botHoldingRepository,
                     BotDecisionMaker botDecisionMaker, BotOrderService botOrderService,
                     OrderRateLimiter orderRateLimiter, @Qualifier("botRandom") RandomGenerator random) {
        this.latestPriceStore = latestPriceStore;
        this.botHoldingRepository = botHoldingRepository;
        this.botDecisionMaker = botDecisionMaker;
        this.botOrderService = botOrderService;
        this.orderRateLimiter = orderRateLimiter;
        this.random = random;
    }

    /**
     * @param stock 봇이 거래할 종목. 기준가와 DB 현재가를 이 시점 값으로 쓴다
     * @param bots  오늘 돌릴 봇 (쉬는 봇은 빠져 있다)
     */
    public synchronized void start(Stock stock, List<RunningBot> bots) {
        if (running) {
            throw new IllegalStateException("봇이 이미 실행 중입니다.");
        }
        this.stock = stock;
        this.executor = new ScheduledThreadPoolExecutor(1, runnable -> {
            Thread thread = new Thread(runnable, THREAD_NAME);
            thread.setDaemon(true);
            return thread;
        });
        // 종료 시 아직 예약만 된 호출은 버리고, 실행 중인 호출은 끝까지 마친다
        executor.setExecuteExistingDelayedTasksAfterShutdownPolicy(false);
        running = true;
        // 첫 호출 예약도 봇 스레드에서 해서 난수를 한 스레드에서만 쓴다
        executor.execute(() -> bots.forEach(this::scheduleNext));
        log.info("봇 {}개 실행 시작 stockId={} 기준가={}", bots.size(), stock.getStockId(), stock.getBasePrice());
    }

    @PreDestroy
    public synchronized void stop() {
        if (!running) {
            return;
        }
        running = false;
        executor.shutdown();
        try {
            if (!executor.awaitTermination(STOP_TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                log.warn("봇 실행이 {}초 안에 끝나지 않아 강제 종료합니다.", STOP_TIMEOUT_SECONDS);
                executor.shutdownNow();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            executor.shutdownNow();
        }
        log.info("봇 실행 중지");
    }

    public boolean isRunning() {
        return running;
    }

    private void scheduleNext(RunningBot bot) {
        if (!running) {
            return;
        }
        // 지수분포 간격: 평균 60/N초
        double meanIntervalMillis = 60_000 / bot.parameter().ratePerMinute();
        long delayMillis = Math.round(random.nextExponential() * meanIntervalMillis);
        try {
            executor.schedule(() -> runOnce(bot), delayMillis, TimeUnit.MILLISECONDS);
        } catch (RejectedExecutionException e) {
            // 종료된 스케줄러에는 더 예약하지 않는다
        }
    }

    // 한 번의 호출이 실패해도 다음 호출은 계속 예약한다
    private void runOnce(RunningBot bot) {
        try {
            if (running) {
                decideAndOrder(bot);
            }
        } catch (RuntimeException e) {
            log.error("봇 호출 처리 실패 bot={}", bot.name(), e);
        } finally {
            scheduleNext(bot);
        }
    }

    private void decideAndOrder(RunningBot bot) {
        long currentPrice = latestPriceStore.findPrice(stock.getStockId()).orElse(stock.getCurrentPrice());
        int available = bot.side() == BotSide.SELLER
                ? botHoldingRepository.findByPersonaAndStock(bot.persona(), stock)
                        .map(BotHolding::findAvailableQuantity).orElse(0)
                : 0;

        BotDecision decision = botDecisionMaker.decide(bot.parameter(), bot.side(), currentPrice,
                stock.getBasePrice(), available, bot.priceBand());
        if (!decision.isOrder()) {
            return;
        }
        if (!orderRateLimiter.tryAcquire()) {
            log.debug("주문 속도 제한으로 봇 주문을 건너뜀 bot={}", bot.name());
            return;
        }
        botOrderService.createOrder(bot.bot(), stock, decision);
    }
}
