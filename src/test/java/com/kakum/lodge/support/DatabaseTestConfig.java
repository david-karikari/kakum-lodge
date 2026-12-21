package com.kakum.lodge.support;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;

/** Replaces the system clock with a {@link MutableClock}, so tests control "now". */
@TestConfiguration(proxyBeanMethods = false)
class DatabaseTestConfig {

    @Bean
    @Primary
    MutableClock testClock() {
        return new MutableClock(ServiceFixture.START);
    }
}
