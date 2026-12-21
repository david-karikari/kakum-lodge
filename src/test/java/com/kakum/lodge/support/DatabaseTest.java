package com.kakum.lodge.support;

import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * A test of services and repositories against the test database, without the web layer. Provides an injectable
 * {@link ServiceFixture} and a {@link MutableClock} in place of the system clock. The database is wiped and
 * re-seeded before every test method (see {@link ResetDatabaseListener}).
 */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@Import({DatabaseTestConfig.class, ServiceFixture.class})
public @interface DatabaseTest {
}
