package com.sree.swingengine.config;

import com.sree.swingengine.paper.PaperTradingScheduler;
import org.junit.jupiter.api.Test;
import org.springframework.boot.CommandLineRunner;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.autoconfigure.jdbc.DataSourceAutoConfiguration;
import org.springframework.boot.autoconfigure.orm.jpa.HibernateJpaAutoConfiguration;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.core.env.Environment;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.ScheduledAnnotationBeanPostProcessor;
import org.springframework.boot.web.servlet.context.ServletWebServerApplicationContext;

import java.io.InputStream;
import java.util.Properties;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class PaperBootstrapConfigurationTest {
    private static final AtomicInteger OPERATION_RUNS = new AtomicInteger();

    @Test
    void bootstrapProfileRequiresVerifiedTlsAndRunnerTrustBundleWithoutBackgroundServices() throws Exception {
        Properties properties = new Properties();
        try (InputStream stream = getClass().getResourceAsStream("/application-paper-bootstrap.properties")) {
            assertNotNull(stream, "paper-bootstrap profile must be packaged on the runtime classpath");
            properties.load(stream);
        }

        assertEquals("verify-full",
                properties.getProperty("spring.datasource.hikari.data-source-properties.sslmode"));
        assertEquals("/etc/ssl/certs/ca-certificates.crt",
                properties.getProperty("spring.datasource.hikari.data-source-properties.sslrootcert"));
        assertEquals("none", properties.getProperty("spring.main.web-application-type"));
        assertEquals("false", properties.getProperty("spring.task.scheduling.enabled"));
        assertEquals("false", properties.getProperty("paper.trading.enabled"));
        assertEquals("false", properties.getProperty("paper.trading.schedule-enabled"));
        assertTrue(java.util.Arrays.asList(properties.getProperty("bootstrap.marketdata.excluded-symbols").split(","))
                .contains("NUVAMA"), "known invalid Angel historical OHLC must remain outside the bootstrap universe");
    }

    @Test
    void cloudPaperRuntimeRequiresHostVerifiedTlsWithRunnerCaBundle() throws Exception {
        Properties properties = new Properties();
        try (InputStream stream = getClass().getResourceAsStream("/application-paper-cloud.properties")) {
            assertNotNull(stream, "paper-cloud profile must be packaged on the runtime classpath");
            properties.load(stream);
        }

        assertEquals("verify-full",
                properties.getProperty("spring.datasource.hikari.data-source-properties.sslmode"));
        assertEquals("/etc/ssl/certs/ca-certificates.crt",
                properties.getProperty("spring.datasource.hikari.data-source-properties.sslrootcert"));
        assertEquals("none", properties.getProperty("spring.jpa.hibernate.ddl-auto"));
        assertEquals("false", properties.getProperty("paper.trading.enabled"));
        assertEquals("false", properties.getProperty("paper.trading.schedule-enabled"));
    }

    @Test
    void oneShotCommandRunnerReturnsWithoutWebServerOrScheduledTasks() {
        OPERATION_RUNS.set(0);
        SpringApplication application = new SpringApplication(OneShotBootstrapApplication.class);
        application.setWebApplicationType(WebApplicationType.NONE);
        application.setRegisterShutdownHook(false);

        try (ConfigurableApplicationContext context = application.run(
                "--spring.profiles.active=paper-bootstrap",
                "--application.mode=NONE"
        )) {
            assertEquals(1, OPERATION_RUNS.get(), "one-time bootstrap command must run exactly once");
            assertFalse(context instanceof ServletWebServerApplicationContext,
                    "bootstrap must not start a persistent web server");
            assertTrue(context.getBean(ScheduledAnnotationBeanPostProcessor.class)
                            .getScheduledTasks().isEmpty(),
                    "bootstrap must not leave scheduled work active");
            assertEquals("verify-full", context.getEnvironment().getProperty(
                    "spring.datasource.hikari.data-source-properties.sslmode"));
            assertEquals("/etc/ssl/certs/ca-certificates.crt", context.getEnvironment().getProperty(
                    "spring.datasource.hikari.data-source-properties.sslrootcert"));
        }
    }

    @Configuration(proxyBeanMethods = false)
    @EnableAutoConfiguration(exclude = {
            DataSourceAutoConfiguration.class,
            HibernateJpaAutoConfiguration.class
    })
    @EnableScheduling
    @Import(PaperTradingScheduler.class)
    static class OneShotBootstrapApplication {
        @Bean
        CommandLineRunner oneTimeOperation(Environment environment) {
            return args -> {
                assertEquals("none", environment.getProperty("spring.main.web-application-type"));
                assertEquals("false", environment.getProperty("paper.trading.enabled"));
                assertEquals("false", environment.getProperty("paper.trading.schedule-enabled"));
                OPERATION_RUNS.incrementAndGet();
            };
        }
    }
}
