package com.example.vstock.domain.bot.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.example.vstock.domain.bot.decision.DecisionParameter;
import com.example.vstock.domain.bot.entity.Bot;
import com.example.vstock.domain.bot.entity.BotParameter;
import com.example.vstock.domain.bot.entity.BotSide;
import com.example.vstock.domain.bot.entity.Persona;
import com.example.vstock.domain.bot.repository.BotParameterRepository;
import com.example.vstock.domain.bot.repository.BotRepository;
import com.example.vstock.domain.stock.entity.Sector;
import com.example.vstock.domain.stock.entity.Stock;
import com.example.vstock.global.common.MarketRules;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;

class BotParameterServiceTest {

    private static final LocalDateTime OPEN = LocalDateTime.of(2026, 12, 21, 9, 0);
    private static final LocalDateTime CLOSE = LocalDateTime.of(2026, 12, 21, 17, 0);
    private static final MarketRules RULES = new MarketRules(
            LocalTime.of(9, 0), LocalTime.of(17, 0), 10, new BigDecimal("0.30"));

    private final BotRepository botRepository = mock(BotRepository.class);
    private final BotParameterRepository botParameterRepository = mock(BotParameterRepository.class);
    private final BotParameterProvider provider = mock(BotParameterProvider.class);
    private final BotParameterService service =
            new BotParameterService(botRepository, botParameterRepository, provider, RULES);

    private final Stock stock = new Stock("테스트종목", Sector.IT, 10_000L, 10_000L);
    private Bot buyer;

    @BeforeEach
    void setUp() {
        buyer = bot(1L, Persona.MOMENTUM, BotSide.BUYER);
        when(botParameterRepository.save(any())).thenAnswer(invocation -> invocation.getArgument(0));
    }

    @Test
    void 검증을_통과한_제안을_오늘_날짜로_저장한다() {
        when(botRepository.findAll()).thenReturn(List.of(buyer));
        when(provider.findProposal(Persona.MOMENTUM, BotSide.BUYER)).thenReturn(new BotParameterProposal(10_000, 20, 3));

        Map<Long, DecisionParameter> applied = service.applyTodayParameters(stock, OPEN, CLOSE);

        assertThat(applied).containsExactly(Map.entry(1L, new DecisionParameter(10_000, 20, 3)));
        BotParameter saved = captureSaved();
        assertThat(saved.getBot()).isSameAs(buyer);
        assertThat(saved.getMidPrice()).isEqualTo(10_000L);
        assertThat(saved.getPriceStep()).isEqualTo(20L);
        assertThat(saved.getRatePerMinute()).isEqualTo(3);
        assertThat(saved.getValidFrom()).isEqualTo(OPEN);
        assertThat(saved.getValidTo()).isEqualTo(CLOSE);
        verify(botParameterRepository, never()).findTopByBotOrderByValidFromDesc(any());
    }

    @Test
    void 가격제한폭_경계의_midPrice는_통과한다() {
        when(botRepository.findAll()).thenReturn(List.of(buyer));
        when(provider.findProposal(any(), any())).thenReturn(new BotParameterProposal(13_000, 20, 3));

        assertThat(service.applyTodayParameters(stock, OPEN, CLOSE)).containsKey(1L);
    }

    @Test
    void 검증에_실패하면_이전_값을_오늘_날짜로_복사해_저장한다() {
        when(botRepository.findAll()).thenReturn(List.of(buyer));
        // 상한가 13,000을 넘는 midPrice
        when(provider.findProposal(any(), any())).thenReturn(new BotParameterProposal(13_010, 20, 3));
        BotParameter previous = new BotParameter(buyer, 9_950L, 30L, 2,
                OPEN.minusDays(1), CLOSE.minusDays(1));
        when(botParameterRepository.findTopByBotOrderByValidFromDesc(buyer)).thenReturn(Optional.of(previous));

        Map<Long, DecisionParameter> applied = service.applyTodayParameters(stock, OPEN, CLOSE);

        assertThat(applied).containsExactly(Map.entry(1L, new DecisionParameter(9_950, 30, 2)));
        BotParameter saved = captureSaved();
        assertThat(saved).isNotSameAs(previous);
        assertThat(saved.getMidPrice()).isEqualTo(9_950L);
        assertThat(saved.getPriceStep()).isEqualTo(30L);
        assertThat(saved.getRatePerMinute()).isEqualTo(2);
        assertThat(saved.getValidFrom()).isEqualTo(OPEN);
        assertThat(saved.getValidTo()).isEqualTo(CLOSE);
    }

    @Test
    void step이나_rate가_0_이하여도_검증_실패다() {
        when(botRepository.findAll()).thenReturn(List.of(buyer));
        when(botParameterRepository.findTopByBotOrderByValidFromDesc(buyer)).thenReturn(Optional.empty());

        when(provider.findProposal(any(), any())).thenReturn(new BotParameterProposal(10_000, 0, 3));
        assertThat(service.applyTodayParameters(stock, OPEN, CLOSE)).isEmpty();

        when(provider.findProposal(any(), any())).thenReturn(new BotParameterProposal(10_000, 20, 0));
        assertThat(service.applyTodayParameters(stock, OPEN, CLOSE)).isEmpty();

        when(provider.findProposal(any(), any())).thenReturn(new BotParameterProposal(10_000, 20, Double.NaN));
        assertThat(service.applyTodayParameters(stock, OPEN, CLOSE)).isEmpty();

        verify(botParameterRepository, never()).save(any());
    }

    @Test
    void 이전_값도_없으면_그_봇은_오늘_쉰다() {
        Bot seller = bot(2L, Persona.MOMENTUM, BotSide.SELLER);
        when(botRepository.findAll()).thenReturn(List.of(buyer, seller));
        when(provider.findProposal(Persona.MOMENTUM, BotSide.BUYER)).thenReturn(new BotParameterProposal(6_990, 20, 3));
        when(provider.findProposal(Persona.MOMENTUM, BotSide.SELLER)).thenReturn(new BotParameterProposal(10_000, 20, 3));
        when(botParameterRepository.findTopByBotOrderByValidFromDesc(buyer)).thenReturn(Optional.empty());

        Map<Long, DecisionParameter> applied = service.applyTodayParameters(stock, OPEN, CLOSE);

        assertThat(applied).containsOnlyKeys(2L);
        assertThat(captureSaved().getBot()).isSameAs(seller);
    }

    @Test
    void 공급자가_예외를_던지면_검증_실패와_같이_처리한다() {
        when(botRepository.findAll()).thenReturn(List.of(buyer));
        when(provider.findProposal(any(), any())).thenThrow(new IllegalStateException("LLM 응답 없음"));
        when(botParameterRepository.findTopByBotOrderByValidFromDesc(buyer)).thenReturn(Optional.of(
                new BotParameter(buyer, 10_000L, 20L, 3, OPEN.minusDays(1), CLOSE.minusDays(1))));

        assertThat(service.applyTodayParameters(stock, OPEN, CLOSE))
                .containsExactly(Map.entry(1L, new DecisionParameter(10_000, 20, 3)));
    }

    @Test
    void 비활성_봇은_제외한다() {
        Bot inactive = bot(2L, Persona.AGGRESSIVE, BotSide.SELLER);
        ReflectionTestUtils.setField(inactive, "active", false);
        when(botRepository.findAll()).thenReturn(List.of(buyer, inactive));
        when(provider.findProposal(any(), any())).thenReturn(new BotParameterProposal(10_000, 20, 3));

        Map<Long, DecisionParameter> applied = service.applyTodayParameters(stock, OPEN, CLOSE);

        assertThat(applied).containsOnlyKeys(1L);
        verify(provider, never()).findProposal(Persona.AGGRESSIVE, BotSide.SELLER);
        verify(botParameterRepository, times(1)).save(any());
    }

    @Test
    void 기준가가_바뀌면_가격제한폭도_그_기준가로_검사한다() {
        stock.updateBasePrice(8_000L);
        when(botRepository.findAll()).thenReturn(List.of(buyer));
        when(botParameterRepository.findTopByBotOrderByValidFromDesc(buyer)).thenReturn(Optional.empty());
        // 8,000 기준 상한가 10,400
        when(provider.findProposal(any(), any())).thenReturn(new BotParameterProposal(10_410, 20, 3));

        assertThat(service.applyTodayParameters(stock, OPEN, CLOSE)).isEmpty();
    }

    private BotParameter captureSaved() {
        ArgumentCaptor<BotParameter> captor = ArgumentCaptor.forClass(BotParameter.class);
        verify(botParameterRepository).save(captor.capture());
        return captor.getValue();
    }

    private static Bot bot(Long id, Persona persona, BotSide side) {
        Bot bot = new Bot(persona + "_" + side, persona, side);
        ReflectionTestUtils.setField(bot, "botId", id);
        return bot;
    }
}
