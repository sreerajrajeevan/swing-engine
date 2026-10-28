package com.sree.swingengine.ops;

import org.junit.jupiter.api.Test;

import java.sql.SQLException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class NeonConnectionCheckTest {
    @Test
    void categorizesAuthenticationFailureBySqlStateClassWithoutMessage() {
        var diagnostic = NeonConnectionCheck.diagnose(
                new SQLException("password must never appear", "28P01"),
                NeonConnectionCheck.Stage.JDBC_CONNECTION);

        assertEquals(NeonConnectionCheck.Stage.JDBC_CONNECTION, diagnostic.stage());
        assertEquals("DATABASE_AUTHENTICATION", diagnostic.category());
        assertEquals("28", diagnostic.sqlStateClass());
        assertFalse(diagnostic.toString().contains("password must never appear"));
    }

    @Test
    void categorizesConnectionAndPermissionFailuresAtTheirExactStages() {
        var connection = NeonConnectionCheck.diagnose(
                new SQLException("private host", "08006"),
                NeonConnectionCheck.Stage.JDBC_CONNECTION);
        var databaseSize = NeonConnectionCheck.diagnose(
                new SQLException("permission detail", "42501"),
                NeonConnectionCheck.Stage.SQL_DATABASE_SIZE);
        var sslStats = NeonConnectionCheck.diagnose(
                new SQLException("permission detail", "42501"),
                NeonConnectionCheck.Stage.SQL_SSL_STATUS);

        assertEquals("DATABASE_CONNECTION_OR_TLS", connection.category());
        assertEquals("08", connection.sqlStateClass());
        assertEquals(NeonConnectionCheck.Stage.SQL_DATABASE_SIZE, databaseSize.stage());
        assertEquals("DATABASE_PERMISSION_DENIED", databaseSize.category());
        assertEquals(NeonConnectionCheck.Stage.SQL_SSL_STATUS, sslStats.stage());
        assertEquals("DATABASE_PERMISSION_DENIED", sslStats.category());
        assertEquals("42", sslStats.sqlStateClass());
    }

    @Test
    void usesRequiredJdbcSslWhenPgStatSslHidesTheCurrentBackend() {
        var evidence = NeonConnectionCheck.sslEvidence(null, false);

        assertTrue(evidence.encrypted());
        assertEquals("JDBC_SSLMODE_REQUIRE", evidence.source());
        assertEquals("NO_CURRENT_BACKEND_ROW", evidence.visibility());
    }

    @Test
    void usesRequiredJdbcSslWhenPgStatSslPermissionIsRestricted() {
        var evidence = NeonConnectionCheck.sslEvidence(null, true);

        assertTrue(evidence.encrypted());
        assertEquals("JDBC_SSLMODE_REQUIRE", evidence.source());
        assertEquals("PERMISSION_DENIED_SQLSTATE_CLASS_42", evidence.visibility());
    }

    @Test
    void usesRequiredClientTlsWhenBackendStatsReportUnencryptedSession() {
        var evidence = NeonConnectionCheck.sslEvidence(false, false);

        assertTrue(evidence.encrypted());
        assertEquals("JDBC_SSLMODE_REQUIRE", evidence.source());
        assertEquals("ROW_VISIBLE_FALSE", evidence.visibility());
    }

    @Test
    void prefersVisiblePgStatSslEvidence() {
        var evidence = NeonConnectionCheck.sslEvidence(true, false);

        assertTrue(evidence.encrypted());
        assertEquals("PG_STAT_SSL", evidence.source());
        assertEquals("ROW_VISIBLE_TRUE", evidence.visibility());
    }

    @Test
    void categorizesUrlAndReadOnlySetupFailuresSeparately() {
        var url = NeonConnectionCheck.diagnose(new IllegalArgumentException("secret"),
                NeonConnectionCheck.Stage.URL_VALIDATION);
        var readOnly = NeonConnectionCheck.diagnose(new SQLException("secret", "25006"),
                NeonConnectionCheck.Stage.READ_ONLY_SETUP);

        assertEquals("URL_VALIDATION_FAILED", url.category());
        assertEquals("READ_ONLY_SETUP_FAILED", readOnly.category());
        assertEquals("25", readOnly.sqlStateClass());
    }

    @Test
    void acceptsNeonNeonDbSslUrlAndRemovesEmbeddedCredentials() {
        String result = NeonConnectionCheck.validateAndSanitizeUrl(
                "postgresql://role:do-not-print@ep-example.us-east-2.aws.neon.tech/neondb?sslmode=require");

        assertTrue(result.startsWith("jdbc:postgresql://ep-example.us-east-2.aws.neon.tech/neondb"));
        assertTrue(result.contains("sslmode=require"));
        assertFalse(result.contains("role"));
        assertFalse(result.contains("do-not-print"));
    }

    @Test
    void acceptsJdbcUrlWithSslRequired() {
        String result = NeonConnectionCheck.validateAndSanitizeUrl(
                "jdbc:postgresql://ep-example.us-east-2.aws.neon.tech/neondb?sslmode=require");

        assertTrue(result.startsWith("jdbc:postgresql://"));
    }

    @Test
    void rejectsNonNeonEndpoint() {
        assertThrows(IllegalArgumentException.class, () -> NeonConnectionCheck.validateAndSanitizeUrl(
                "jdbc:postgresql://db.example.org/neondb?sslmode=require"));
    }

    @Test
    void rejectsWrongDatabase() {
        assertThrows(IllegalArgumentException.class, () -> NeonConnectionCheck.validateAndSanitizeUrl(
                "jdbc:postgresql://ep-example.us-east-2.aws.neon.tech/other?sslmode=require"));
    }

    @Test
    void rejectsMissingOrDisabledSslMode() {
        assertThrows(IllegalArgumentException.class, () -> NeonConnectionCheck.validateAndSanitizeUrl(
                "jdbc:postgresql://ep-example.us-east-2.aws.neon.tech/neondb"));
        assertThrows(IllegalArgumentException.class, () -> NeonConnectionCheck.validateAndSanitizeUrl(
                "jdbc:postgresql://ep-example.us-east-2.aws.neon.tech/neondb?sslmode=disable"));
    }
}
