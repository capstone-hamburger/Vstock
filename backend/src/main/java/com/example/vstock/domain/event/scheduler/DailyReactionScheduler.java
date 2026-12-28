package com.example.vstock.domain.event.scheduler;

import com.example.vstock.domain.event.service.EventReactionService;
import com.example.vstock.domain.event.service.EventScheduleService;
import java.time.Clock;
import java.time.LocalDateTime;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 매일 사건 반응값 갱신과 사건 상태 전이. {@code vstock.event.scheduler.auto-run=true}일 때만 스스로 돈다.
 *
 * <ul>
 *   <li>반응값: 개장 직전(기본 08:55)에 하루 한 번. 봇 파라미터를 정하는 개장 시점에 그날 값이 준비돼 있게 한다.</li>
 *   <li>상태 전이: 매분. 사건이 예정 시각(장 시작)에 바로 공개되고, 끝난 사건이 종료되게 한다.</li>
 * </ul>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class DailyReactionScheduler {

    private final EventScheduleService eventScheduleService;
    private final EventReactionService eventReactionService;
    private final Clock clock;

    @Value("${vstock.event.scheduler.auto-run:false}")
    private boolean autoRun;

    @Scheduled(cron = "${vstock.event.scheduler.daily-cron:0 55 8 * * *}", zone = "Asia/Seoul")
    void scheduledRun() {
        if (autoRun) {
            run(LocalDateTime.now(clock));
        }
    }

    @Scheduled(cron = "0 * * * * *", zone = "Asia/Seoul")
    void scheduledStatusUpdate() {
        if (autoRun) {
            updateStatuses(LocalDateTime.now(clock));
        }
    }

    /** 수동 실행: now 기준 상태 전이 후 그날 반응값 생성. 예외를 던지지 않는다. @return 저장한 반응값 수 */
    public int run(LocalDateTime now) {
        updateStatuses(now);
        try {
            return eventReactionService.createDailyReactions(now.toLocalDate());
        } catch (RuntimeException e) {
            log.error("사건 반응값 갱신 실패", e);
            return 0;
        }
    }

    /** now 기준 상태 전이. 예외를 던지지 않는다. */
    public int updateStatuses(LocalDateTime now) {
        try {
            return eventScheduleService.updateEventStatuses(now);
        } catch (RuntimeException e) {
            log.error("사건 상태 전이 실패", e);
            return 0;
        }
    }
}
