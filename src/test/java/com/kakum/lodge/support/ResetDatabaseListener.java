package com.kakum.lodge.support;

import com.kakum.lodge.config.SeedData;
import org.springframework.context.ApplicationContext;
import org.springframework.core.Ordered;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.TestContext;
import org.springframework.test.context.TestExecutionListener;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;

/**
 * Starts every Spring test method from the seed data and {@link ServiceFixture#START}. Registered for all tests
 * in {@code META-INF/spring.factories}; acts only where {@code lodge.test.reset-database} is {@code true}, which
 * only the test settings set, and skips contexts without a database (web slices).
 * <p>
 * Before the first reset, the test run takes a PostgreSQL advisory lock on its own connection and keeps it until
 * the JVM exits, so a second test run (from the IDE, say) waits instead of wiping data under this one.
 */
public class ResetDatabaseListener implements TestExecutionListener, Ordered {

    private static final String RUN_LOCK = "SELECT pg_advisory_lock(hashtext('kakum-lodge test run'))";

    private static Connection runLock;

    @Override
    public void beforeTestMethod(TestContext testContext) {
        ApplicationContext context = testContext.getApplicationContext();
        Environment environment = context.getEnvironment();
        if (!environment.getProperty("lodge.test.reset-database", Boolean.class, false)
                || context.getBeanNamesForType(SeedData.class).length == 0) {
            return;
        }
        holdTestDatabase(environment);
        context.getBeanProvider(MutableClock.class).ifAvailable(clock -> clock.set(ServiceFixture.START));
        resetDatabase(context.getBean(JdbcClient.class), context.getBean(PlatformTransactionManager.class),
                context.getBean(SeedData.class));
    }

    /** Deletes all data, restarts the ids and loads the seed, in one transaction. */
    static void resetDatabase(JdbcClient jdbc, PlatformTransactionManager transactionManager, SeedData seedData) {
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            jdbc.sql("TRUNCATE booking_event, idempotency_key, booking, cabin RESTART IDENTITY").update();
            seedData.load();
        });
    }

    private static synchronized void holdTestDatabase(Environment environment) {
        if (runLock != null) {
            return;
        }
        try {
            runLock = DriverManager.getConnection(environment.getRequiredProperty("spring.datasource.url"),
                    environment.getRequiredProperty("spring.datasource.username"),
                    environment.getRequiredProperty("spring.datasource.password"));
            try (Statement statement = runLock.createStatement()) {
                statement.execute(RUN_LOCK);
            }
        } catch (SQLException e) {
            throw new IllegalStateException("Could not lock the test database", e);
        }
    }

    /** Before the listeners that start test-managed transactions, so a reset is never part of one. */
    @Override
    public int getOrder() {
        return 1000;
    }
}
