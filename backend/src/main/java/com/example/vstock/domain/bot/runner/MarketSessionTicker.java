package com.example.vstock.domain.bot.runner;

import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 1초마다 장 시각과 엔진 상태를 확인한다. 시드 데이터가 들어간 뒤(애플리케이션 준비 완료)부터 동작한다.
 * 실제 처리는 {@link MarketSession}의 전용 스레드에서 하므로 이 스케줄러 스레드는 막히지 않는다.
 *
 * <p>{@code vstock.bot.market-session.auto-run=false}이면 등록되지 않는다. 테스트는 꺼 두고 {@code tick()}을 직접 호출한다.
 */
@Component
@ConditionalOnProperty(prefix = "vstock.bot.market-session", name = "auto-run", havingValue = "true", matchIfMissing = true)
@RequiredArgsConstructor
public class MarketSessionTicker {

    private final MarketSession marketSession;
    private volatile boolean ready;

    @EventListener(ApplicationReadyEvent.class)
    public void onReady() {
        ready = true;
    }

    @Scheduled(fixedDelay = 1000)
    public void tick() {
        if (ready) {
            marketSession.requestTick();
        }
    }
}
