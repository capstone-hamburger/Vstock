package com.example.vstock.domain.user.service;

import com.example.vstock.domain.bot.event.MarketClosedEvent;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/** 폐장하면 회원 일별 자산을 기록한다. 실패해도 장 운영은 계속된다. */
@Slf4j
@Component
@RequiredArgsConstructor
public class AssetSnapshotEventListener {

    private final AssetSnapshotService assetSnapshotService;

    @EventListener
    public void onMarketClosed(MarketClosedEvent event) {
        try {
            int count = assetSnapshotService.createDailySnapshots(event.date());
            log.info("폐장: 회원 {}명의 {} 자산을 기록했습니다.", count, event.date());
        } catch (RuntimeException e) {
            log.error("폐장: 회원 일별 자산 기록 실패 date={}", event.date(), e);
        }
    }
}
