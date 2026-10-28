package com.sree.swingengine.ops;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class NeonConnectionCheckTest {
    @Test
    void categorizesFailuresWithoutExposingMessages() {
        assertEquals("DATABASE_AUTHENTICATION_OR_AUTHORIZATION",
                NeonConnectionCheck.failureCategory(new java.sql.SQLException("secret", "28P01")));
        assertEquals("DATABASE_CONNECTION_OR_TLS",
                NeonConnectionCheck.failureCategory(new java.sql.SQLException("secret", "08006")));
        assertEquals("LOCAL_CONFIGURATION",
                NeonConnectionCheck.failureCategory(new IllegalArgumentException("secret")));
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
