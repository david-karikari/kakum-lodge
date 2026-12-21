package com.kakum.lodge.support;

import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Services and repositories against the test database, without the web layer, with a {@link ServiceFixture} and a
 * {@link MutableClock}. {@link ResetDatabaseListener} re-seeds the database before every test method.
 */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@Import({DatabaseTestConfig.class, ServiceFixture.class})
public @interface DatabaseTest {
}
