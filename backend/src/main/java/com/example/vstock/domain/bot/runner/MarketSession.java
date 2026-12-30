package com.example.vstock.domain.bot.runner;

import com.example.vstock.domain.bot.decision.DecisionParameter;
import com.example.vstock.domain.bot.entity.Bot;
import com.example.vstock.domain.bot.entity.BotSide;
import com.example.vstock.domain.bot.entity.Persona;
import com.example.vstock.domain.bot.repository.BotRepository;
import com.example.vstock.domain.bot.service.BotOrderService;
import com.example.vstock.domain.order.service.UserOrderExpiryService;
import com.example.vstock.domain.bot.service.BotParameterService;
import com.example.vstock.domain.market.service.MarketHours;
import com.example.vstock.domain.market.service.MarketHoursService;
import com.example.vstock.domain.stock.entity.Stock;
import com.example.vstock.domain.stock.repository.StockRepository;
import com.example.vstock.domain.stock.service.LatestPriceStore;
import com.example.vstock.global.common.MarketRules;
import com.example.vstock.global.config.BotProperties;
import com.example.vstock.infra.engine.EngineGateway;
import com.example.vstock.infra.marketlog.MarketLogRecorder;
import jakarta.annotation.PreDestroy;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import com.example.vstock.domain.bot.event.MarketClosedEvent;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 장 운영. {@link #tick()}이 현재 시각과 엔진 연결 상태를 보고 개장·폐장하고 봇을 켜고 끈다.
 * 주말 구분 없이 매일 장이 열린다. 장 시간은 {@link MarketHoursService}에서 읽어, 연장을 켜고 끄면 재시작 없이 반영된다.
 *
 * <pre>
 * 개장 (장 시간이 됐는데 아직 개장 전)
 *   ② 봇 파라미터 받기 → 검증 → bot_parameters 저장
 *   엔진이 준비됐으면: ① 봇 미체결 주문 정리(재시작 대비) → ③ 봇 시작
 *   엔진이 준비되지 않았으면 봇은 대기하고, 준비되는 대로 ①·③을 한다
 * 장중
 *   뉴스가 공개되면 봇 파라미터를 지금 공개된 뉴스로 다시 정하고 봇 주문을 정리한 뒤 새 값으로 다시 시작한다
 *   ({@link #requestParameterRefresh}). 마감 처리(회원 주문 취소·기준가·적정가)는 하지 않는다
 *   엔진 연결이 끊기면 봇만 중지한다 (끊긴 동안에는 엔진에 취소를 보낼 수 없다)
 *   엔진이 다시 준비되면 봇 주문을 엔진을 거쳐 전부 취소하고 봇을 다시 시작한다
 *   봇이 거래할 수 없는 가격에 묶이면 현재가를 되돌리고 봇을 다시 시작한다 ({@link MarketPriceRecovery})
 * 폐장 (장 시간이 지났는데 개장 상태)
 *   ① 봇 중지 → ② 봇 미체결 주문 취소(엔진 미연결이면 다음 개장 때 정리) → ③ 종가 → 다음 날 기준가
 *   ④ 일별 요약 CSV → ⑤ {@link MarketClosedEvent} 발행 (회원 일별 자산 기록)
 * </pre>
 *
 * <p>장중에는 시장 검증 로그(CSV)를 분 단위로 남긴다({@link MarketLogRecorder}).
 *
 * <p>미체결 주문 정리·취소는 봇 주문만 대상이다. 회원 주문은 건드리지 않는다.
 *
 * <p><b>스레드</b>: 취소 결과를 엔진에서 최대 stale-timeout만큼 기다리므로, 1초 확인({@link MarketSessionTicker})은
 * {@link #requestTick()}으로 전용 스레드에 넘긴다. 캔들 flush·엔진 재연결 등 다른 작업과 공유하는 {@code @Scheduled}
 * 스레드를 막지 않기 위해서다. 테스트는 {@link #tick()}을 직접 호출한다.
 *
 * <p>개장 상태는 메모리에만 있다. 장중에 서버를 재시작하면 첫 확인에서 다시 개장한다.
 */
@Slf4j
@Component
public class MarketSession {

    private final Clock clock;
    private final MarketRules marketRules;
    private final MarketHoursService marketHoursService;
    private final BotProperties botProperties;
    private final StockRepository stockRepository;
    private final BotRepository botRepository;
    private final BotParameterService botParameterService;
    private final BotOrderService botOrderService;
    private final UserOrderExpiryService userOrderExpiryService;
    private final BotRunner botRunner;
    private final EngineGateway gateway;
    private final LatestPriceStore latestPriceStore;
    private final MarketPriceRecovery marketPriceRecovery;
    private final MarketLogRecorder marketLogRecorder;
    private final TransactionTemplate transactionTemplate;
    private final ApplicationEventPublisher events;

    private final ExecutorService worker = Executors.newSingleThreadExecutor(
            Thread.ofPlatform().name("market-session").daemon(true).factory());
    private final AtomicBoolean tickQueued = new AtomicBoolean();
    private final AtomicBoolean refreshQueued = new AtomicBoolean();
    /** 뉴스가 한꺼번에 공개되면(같은 분 여러 건) 이벤트가 연달아 오므로, 잠깐 모았다가 한 번만 다시 정한다. */
    static final long REFRESH_GATHER_MILLIS = 1_000L;

    private boolean open;
    private Stock stock;
    private List<RunningBot> todayBots = List.of();
    // 엔진 대기 경고를 상태가 바뀔 때만 한 번 남기기 위한 표시
    private boolean waitingForEngine;
    private Instant botsStartedAt = Instant.EPOCH;

    public MarketSession(Clock clock, MarketRules marketRules, MarketHoursService marketHoursService,
                         BotProperties botProperties,
                         StockRepository stockRepository, BotRepository botRepository,
                         BotParameterService botParameterService, BotOrderService botOrderService,
                         UserOrderExpiryService userOrderExpiryService,
                         BotRunner botRunner, EngineGateway gateway, LatestPriceStore latestPriceStore,
                         MarketPriceRecovery marketPriceRecovery, MarketLogRecorder marketLogRecorder,
                         PlatformTransactionManager transactionManager,
                         ApplicationEventPublisher events) {
        this.clock = clock;
        this.marketRules = marketRules;
        this.marketHoursService = marketHoursService;
        this.botProperties = botProperties;
        this.stockRepository = stockRepository;
        this.botRepository = botRepository;
        this.botParameterService = botParameterService;
        this.botOrderService = botOrderService;
        this.userOrderExpiryService = userOrderExpiryService;
        this.botRunner = botRunner;
        this.gateway = gateway;
        this.latestPriceStore = latestPriceStore;
        this.marketPriceRecovery = marketPriceRecovery;
        this.marketLogRecorder = marketLogRecorder;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
        this.events = events;
    }

    /** 전용 스레드에 확인을 넘긴다. 앞선 확인이 아직 끝나지 않았으면 이번 확인은 건너뛴다. */
    public void requestTick() {
        if (!tickQueued.compareAndSet(false, true)) {
            return;
        }
        worker.execute(() -> {
            try {
                tick();
            } catch (RuntimeException e) {
                log.error("장 운영 처리 실패", e);
            } finally {
                tickQueued.set(false);
            }
        });
    }

    /**
     * 장중 봇 파라미터 재계산을 전용 스레드에 넘긴다(LLM 호출을 기다리므로). 같은 분에 뉴스가 여러 건 공개돼
     * 여러 번 요청해도, 첫 요청 뒤 {@link #REFRESH_GATHER_MILLIS} 안에 온 요청은 한 번으로 합친다.
     */
    public void requestParameterRefresh(String reason) {
        if (!refreshQueued.compareAndSet(false, true)) {
            return;
        }
        worker.execute(() -> {
            try {
                Thread.sleep(REFRESH_GATHER_MILLIS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                refreshQueued.set(false);
                return;
            }
            refreshQueued.set(false);
            try {
                refreshParameters(reason);
            } catch (RuntimeException e) {
                log.error("장중 봇 파라미터 재계산 실패 reason={}", reason, e);
            }
        });
    }

    /**
     * 장중에 봇 파라미터를 다시 정한다. 개장 때와 같은 절차(② 받기·검증·저장)로 지금 공개된 뉴스를 반영하고,
     * 봇이 돌고 있으면 멈춰 봇 주문을 정리한 뒤 새 값으로 다시 시작한다. 장이 닫혀 있으면 아무것도 하지 않는다.
     *
     * @return 다시 정했으면 true
     */
    public synchronized boolean refreshParameters(String reason) {
        if (!open) {
            return false;
        }
        LocalDate today = LocalDate.now(clock);
        MarketHours hours = marketHoursService.findMarketHours();
        stock = stockRepository.findById(stock.getStockId()).orElse(stock);
        botParameterService.prepareTodayParameters(stock);
        Map<Long, DecisionParameter> parameters = botParameterService.applyTodayParameters(
                stock, LocalDateTime.now(clock), today.atTime(hours.closeTime()));
        todayBots = runningBots(parameters);
        log.info("장중 봇 파라미터 재계산: {} stockId={} 봇 {}개", reason, stock.getStockId(), todayBots.size());
        if (botRunner.isRunning()) {
            botRunner.stop();
            syncBotsWithEngine();
        }
        return true;
    }

    /** 현재 시각과 엔진 상태에 맞게 개장·폐장하거나 봇을 켜고 끈다. */
    public synchronized void tick() {
        LocalDateTime now = LocalDateTime.now(clock);
        MarketHours hours = marketHoursService.findMarketHours();
        boolean marketHours = hours.isOpen(now.toLocalTime());
        if (marketHours && !open) {
            open(now, hours);
        } else if (!marketHours && open) {
            close();
        } else if (open) {
            // 분이 바뀌었으면 지난 분의 시장 검증 로그를 쓴다
            marketLogRecorder.onTick(now);
            syncBotsWithEngine();
            recoverStalledPrice();
        }
    }

    public synchronized boolean isOpen() {
        return open;
    }

    private void open(LocalDateTime now, MarketHours hours) {
        LocalDate today = now.toLocalDate();
        Optional<Stock> first = stockRepository.findAll().stream().min(Comparator.comparing(Stock::getStockId));
        if (first.isEmpty()) {
            log.warn("종목이 없어 개장하지 않습니다.");
            return;
        }
        stock = first.get();

        // ② 오늘의 봇 파라미터
        botParameterService.prepareTodayParameters(stock);
        Map<Long, DecisionParameter> parameters = botParameterService.applyTodayParameters(
                stock, today.atTime(hours.openTime()), today.atTime(hours.closeTime()));
        todayBots = runningBots(parameters);
        marketLogRecorder.startDay(now, stock.getBasePrice(), parametersByPersona(parameters));
        open = true;
        waitingForEngine = false;
        log.info("개장: {} stockId={} 기준가={} 봇 {}개", today, stock.getStockId(), stock.getBasePrice(), todayBots.size());

        // ①·③ 엔진이 준비돼 있으면 바로, 아니면 준비되는 대로
        syncBotsWithEngine();
    }

    private void syncBotsWithEngine() {
        boolean ready = gateway.isReady(stock.getStockId());
        if (botRunner.isRunning()) {
            if (!ready) {
                botRunner.stop();
                waitingForEngine = true;
                log.warn("엔진 연결이 끊겨 봇을 중지합니다. 다시 연결되면 봇 주문을 정리하고 재시작합니다. stockId={}",
                        stock.getStockId());
            }
            return;
        }
        if (!ready) {
            if (!waitingForEngine) {
                waitingForEngine = true;
                log.warn("엔진이 연결되지 않아 봇을 실행하지 않습니다. stockId={}", stock.getStockId());
            }
            return;
        }
        // 남은 봇 주문(재시작·연결 끊김 전에 걸린 주문)을 엔진을 거쳐 정리한 뒤 시작한다
        int canceled = botOrderService.cancelAllOrders(stock.getStockId());
        if (canceled > 0) {
            log.warn("봇 시작 전 남아 있던 봇 미체결 주문 {}건을 취소했습니다.", canceled);
        }
        // 그날 가격제한폭 밖의 회원 주문은 봇 주문과 만나 범위 밖 가격에 체결될 수 있어 먼저 취소한다(폐장 취소를 못 한 경우)
        int expired = userOrderExpiryService.cancelOrdersOutsidePriceLimit(stock.getStockId(), stock.getBasePrice());
        if (expired > 0) {
            log.warn("봇 시작 전 가격제한폭 밖의 회원 미체결 주문 {}건을 취소했습니다.", expired);
        }
        waitingForEngine = false;
        botRunner.start(stock, todayBots);
        botsStartedAt = clock.instant();
    }

    // 봇이 거래할 수 없는 가격에 묶였으면 가격을 되돌리고 봇 주문을 정리한 뒤 다시 시작한다
    private void recoverStalledPrice() {
        Long stockId = stock.getStockId();
        Instant now = clock.instant();
        if (!botRunner.isRunning() || !marketPriceRecovery.isStalled(stockId, botsStartedAt, now)) {
            return;
        }
        long currentPrice = latestPriceStore.findPrice(stockId).orElse(stock.getCurrentPrice());
        long basePrice = stock.getBasePrice();
        Optional<Long> recovery = marketPriceRecovery.findRecoveryPrice(todayBots, currentPrice, basePrice);
        if (recovery.isEmpty()) {
            return;
        }
        long price = recovery.get();
        log.warn("체결 없이 봇이 거래할 수 없는 가격에 묶여 현재가를 되돌립니다. stockId={} {}원 → {}원 (기준가 {}원)",
                stockId, currentPrice, price, basePrice);
        botRunner.stop();
        if (!marketRules.isWithinPriceLimit(price, basePrice)) {
            stock = transactionTemplate.execute(status -> {
                Stock managed = stockRepository.findById(stockId)
                        .orElseThrow(() -> new IllegalStateException("종목이 없습니다. stockId=" + stockId));
                managed.updateBasePrice(price);
                return managed;
            });
            log.warn("되돌린 가격이 가격제한폭 밖이라 기준가도 {}원으로 바꿉니다. stockId={}", price, stockId);
        }
        marketPriceRecovery.updatePrice(stockId, price, now);
        syncBotsWithEngine();
    }

    private void close() {
        Long stockId = stock.getStockId();
        // ① 봇 중지
        botRunner.stop();

        // ② 봇·회원 미체결 주문 취소. 회원 주문도 그날만 유효하다(실제 증시의 일반 주문과 같다)
        if (gateway.isReady(stockId)) {
            botOrderService.cancelAllOrders(stockId);
            userOrderExpiryService.cancelAllOrders(stockId);
        } else {
            log.warn("폐장: 엔진이 연결되지 않아 미체결 주문을 취소하지 못했습니다. 봇 주문과 가격제한폭 밖의 회원 주문은 다음 개장 때 정리합니다.");
        }

        // ③ 종가 → 다음 날 기준가. 종가가 그날 가격제한폭 밖이면(규칙을 벗어난 체결) 범위 끝으로 맞춰 다음 날로 번지지 않게 한다
        Optional<Long> lastTradePrice = latestPriceStore.findPrice(stockId);
        long[] closeAndNextBase = transactionTemplate.execute(status -> {
            Stock managed = stockRepository.findById(stockId)
                    .orElseThrow(() -> new IllegalStateException("종목이 없습니다. stockId=" + stockId));
            long price = lastTradePrice.orElse(managed.getCurrentPrice());
            long basePrice = managed.getBasePrice();
            long nextBase = Math.clamp(price, marketRules.lowerLimit(basePrice), marketRules.upperLimit(basePrice));
            if (nextBase != price) {
                log.warn("폐장: 종가 {}원이 가격제한폭({}~{}원) 밖이라 다음 날 기준가를 {}원으로 맞춥니다. stockId={}", price,
                        marketRules.lowerLimit(basePrice), marketRules.upperLimit(basePrice), nextBase, stockId);
            }
            managed.updateBasePrice(nextBase);
            return new long[] {price, nextBase};
        });
        long closePrice = closeAndNextBase[0];
        long nextBasePrice = closeAndNextBase[1];
        // ④ 일별 요약
        marketLogRecorder.endDay(LocalDateTime.now(clock), closePrice);
        open = false;
        waitingForEngine = false;
        todayBots = List.of();
        log.info("폐장: stockId={} 종가={} → 다음 날 기준가 {}", stockId, closePrice, nextBasePrice);
        // ⑤ 폐장 후속 작업(회원 일별 자산 기록 등). 장 상태를 모두 정리한 뒤에 알린다
        events.publishEvent(new MarketClosedEvent(LocalDateTime.now(clock).toLocalDate(), stockId, closePrice));
    }

    private List<RunningBot> runningBots(Map<Long, DecisionParameter> parameters) {
        return botRepository.findAllById(parameters.keySet()).stream()
                .sorted(Comparator.comparing(Bot::getBotId))
                .map(bot -> new RunningBot(bot, parameters.get(bot.getBotId()),
                        botProperties.orderPriceBand(bot.getPersona())))
                .toList();
    }

    private Map<Persona, Map<BotSide, DecisionParameter>> parametersByPersona(Map<Long, DecisionParameter> parameters) {
        Map<Persona, Map<BotSide, DecisionParameter>> byPersona = new EnumMap<>(Persona.class);
        for (RunningBot bot : todayBots) {
            byPersona.computeIfAbsent(bot.persona(), persona -> new EnumMap<>(BotSide.class))
                    .put(bot.side(), parameters.get(bot.bot().getBotId()));
        }
        return byPersona;
    }

    @PreDestroy
    void shutdown() {
        worker.shutdownNow();
    }
}
