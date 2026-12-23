package com.example.vstock.infra.llm;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.vstock.domain.bot.entity.BotSide;
import com.example.vstock.domain.bot.entity.Persona;
import com.example.vstock.domain.bot.service.BotParameterProposal;
import com.example.vstock.global.config.BotProperties;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.ConfigurationPropertySources;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.env.PropertySource;
import org.springframework.core.io.ClassPathResource;

class FixedBotParameterProviderTest {

    @Test
    void 설정의_고정_파라미터를_그대로_제안한다() throws Exception {
        List<PropertySource<?>> sources = new YamlPropertySourceLoader()
                .load("application", new ClassPathResource("application.yml"));
        BotProperties properties = new Binder(ConfigurationPropertySources.from(sources))
                .bind("vstock.bot", Bindable.of(BotProperties.class)).get();
        FixedBotParameterProvider provider = new FixedBotParameterProvider(properties);

        assertThat(provider.findProposal(Persona.CONSERVATIVE, BotSide.BUYER))
                .isEqualTo(new BotParameterProposal(9_900, 40, 1));
        assertThat(provider.findProposal(Persona.CONSERVATIVE, BotSide.SELLER))
                .isEqualTo(new BotParameterProposal(10_100, 40, 1));
        assertThat(provider.findProposal(Persona.AGGRESSIVE, BotSide.BUYER))
                .isEqualTo(new BotParameterProposal(10_000, 10, 6));
        assertThat(provider.findProposal(Persona.MOMENTUM, BotSide.SELLER))
                .isEqualTo(new BotParameterProposal(10_000, 20, 3));
    }
}
