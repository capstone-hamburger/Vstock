package com.example.vstock.domain.event.scheduler;

import com.example.vstock.domain.event.service.EventScheduleService;
import java.time.Clock;
import java.time.LocalDateTime;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 연 1회 사건 일정 생성. {@code vstock.event.scheduler.auto-run=true}일 때만 스스로 돈다.
 * 연중에 처음 켜졌을 때도 일정이 있도록 기동 직후 한 번 확인한다(이미 있으면 만들지 않는다).
 * {@link #run()}으로 직접 실행할 수 있다.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class AnnualEventScheduler {

    private final EventScheduleService eventScheduleService;
    private final Clock clock;

    @Value("${vstock.event.scheduler.auto-run:false}")
    private boolean autoRun;

    @Scheduled(cron = "${vstock.event.scheduler.annual-cron:0 30 8 1 1 *}", zone = "Asia/Seoul")
    void scheduledRun() {
        if (autoRun) {
            run();
        }
    }

    @EventListener(ApplicationReadyEvent.class)
    void runOnStartup() {
        if (autoRun) {
            // LLM 응답을 기다리는 동안 기동 스레드를 잡지 않는다
            Thread.ofVirtual().name("annual-event-schedule").start(this::run);
        }
    }

    /** 수동 실행. 예외를 던지지 않는다. @return 저장한 사건 수 */
    public int run() {
        try {
            return eventScheduleService.createAnnualSchedule(LocalDateTime.now(clock));
        } catch (RuntimeException e) {
            log.error("연간 사건 일정 생성 실패", e);
            return 0;
        }
    }
}
