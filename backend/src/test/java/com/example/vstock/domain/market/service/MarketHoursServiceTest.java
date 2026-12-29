package com.example.vstock.domain.market.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.example.vstock.domain.market.entity.MarketHoursSetting;
import com.example.vstock.domain.market.repository.MarketHoursSettingRepository;
import com.example.vstock.global.common.MarketRules;
import java.math.BigDecimal;
import java.time.LocalTime;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class MarketHoursServiceTest {

    private static final MarketHours REGULAR = new MarketHours(false, LocalTime.of(9, 0), LocalTime.of(17, 0));
    private static final MarketHours EXTENDED = new MarketHours(true, LocalTime.MIDNIGHT, LocalTime.of(23, 59));

    private final MarketHoursSettingRepository repository = mock(MarketHoursSettingRepository.class);
    private final MarketHoursService service = new MarketHoursService(repository,
            new MarketRules(LocalTime.of(9, 0), LocalTime.of(17, 0), 10, new BigDecimal("0.30")));

    @Test
    void 저장된_설정이_없으면_정규장이다() {
        when(repository.findById(MarketHoursSetting.SINGLE_ID)).thenReturn(Optional.empty());

        assertThat(service.findMarketHours()).isEqualTo(REGULAR);
    }

    @Test
    void 재시작하면_저장된_설정을_한_번만_읽는다() {
        when(repository.findById(MarketHoursSetting.SINGLE_ID)).thenReturn(Optional.of(new MarketHoursSetting(true)));

        assertThat(service.findMarketHours()).isEqualTo(EXTENDED);
        assertThat(service.findMarketHours()).isEqualTo(EXTENDED);
        verify(repository, times(1)).findById(MarketHoursSetting.SINGLE_ID);
    }

    @Test
    void 켜고_끄면_바로_반영된다() {
        assertThat(service.updateMarketHours(true)).isEqualTo(EXTENDED);
        assertThat(service.findMarketHours()).isEqualTo(EXTENDED);

        assertThat(service.updateMarketHours(false)).isEqualTo(REGULAR);
        assertThat(service.findMarketHours()).isEqualTo(REGULAR);
    }

    @Test
    void 연장하면_자정부터_23시_59분_전까지_열고_1분은_닫아_폐장_처리가_돌게_한다() {
        MarketHours hours = service.updateMarketHours(true);

        assertThat(hours).isEqualTo(EXTENDED);
        assertThat(hours.isOpen(LocalTime.MIDNIGHT)).isTrue();
        assertThat(hours.isOpen(LocalTime.of(17, 0))).isTrue();
        assertThat(hours.isOpen(LocalTime.of(23, 58, 59))).isTrue();
        assertThat(hours.isOpen(LocalTime.of(23, 59))).isFalse();
        assertThat(hours.isOpen(LocalTime.of(23, 59, 59))).isFalse();
    }

    @Test
    void 설정을_읽지_못하면_정규장으로_운영한다() {
        when(repository.findById(any())).thenThrow(new IllegalStateException("DB 오류"));

        assertThat(service.findMarketHours()).isEqualTo(REGULAR);
    }

    @Test
    void 저장에_실패하면_장_시간을_바꾸지_않는다() {
        when(repository.save(any())).thenThrow(new IllegalStateException("DB 오류"));

        assertThatThrownBy(() -> service.updateMarketHours(true)).isInstanceOf(IllegalStateException.class);
        assertThat(service.findMarketHours()).isEqualTo(REGULAR);
    }
}
