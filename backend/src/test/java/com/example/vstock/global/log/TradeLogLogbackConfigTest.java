package com.example.vstock.global.log;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.encoder.PatternLayoutEncoder;
import ch.qos.logback.classic.joran.JoranConfigurator;
import ch.qos.logback.core.ConsoleAppender;
import ch.qos.logback.core.status.Status;
import java.net.URL;
import org.junit.jupiter.api.Test;

/** logback-spring.xml에서 거래 로그만 "시각  메시지" 형식으로 따로 찍는지. */
class TradeLogLogbackConfigTest {

    @Test
    void 거래_로그는_시각과_메시지만_찍고_다른_로그와_섞이지_않는다() throws Exception {
        LoggerContext context = new LoggerContext();
        JoranConfigurator configurator = new JoranConfigurator();
        configurator.setContext(context);
        URL config = getClass().getClassLoader().getResource("logback-spring.xml");
        configurator.doConfigure(config);

        assertThat(context.getStatusManager().getCopyOfStatusList())
                .noneMatch(status -> status.getLevel() == Status.ERROR);

        Logger trade = context.getLogger(TradeLog.LOGGER_NAME);
        assertThat(trade.isAdditive()).isFalse();
        ConsoleAppender<?> appender = (ConsoleAppender<?>) trade.getAppender("TRADE_CONSOLE");
        assertThat(((PatternLayoutEncoder) appender.getEncoder()).getPattern()).isEqualTo("%d{HH:mm:ss}  %msg%n");

        Logger root = context.getLogger(Logger.ROOT_LOGGER_NAME);
        assertThat(root.getAppender("CONSOLE")).isNotNull();
        context.stop();
    }
}
