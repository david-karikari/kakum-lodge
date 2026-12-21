package com.kakum.lodge.support;

import com.kakum.lodge.config.SeedData;
import org.springframework.context.ApplicationContext;
import org.springframework.core.Ordered;
import org.springframework.test.context.TestContext;
import org.springframework.test.context.TestExecutionListener;

/**
 * Gives every Spring test method the same starting point: the test database wiped and re-seeded (and a
 * {@link MutableClock}, if the context has one, back at {@link ServiceFixture#START}). Registered for all tests
 * in {@code META-INF/spring.factories}. Contexts without the database (such as {@code @WebMvcTest}) are left
 * alone, and nothing is wiped unless {@code lodge.seed.mode} is {@code reset}, which only the test settings use.
 */
public class ResetDatabaseListener implements TestExecutionListener, Ordered {

    @Override
    public void beforeTestMethod(TestContext testContext) {
        ApplicationContext context = testContext.getApplicationContext();
        if (!"reset".equalsIgnoreCase(context.getEnvironment().getProperty("lodge.seed.mode"))) {
            return;
        }
        context.getBeanProvider(MutableClock.class).ifAvailable(clock -> clock.set(ServiceFixture.START));
        context.getBeanProvider(SeedData.class).ifAvailable(SeedData::reset);
    }

    /** Before the listeners that start test-managed transactions, so the reset is never part of one. */
    @Override
    public int getOrder() {
        return 1000;
    }
}
