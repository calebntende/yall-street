package com.neueda.leap.fauxnance;

import java.time.Clock;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
@EnableConfigurationProperties(FauxnanceProperties.class)
public class FauxnanceConfig {

    @Bean
    SyntheticTicker syntheticTicker() {
        return new SyntheticTicker();
    }

    @Bean
    Clock clock() {
        return Clock.systemUTC();
    }
}
