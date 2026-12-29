package com.example.vstock.domain.market.service;

import com.example.vstock.domain.market.entity.MarketHoursSetting;
import com.example.vstock.domain.market.repository.MarketHoursSettingRepository;
import com.example.vstock.global.common.MarketRules;
import java.time.LocalTime;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

/**
 * 장 시간 연장 켜기·끄기. 끄면 설정값({@code vstock.bot.market})의 정규장, 켜면 00:00~23:59로 운영한다(사실상 24시간). 23:59~00:00 1분은 닫아 폐장 처리(다음 날 기준가, 일별 자산 기록)가 돌게 한다.
 *
 * <p>폐장 처리(기준가 저장, 일별 자산 기록)가 날마다 돌아야 하므로 연장해도 자정을 넘기지 않는다.
 *
 * <p>장 운영이 1초마다 읽으므로 값을 메모리에 두고, 바꿀 때만 DB에 쓴다. 재시작하면 DB에서 다시 읽는다.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class MarketHoursService {

    static final LocalTime EXTENDED_OPEN_TIME = LocalTime.MIDNIGHT;
    static final LocalTime EXTENDED_CLOSE_TIME = LocalTime.of(23, 59);

    private final MarketHoursSettingRepository settingRepository;
    private final MarketRules marketRules;

    // null이면 아직 DB에서 읽지 않았다
    private volatile Boolean extended;

    public MarketHours findMarketHours() {
        return toMarketHours(isExtended());
    }

    public synchronized MarketHours updateMarketHours(boolean extended) {
        MarketHoursSetting setting = settingRepository.findById(MarketHoursSetting.SINGLE_ID)
                .orElseGet(() -> new MarketHoursSetting(extended));
        setting.updateExtended(extended);
        settingRepository.save(setting);
        this.extended = extended;
        MarketHours hours = toMarketHours(extended);
        log.info("장 시간 변경: {}~{} (연장 {})", hours.openTime(), hours.closeTime(), extended ? "켜짐" : "꺼짐");
        return hours;
    }

    private boolean isExtended() {
        Boolean cached = extended;
        return cached != null ? cached : loadExtended();
    }

    // 설정을 읽지 못해도 장 운영이 멈추지 않게 정규장으로 본다
    private synchronized boolean loadExtended() {
        if (extended == null) {
            try {
                extended = settingRepository.findById(MarketHoursSetting.SINGLE_ID)
                        .map(MarketHoursSetting::isExtended).orElse(false);
            } catch (RuntimeException e) {
                log.error("장 시간 설정을 읽지 못해 정규장으로 운영합니다.", e);
                extended = false;
            }
        }
        return extended;
    }

    private MarketHours toMarketHours(boolean extended) {
        return extended
                ? new MarketHours(true, EXTENDED_OPEN_TIME, EXTENDED_CLOSE_TIME)
                : new MarketHours(false, marketRules.openTime(), marketRules.closeTime());
    }
}
