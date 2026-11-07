package com.sree.swingengine.config;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;

class RuntimeGrantScriptTest {
    @Test
    void grantsOnlyRequiredOperationalAccessAndRejectsRoleMemberships() throws IOException {
        try (InputStream input = getClass().getResourceAsStream("/db/cloud-paper-runtime-grants.sql")) {
            assertThat(input).as("cloud runtime grant script resource").isNotNull();
            String sql = new String(input.readAllBytes(), StandardCharsets.UTF_8);

            assertThat(sql)
                    .contains("FROM pg_auth_members")
                    .contains("swing_paper_runtime has a role membership")
                    .contains("GRANT SELECT ON TABLE public.stocks")
                    .contains("GRANT SELECT, INSERT ON TABLE public.daily_price, public.daily_indicator")
                    .contains("GRANT SELECT, INSERT, UPDATE ON TABLE")
                    .contains("GRANT USAGE ON SEQUENCE")
                    .doesNotContain("GRANT SELECT, INSERT, UPDATE, DELETE")
                    .doesNotContain("GRANT ALL PRIVILEGES")
                    .doesNotContain("GRANT USAGE, SELECT, UPDATE ON SEQUENCE");
        }
    }
}
