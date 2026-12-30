package com.example.vstock.domain.event.event;

import com.example.vstock.domain.event.entity.Event;
import com.example.vstock.domain.stock.entity.Sector;

/**
 * 예정된 사건(뉴스)이 공개됐다. 상태 전이 트랜잭션이 커밋된 뒤 발행하고 알림이 받는다.
 *
 * @param sector      영향 업종. 시장 전체면 null
 * @param sectorLabel 영향 업종 이름. 시장 전체면 null
 */
public record NewsPublishedEvent(long eventId, String title, String categoryLabel, Sector sector, String sectorLabel) {

    public static NewsPublishedEvent of(Event event) {
        return new NewsPublishedEvent(event.getEventId(), event.getTitle(), event.getCategory().getDescription(),
                event.getAffectedSector(), event.getAffectedSector() == null ? null : event.getAffectedSector().getDescription());
    }
}
