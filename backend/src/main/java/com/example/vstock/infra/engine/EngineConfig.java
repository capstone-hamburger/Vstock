package com.example.vstock.infra.engine;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
@EnableConfigurationProperties(EngineProperties.class)
public class EngineConfig {

    @Bean
    EngineTransport.Factory engineTransportFactory() {
        return JdkWebSocketEngineTransport::new;
    }
}
