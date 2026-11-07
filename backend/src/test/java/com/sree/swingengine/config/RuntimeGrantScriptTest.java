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
                    .contains("pg_has_role(runtime_role_oid, granted.oid, 'MEMBER')")
                    .contains("swing_paper_runtime_limited has a direct or transitive role membership")
                    .contains("swing_paper_runtime_limited does not exist")
                    .contains("NOINHERIT")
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
