package com.sree.swingengine.config;

import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.util.Properties;

import static org.assertj.core.api.Assertions.assertThat;

class PaperCloudProfileTest {
    @Test void cloudProfileDisablesEmbeddedWebServerForOneShotOperations() throws Exception {
        Properties properties = new Properties();
        try (InputStream input = getClass().getResourceAsStream("/application-paper-cloud.properties")) {
            assertThat(input).isNotNull();
            properties.load(input);
        }
        assertThat(properties.getProperty("spring.main.web-application-type")).isEqualTo("none");
        assertThat(properties.getProperty("paper.trading.enabled")).isEqualTo("false");
        assertThat(properties.getProperty("paper.trading.schedule-enabled")).isEqualTo("false");
        assertThat(properties.getProperty("spring.jpa.hibernate.ddl-auto")).isEqualTo("none");
    }
}
