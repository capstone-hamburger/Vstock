package com.example.vstock.infra.llm;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.example.vstock.domain.bot.decision.BotDecisionMaker;
import com.example.vstock.domain.bot.decision.DecisionParameter;
import com.example.vstock.domain.bot.entity.Bot;
import com.example.vstock.domain.bot.entity.BotParameter;
import com.example.vstock.domain.bot.entity.BotSide;
import com.example.vstock.domain.bot.entity.Persona;
import com.example.vstock.domain.bot.repository.BotParameterRepository;
import com.example.vstock.domain.bot.repository.BotRepository;
import com.example.vstock.domain.bot.service.BotParameterProposal;
import com.example.vstock.domain.event.entity.EventCategory;
import com.example.vstock.domain.event.service.ActiveEventReaction;
import com.example.vstock.domain.event.service.EventReactionProvider;
import com.example.vstock.domain.stock.entity.CandleInterval;
import com.example.vstock.domain.stock.entity.Sector;
import com.example.vstock.domain.stock.entity.Stock;
import com.example.vstock.domain.stock.entity.StockCandle;
import com.example.vstock.domain.stock.repository.StockCandleRepository;
import com.example.vstock.domain.stock.service.LatestPriceStore;
import com.example.vstock.global.common.MarketTime;
import com.example.vstock.global.config.BotProperties;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.stream.Collectors;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.ObjectProvider;
import org.mockito.ArgumentCaptor;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.ConfigurationPropertySources;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.io.ClassPathResource;
import org.springframework.test.util.ReflectionTestUtils;

class GeminiBotParameterProviderTest {

    private static final LocalDateTime NOW = LocalDateTime.of(2026, 12, 30, 9, 0);

    private final GeminiClient client = mock(GeminiClient.class);
    @SuppressWarnings("unchecked")
    private final ObjectProvider<EventReactionProvider> eventProvider = mock(ObjectProvider.class);
    private final BotRepository botRepository = mock(BotRepository.class);
    private final BotParameterRepository botParameterRepository = mock(BotParameterRepository.class);
    private final StockCandleRepository stockCandleRepository = mock(StockCandleRepository.class);
    private final LatestPriceStore latestPriceStore = new LatestPriceStore();
    private final BotProperties botProperties = loadBotProperties();
    private final Stock stock = new Stock("브이스톡", Sector.IT, 10_000L, 10_000L);

    @BeforeEach
    void setUp() {
        ReflectionTestUtils.setField(stock, "stockId", 1L);
        when(stockCandleRepository.findCandlesBefore(any(), any(), any(), any(), any())).thenReturn(List.of());
    }

    @Test
    void 키가_없으면_LLM을_부르지_않고_설정값을_쓴다() {
        GeminiBotParameterProvider provider = provider("");

        provider.prepare(stock);

        assertThat(provider.findProposal(Persona.CONSERVATIVE, BotSide.BUYER))
                .isEqualTo(new BotParameterProposal(9_900, 40, 1));
        verify(client, never()).generateJson(anyString(), any());
    }

    @Test
    void 오늘의_사건_중_이_종목_섹터와_시장_전체_사건과_반응_강도를_프롬프트에_넣는다() {
        EventReactionProvider events = mock(EventReactionProvider.class);
        when(eventProvider.getIfAvailable()).thenReturn(events);
        LocalDate today = NOW.toLocalDate();
        ActiveEventReaction itNews = new ActiveEventReaction(7L, EventCategory.POLICY, "정부, 디지털 산업 지원",
                Sector.IT, 3, new BigDecimal("1.400"), 10);
        ActiveEventReaction market = new ActiveEventReaction(8L, EventCategory.RATE_CHANGE, "기준금리 인상", null, 2,
                new BigDecimal("0.800"), 30);
        ActiveEventReaction medical = new ActiveEventReaction(9L, EventCategory.PANDEMIC, "감염병 확산",
                Sector.MEDICAL, 4, new BigDecimal("1.900"), 0);
        for (Persona persona : Persona.values()) {
            when(events.findActiveReactions(persona, today)).thenReturn(List.of(itNews, market, medical));
        }
        when(client.generateJson(anyString(), any())).thenReturn(answer(50, 10, 6));

        provider("key").prepare(stock);

        ArgumentCaptor<String> prompt = ArgumentCaptor.forClass(String.class);
        verify(client).generateJson(prompt.capture(), any());
        assertThat(prompt.getValue())
                .contains("[POLICY] 정부, 디지털 산업 지원 (IT 섹터, 강도 3/5)", "AGGRESSIVE 1.400",
                        "[RATE_CHANGE] 기준금리 인상 (시장 전체, 강도 2/5)", "호재")
                .doesNotContain("감염병 확산");
    }

    @Test
    void 사건이_없거나_읽지_못해도_봇_값을_정한다() {
        EventReactionProvider events = mock(EventReactionProvider.class);
        when(eventProvider.getIfAvailable()).thenReturn(events);
        when(events.findActiveReactions(any(), any())).thenThrow(new IllegalStateException("DB 오류"));
        when(client.generateJson(anyString(), any())).thenReturn(answer(50, 10, 6));
        GeminiBotParameterProvider provider = provider("key");

        provider.prepare(stock);

        ArgumentCaptor<String> prompt = ArgumentCaptor.forClass(String.class);
        verify(client).generateJson(prompt.capture(), any());
        assertThat(prompt.getValue()).contains("[오늘의 사건(뉴스)]\n- 없음");
        assertThat(provider.findProposal(Persona.AGGRESSIVE, BotSide.BUYER).midPrice()).isEqualTo(10_000);
    }

    @Test
    void 적정가에서_LLM이_정한_확률로_주문하도록_P50을_계산한다() {
        when(client.generateJson(anyString(), any())).thenReturn(answer(60, 10, 6));
        GeminiBotParameterProvider provider = provider("key");

        provider.prepare(stock);

        // 매수는 P50을 올려야, 매도는 내려야 주문이 는다
        BotParameterProposal buyer = provider.findProposal(Persona.AGGRESSIVE, BotSide.BUYER);
        BotParameterProposal seller = provider.findProposal(Persona.AGGRESSIVE, BotSide.SELLER);
        assertThat(buyer).isEqualTo(new BotParameterProposal(10_100, 10, 6));
        assertThat(seller).isEqualTo(new BotParameterProposal(9_900, 10, 6));
        assertThat(probabilityAt(buyer, BotSide.BUYER, 10_000)).isCloseTo(0.6, within(1e-9));
        assertThat(probabilityAt(seller, BotSide.SELLER, 10_000)).isCloseTo(0.6, within(1e-9));
    }

    @Test
    void 현재가가_튀어도_P50은_현재가가_아니라_적정가를_중심으로_정한다() {
        // 12/28처럼 체결가가 튀었다. 현재가에 묶으면 봇이 13,000원을 정상 가격으로 받아들인다
        latestPriceStore.update(1L, 13_000, Instant.now());
        when(client.generateJson(anyString(), any())).thenReturn(answer(50, 10, 6));
        GeminiBotParameterProvider provider = provider("key");

        provider.prepare(stock);

        BotParameterProposal buyer = provider.findProposal(Persona.AGGRESSIVE, BotSide.BUYER);
        BotParameterProposal seller = provider.findProposal(Persona.AGGRESSIVE, BotSide.SELLER);
        assertThat(buyer.midPrice()).isEqualTo(10_000);
        // 현재가가 적정가보다 비싸서 매도 봇이 더 많이, 매수 봇이 더 적게 주문해 가격이 돌아온다
        assertThat(probabilityAt(seller, BotSide.SELLER, 13_000))
                .isGreaterThan(probabilityAt(buyer, BotSide.BUYER, 13_000));
        ArgumentCaptor<String> prompt = ArgumentCaptor.forClass(String.class);
        verify(client).generateJson(prompt.capture(), any());
        assertThat(prompt.getValue()).contains("현재가 13,000원, 적정가 10,000원");
    }

    @Test
    void 저장된_적정가가_있으면_그_값을_중심으로_쓴다() {
        stock.updateFairPrice(10_600);
        when(client.generateJson(anyString(), any())).thenReturn(answer(50, 10, 6));
        GeminiBotParameterProvider provider = provider("key");

        provider.prepare(stock);

        assertThat(provider.findProposal(Persona.AGGRESSIVE, BotSide.BUYER).midPrice()).isEqualTo(10_600);
    }

    @Test
    void 뉴스가_있는_날에만_뉴스_영향만큼_중심을_옮기고_한도는_5퍼센트다() {
        EventReactionProvider events = mock(EventReactionProvider.class);
        when(eventProvider.getIfAvailable()).thenReturn(events);
        ActiveEventReaction news = new ActiveEventReaction(7L, EventCategory.POLICY, "정부, 디지털 산업 지원",
                Sector.IT, 3, new BigDecimal("1.000"), 0);
        when(events.findActiveReactions(any(), any())).thenReturn(List.of(news));
        when(client.generateJson(anyString(), any())).thenReturn(withNews(answer(50, 10, 6), 3));
        GeminiBotParameterProvider provider = provider("key");

        provider.prepare(stock);

        assertThat(provider.findProposal(Persona.AGGRESSIVE, BotSide.BUYER).midPrice()).isEqualTo(10_300);

        // 한도(±5%)를 넘는 값은 한도로 맞춘다
        when(client.generateJson(anyString(), any())).thenReturn(withNews(answer(50, 10, 6), -12));
        provider.prepare(stock);
        assertThat(provider.findProposal(Persona.AGGRESSIVE, BotSide.BUYER).midPrice()).isEqualTo(9_500);
    }

    @Test
    void 뉴스가_없는_날에는_LLM이_뉴스_영향을_줘도_무시한다() {
        when(client.generateJson(anyString(), any())).thenReturn(withNews(answer(50, 10, 6), 4));
        GeminiBotParameterProvider provider = provider("key");

        provider.prepare(stock);

        assertThat(provider.findProposal(Persona.AGGRESSIVE, BotSide.BUYER).midPrice()).isEqualTo(10_000);
    }

    @Test
    void 범위를_벗어난_값은_허용_범위로_맞춘다() {
        when(client.generateJson(anyString(), any())).thenReturn(answer(100, 9_999, 0));
        GeminiBotParameterProvider provider = provider("key");

        provider.prepare(stock);

        // 공격형 설정값: step 10, 분당 6회 → step 최대 20, 분당 최소 3회, 확률 최대 80%
        assertThat(provider.findProposal(Persona.AGGRESSIVE, BotSide.BUYER))
                .isEqualTo(new BotParameterProposal(10_600, 20, 3));
    }

    @Test
    void 이전_값에서_한_번에_두_배까지만_바꾼다() {
        // 설정 step 40의 하한인 20이 이전 값이면, 오늘은 40까지만 올릴 수 있다(설정 상한은 80)
        givenPrevious(Persona.CONSERVATIVE, BotSide.BUYER, 9_900, 20, 1);
        when(client.generateJson(anyString(), any())).thenReturn(answer(50, 80, 1));
        GeminiBotParameterProvider provider = provider("key");

        provider.prepare(stock);

        assertThat(provider.findProposal(Persona.CONSERVATIVE, BotSide.BUYER).priceStep()).isEqualTo(40);
        assertThat(provider.findProposal(Persona.CONSERVATIVE, BotSide.SELLER).priceStep()).isEqualTo(80);
    }

    @Test
    void 형식이_틀리면_한_번_더_물어본다() {
        when(client.generateJson(anyString(), any())).thenReturn("죄송합니다").thenReturn(answer(60, 10, 6));
        GeminiBotParameterProvider provider = provider("key");

        provider.prepare(stock);

        assertThat(provider.findProposal(Persona.AGGRESSIVE, BotSide.BUYER).midPrice()).isEqualTo(10_100);
        verify(client, times(2)).generateJson(anyString(), any());
    }

    @Test
    void 다시_보내도_같은_오류면_바로_그만둔다() {
        when(client.generateJson(anyString(), any())).thenThrow(new LlmCallException("HTTP 403", false));
        GeminiBotParameterProvider provider = provider("key");

        provider.prepare(stock);

        verify(client, times(1)).generateJson(anyString(), any());
    }

    @Test
    void 호출에_실패하면_이전_값을_쓰게_하고_이전_값도_없으면_설정값을_쓴다() {
        givenPrevious(Persona.AGGRESSIVE, BotSide.BUYER, 10_050, 12, 5);
        when(client.generateJson(anyString(), any())).thenThrow(new LlmCallException("HTTP 500", true));
        GeminiBotParameterProvider provider = provider("key");

        provider.prepare(stock);

        // 예외를 던지면 BotParameterService가 저장된 이전 값을 쓴다
        assertThatThrownBy(() -> provider.findProposal(Persona.AGGRESSIVE, BotSide.BUYER))
                .isInstanceOf(IllegalStateException.class);
        assertThat(provider.findProposal(Persona.AGGRESSIVE, BotSide.SELLER))
                .isEqualTo(new BotParameterProposal(10_000, 10, 6));
        verify(client, times(2)).generateJson(anyString(), any());
    }

    @Test
    void 응답에서_빠진_봇만_이전_값을_쓴다() {
        givenPrevious(Persona.MOMENTUM, BotSide.SELLER, 10_000, 20, 3);
        when(client.generateJson(anyString(), any())).thenReturn("""
                {"bots":[{"persona":"AGGRESSIVE","side":"BUYER","reason":"","stance":"MORE","orderProbability":60,
                "priceStep":10,"ratePerMinute":6},{"persona":"MOMENTUM","side":"SELLER","reason":"","stance":"MORE",
                "orderProbability":"많이","priceStep":20,"ratePerMinute":3}]}""");
        GeminiBotParameterProvider provider = provider("key");

        provider.prepare(stock);

        assertThat(provider.findProposal(Persona.AGGRESSIVE, BotSide.BUYER).midPrice()).isEqualTo(10_100);
        assertThatThrownBy(() -> provider.findProposal(Persona.MOMENTUM, BotSide.SELLER))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void 결론과_확률이_어긋난_봇은_이전_값을_쓴다() {
        givenPrevious(Persona.AGGRESSIVE, BotSide.SELLER, 10_000, 10, 6);
        when(client.generateJson(anyString(), any())).thenReturn("""
                {"bots":[{"persona":"AGGRESSIVE","side":"SELLER","reason":"차익 실현을 위해 매도를 늘린다","stance":"MORE",
                "orderProbability":35,"priceStep":10,"ratePerMinute":6}]}""");
        GeminiBotParameterProvider provider = provider("key");

        provider.prepare(stock);

        assertThatThrownBy(() -> provider.findProposal(Persona.AGGRESSIVE, BotSide.SELLER))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void 어제_정한_값을_오늘_실패에_다시_쓰지_않는다() {
        when(client.generateJson(anyString(), any())).thenReturn(answer(60, 10, 6))
                .thenThrow(new LlmCallException("HTTP 403", false));
        GeminiBotParameterProvider provider = provider("key");
        provider.prepare(stock);

        provider.prepare(stock);

        assertThat(provider.findProposal(Persona.AGGRESSIVE, BotSide.BUYER))
                .isEqualTo(new BotParameterProposal(10_000, 10, 6));
    }

    @Test
    void 프롬프트에_최근_일봉을_오래된_순으로_넣는다() {
        when(stockCandleRepository.findCandlesBefore(any(), any(), any(), any(), any()))
                .thenReturn(List.of(candle(29, 10_300), candle(28, 10_100)));
        when(client.generateJson(anyString(), any())).thenReturn(answer(50, 10, 6));
        GeminiBotParameterProvider provider = provider("key");

        provider.prepare(stock);

        ArgumentCaptor<String> prompt = ArgumentCaptor.forClass(String.class);
        verify(client).generateJson(prompt.capture(), any());
        assertThat(prompt.getValue()).contains("봇 6개", "orderProbability 20~80").containsSubsequence(
                "2026-12-28: 시가 10,000", "종가 10,100", "2026-12-29: 시가 10,000", "종가 10,300");
    }

    private GeminiBotParameterProvider provider(String apiKey) {
        LlmProperties llm = new LlmProperties(
                apiKey, "test-model", "https://gemini.test", Duration.ofSeconds(1), 0.4, 2, Duration.ZERO);
        Clock clock = Clock.fixed(NOW.atZone(MarketTime.ZONE).toInstant(), MarketTime.ZONE);
        return new GeminiBotParameterProvider(llm, client, new FixedBotParameterProvider(botProperties), botProperties,
                botProperties.market().toRules(), botRepository, botParameterRepository, stockCandleRepository,
                latestPriceStore, clock, eventProvider);
    }

    private void givenPrevious(Persona persona, BotSide side, long midPrice, long step, double rate) {
        Bot bot = new Bot(persona + "_" + side, persona, side);
        when(botRepository.findAll()).thenReturn(List.of(bot));
        when(botParameterRepository.findTopByBotOrderByValidFromDesc(bot)).thenReturn(Optional.of(
                new BotParameter(bot, midPrice, step, rate, NOW.minusDays(1), NOW.minusDays(1).withHour(17))));
    }

    private StockCandle candle(int day, long close) {
        return new StockCandle(stock, CandleInterval.ONE_DAY, LocalDateTime.of(2026, 12, day, 0, 0),
                10_000L, 10_400L, 9_900L, close, 1_000L, 0L, 0L);
    }

    private static double probabilityAt(BotParameterProposal proposal, BotSide side, long price) {
        return BotDecisionMaker.orderProbability(new DecisionParameter(
                proposal.midPrice(), proposal.priceStep(), proposal.ratePerMinute()), side, price);
    }

    private static String withNews(String answer, double percent) {
        return "{\"newsReason\":\"시험\",\"newsImpactPercent\":" + percent + "," + answer.substring(1);
    }

    // 봇 6개에 같은 값을 넣은 응답
    private static String answer(double probability, double step, double rate) {
        return Arrays.stream(Persona.values())
                .flatMap(persona -> Arrays.stream(BotSide.values()).map(side -> String.format(Locale.ROOT, """
                        {"persona":"%s","side":"%s","reason":"시험","stance":"%s","orderProbability":%s,
                        "priceStep":%s,"ratePerMinute":%s}""",
                        persona, side, probability > 50 ? "MORE" : "NEUTRAL", probability, step, rate)))
                .collect(Collectors.joining(",", "{\"bots\":[", "]}"));
    }

    private static BotProperties loadBotProperties() {
        try {
            return new Binder(ConfigurationPropertySources.from(new YamlPropertySourceLoader()
                    .load("application", new ClassPathResource("application.yml"))))
                    .bind("vstock.bot", Bindable.of(BotProperties.class)).get();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
