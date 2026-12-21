package com.example.vstock.global.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.example.vstock.domain.bot.entity.BotSide;
import com.example.vstock.domain.bot.entity.Persona;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Path;
import java.time.LocalTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.BindException;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.ConfigurationPropertySources;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.env.PropertySource;
import org.springframework.core.io.ClassPathResource;

class BotPropertiesTest {

    @Test
    void application_yml의_값이_노션_문서의_값과_같다() throws IOException {
        List<PropertySource<?>> sources = new YamlPropertySourceLoader()
                .load("application", new ClassPathResource("application.yml"));
        BotProperties properties = new Binder(ConfigurationPropertySources.from(sources))
                .bind("vstock.bot", Bindable.of(BotProperties.class)).get();

        assertThat(properties.market().openTime()).isEqualTo(LocalTime.of(9, 0));
        assertThat(properties.market().closeTime()).isEqualTo(LocalTime.of(17, 0));
        assertThat(properties.market().tickSize()).isEqualTo(10);
        assertThat(properties.market().priceLimitRate()).isEqualByComparingTo("0.30");

        assertThat(properties.holding().totalQuantity()).isEqualTo(100_000);
        assertThat(properties.holding().quantityOf(Persona.AGGRESSIVE)).isEqualTo(30_000);
        assertThat(properties.holding().quantityOf(Persona.CONSERVATIVE)).isEqualTo(40_000);
        assertThat(properties.holding().quantityOf(Persona.MOMENTUM)).isEqualTo(30_000);

        assertThat(properties.repeatProbabilityCap()).isEqualTo(0.70);
        assertThat(properties.ordersPerSecond()).isEqualTo(5);

        assertThat(properties.orderPriceBand(Persona.AGGRESSIVE)).isEqualTo(60);
        assertThat(properties.orderPriceBand(Persona.CONSERVATIVE)).isEqualTo(20);
        assertThat(properties.orderPriceBand(Persona.MOMENTUM)).isEqualTo(40);

        assertParameter(properties, Persona.AGGRESSIVE, BotSide.BUYER, 10_000, 10, 6);
        assertParameter(properties, Persona.AGGRESSIVE, BotSide.SELLER, 10_000, 10, 6);
        assertParameter(properties, Persona.CONSERVATIVE, BotSide.BUYER, 9_900, 40, 1);
        assertParameter(properties, Persona.CONSERVATIVE, BotSide.SELLER, 10_100, 40, 1);
        assertParameter(properties, Persona.MOMENTUM, BotSide.BUYER, 10_000, 20, 3);
        assertParameter(properties, Persona.MOMENTUM, BotSide.SELLER, 10_000, 20, 3);

        assertThat(properties.marketSession().autoRun()).isTrue();
        assertThat(properties.marketLog().enabled()).isTrue();
        assertThat(properties.marketLog().directory()).isEqualTo(Path.of("logs/market"));
    }

    @Test
    void 필수값만_주면_나머지는_기본값을_쓴다() {
        BotProperties properties = bind(validProperties());

        assertThat(properties.market().toRules().isOpen(LocalTime.of(9, 0))).isTrue();
        assertThat(properties.market().priceLimitRate()).isEqualByComparingTo(new BigDecimal("0.30"));
        assertThat(properties.holding().quantityOf(Persona.CONSERVATIVE)).isEqualTo(40_000);
        assertThat(properties.repeatProbabilityCap()).isEqualTo(0.70);
        assertThat(properties.ordersPerSecond()).isEqualTo(5);
        assertThat(properties.marketSession().autoRun()).isTrue();
    }

    @Test
    void band가_없는_페르소나가_있으면_실패한다() {
        Map<String, String> values = validProperties();
        values.remove("vstock.bot.order-price-bands.MOMENTUM");

        assertBindFails(values, "order-price-bands.MOMENTUM");
    }

    @Test
    void band가_0_이하면_실패한다() {
        Map<String, String> values = validProperties();
        values.put("vstock.bot.order-price-bands.AGGRESSIVE", "0");

        assertBindFails(values, "0보다 커야");
    }

    @Test
    void band가_호가_단위의_배수가_아니면_실패한다() {
        Map<String, String> values = validProperties();
        values.put("vstock.bot.order-price-bands.AGGRESSIVE", "55");

        assertBindFails(values, "배수");
    }

    @Test
    void 보유_비율의_합이_100이_아니면_실패한다() {
        Map<String, String> values = validProperties();
        values.put("vstock.bot.holding.ratios.AGGRESSIVE", "30");
        values.put("vstock.bot.holding.ratios.CONSERVATIVE", "40");
        values.put("vstock.bot.holding.ratios.MOMENTUM", "40");

        assertBindFails(values, "합은 100");
    }

    @Test
    void 보유_비율이_빠진_페르소나가_있으면_실패한다() {
        Map<String, String> values = validProperties();
        values.put("vstock.bot.holding.ratios.AGGRESSIVE", "60");
        values.put("vstock.bot.holding.ratios.CONSERVATIVE", "40");

        assertBindFails(values, "ratios.MOMENTUM");
    }

    @Test
    void 반복_확률_상한은_0과_1_사이여야_한다() {
        Map<String, String> values = validProperties();
        values.put("vstock.bot.repeat-probability-cap", "1.0");

        assertBindFails(values, "repeat-probability-cap");
    }

    @Test
    void 초당_주문_한도는_0보다_커야_한다() {
        Map<String, String> values = validProperties();
        values.put("vstock.bot.orders-per-second", "0");

        assertBindFails(values, "orders-per-second");
    }

    @Test
    void 개장_시각이_폐장_시각보다_늦으면_실패한다() {
        Map<String, String> values = validProperties();
        values.put("vstock.bot.market.open-time", "18:00");

        assertBindFails(values, "개장 시각");
    }

    @Test
    void 고정_파라미터가_빠지면_실패한다() {
        Map<String, String> values = validProperties();
        values.keySet().removeIf(key -> key.startsWith("vstock.bot.parameters.CONSERVATIVE.SELLER"));

        assertBindFails(values, "parameters.CONSERVATIVE.SELLER");
    }

    @Test
    void 고정_파라미터의_step과_rate는_0보다_커야_한다() {
        Map<String, String> step = validProperties();
        step.put("vstock.bot.parameters.MOMENTUM.BUYER.price-step", "0");
        assertBindFails(step, "price-step");

        Map<String, String> rate = validProperties();
        rate.put("vstock.bot.parameters.MOMENTUM.BUYER.rate-per-minute", "0");
        assertBindFails(rate, "rate-per-minute");
    }

    private static void assertParameter(BotProperties properties, Persona persona, BotSide side,
                                        long mid, long step, double rate) {
        BotProperties.FixedParameter parameter = properties.parameter(persona, side);
        assertThat(parameter.midPrice()).isEqualTo(mid);
        assertThat(parameter.priceStep()).isEqualTo(step);
        assertThat(parameter.ratePerMinute()).isEqualTo(rate);
    }

    private static Map<String, String> validProperties() {
        Map<String, String> values = new HashMap<>();
        values.put("vstock.bot.order-price-bands.AGGRESSIVE", "60");
        values.put("vstock.bot.order-price-bands.CONSERVATIVE", "20");
        values.put("vstock.bot.order-price-bands.MOMENTUM", "40");
        for (Persona persona : Persona.values()) {
            for (BotSide side : BotSide.values()) {
                String prefix = "vstock.bot.parameters." + persona + "." + side + ".";
                values.put(prefix + "mid-price", "10000");
                values.put(prefix + "price-step", "20");
                values.put(prefix + "rate-per-minute", "3");
            }
        }
        return values;
    }

    private static BotProperties bind(Map<String, String> values) {
        return new Binder(new MapConfigurationPropertySource(values))
                .bind("vstock.bot", Bindable.of(BotProperties.class)).get();
    }

    private static void assertBindFails(Map<String, String> values, String message) {
        assertThatThrownBy(() -> bind(values))
                .isInstanceOf(BindException.class)
                .rootCause()
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining(message);
    }
}
