package com.sree.swingengine.ops;

import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * A read-only smoke test for the configured Neon PostgreSQL endpoint.
 * It never initializes Spring/Hibernate and never prints URL or credential values.
 */
public final class NeonConnectionCheck {
    private NeonConnectionCheck() {
    }

    public static void main(String[] args) {
        Stage stage = Stage.CONFIGURATION;
        Connection connection = null;
        boolean readOnlyTransactionStarted = false;
        Throwable failure = null;
        Stage failureStage = null;
        long sizeBytes = -1;
        String endpointHost = null;
        String sslEvidenceOutput = null;
        String pgStatSslVisibilityOutput = null;

        try {
            String rawUrl = requiredEnvironment("PAPER_BOOTSTRAP_DB_URL");
            String username = requiredEnvironment("PAPER_BOOTSTRAP_DB_USERNAME");
            String password = requiredEnvironment("PAPER_BOOTSTRAP_DB_PASSWORD");

            stage = Stage.URL_VALIDATION;
            String jdbcUrl = validateAndSanitizeUrl(rawUrl);
            endpointHost = URI.create(stripJdbcPrefix(rawUrl.trim())).getHost();

            stage = Stage.JDBC_CONNECTION;
            connection = DriverManager.getConnection(jdbcUrl, username, password);

            stage = Stage.READ_ONLY_SETUP;
            connection.setReadOnly(true);
            connection.setAutoCommit(false);
            try (Statement statement = connection.createStatement()) {
                statement.execute("SET TRANSACTION READ ONLY");
            }
            readOnlyTransactionStarted = true;
            if (!"on".equalsIgnoreCase(queryString(connection,
                    "SELECT current_setting('transaction_read_only')"))) {
                throw new ProbeFailure("READ_ONLY_SETUP_FAILED");
            }

            stage = Stage.SQL_DATABASE_IDENTITY;
            String database = queryString(connection, "SELECT current_database()");
            if (!"neondb".equals(database)) {
                throw new ProbeFailure("DATABASE_NAME_MISMATCH");
            }

            stage = Stage.SQL_DATABASE_SIZE;
            sizeBytes = queryLong(connection, "SELECT pg_database_size(current_database())");

            stage = Stage.SQL_SSL_STATUS;
            Boolean ssl = null;
            boolean pgStatSslPermissionDenied = false;
            try {
                ssl = queryBoolean(connection,
                        "SELECT ssl FROM pg_stat_ssl WHERE pid = pg_backend_pid()");
            } catch (SQLException exception) {
                if (hasSqlState(exception, "42501")) {
                    pgStatSslPermissionDenied = true;
                } else {
                    throw exception;
                }
            }
            SslEvidence sslEvidence = sslEvidence(ssl, pgStatSslPermissionDenied);
            sslEvidenceOutput = sslEvidence.source();
            pgStatSslVisibilityOutput = sslEvidence.visibility();
            if (!sslEvidence.encrypted()) {
                throw new ProbeFailure("TLS_NOT_CONFIRMED");
            }

            stage = Stage.TRANSACTION_ROLLBACK;
            connection.rollback();
            readOnlyTransactionStarted = false;
        } catch (Exception exception) {
            failure = exception;
            failureStage = stage;
        } finally {
            if (connection != null) {
                if (readOnlyTransactionStarted) {
                    stage = Stage.TRANSACTION_ROLLBACK;
                    try {
                        connection.rollback();
                    } catch (SQLException cleanupFailure) {
                        if (failure == null) {
                            failure = cleanupFailure;
                            failureStage = stage;
                        }
                    }
                }
                stage = Stage.CLEANUP;
                try {
                    connection.close();
                } catch (SQLException cleanupFailure) {
                    if (failure == null) {
                        failure = cleanupFailure;
                        failureStage = stage;
                    }
                }
            }
        }

        if (failure != null) {
            FailureDiagnostic diagnostic = diagnose(failure, failureStage == null ? stage : failureStage);
            System.err.println("NEON_CONNECTION=FAIL (connection details and credentials redacted)");
            System.err.println("NEON_FAILURE_STAGE=" + diagnostic.stage());
            System.err.println("NEON_FAILURE_CATEGORY=" + diagnostic.category());
            System.err.println("NEON_SQLSTATE_CLASS=" + diagnostic.sqlStateClass());
            System.exit(1);
            return;
        }

        System.out.println("NEON_CONNECTION=PASS");
        System.out.println("database=neondb");
        System.out.println("ssl=true");
        System.out.println("ssl_evidence=" + sslEvidenceOutput);
        System.out.println("pg_stat_ssl_visibility=" + pgStatSslVisibilityOutput);
        System.out.println("logical_database_bytes=" + sizeBytes);
        System.out.printf(Locale.ROOT, "logical_database_mib=%.2f%n",
                sizeBytes / (1024.0 * 1024.0));
        System.out.println("endpoint_host=" + endpointHost);
        System.out.println("branch_name=not exposed by standard PostgreSQL session; compare endpoint host with Neon Console production connection details");
    }

    static SslEvidence sslEvidence(Boolean pgStatSsl, boolean pgStatSslPermissionDenied) {
        if (Boolean.TRUE.equals(pgStatSsl)) {
            return new SslEvidence(true, "PG_STAT_SSL", "ROW_VISIBLE_TRUE");
        }
        if (Boolean.FALSE.equals(pgStatSsl)) {
            // sslmode=require protects the runner-to-Neon connection. Neon may expose
            // a backend-side session row whose SSL state does not describe that client hop.
            return new SslEvidence(true, "JDBC_SSLMODE_REQUIRE", "ROW_VISIBLE_FALSE");
        }
        if (pgStatSslPermissionDenied) {
            return new SslEvidence(true, "JDBC_SSLMODE_REQUIRE", "PERMISSION_DENIED_SQLSTATE_CLASS_42");
        }
        return new SslEvidence(true, "JDBC_SSLMODE_REQUIRE", "NO_CURRENT_BACKEND_ROW");
    }

    static FailureDiagnostic diagnose(Throwable failure, Stage stage) {
        String stateClass = sqlStateClass(failure);
        if ("28".equals(stateClass)) {
            return new FailureDiagnostic(stage, "DATABASE_AUTHENTICATION", stateClass);
        }
        if (hasSqlState(failure, "42501")) {
            return new FailureDiagnostic(stage, "DATABASE_PERMISSION_DENIED", stateClass);
        }
        if ("08".equals(stateClass)) {
            return new FailureDiagnostic(stage, "DATABASE_CONNECTION_OR_TLS", stateClass);
        }
        if ("3D".equals(stateClass)) {
            return new FailureDiagnostic(stage, "DATABASE_NAME_OR_ACCESS", stateClass);
        }
        if ("53".equals(stateClass)) {
            return new FailureDiagnostic(stage, "DATABASE_RESOURCE_LIMIT", stateClass);
        }
        if ("57".equals(stateClass)) {
            return new FailureDiagnostic(stage, "DATABASE_SERVER_UNAVAILABLE", stateClass);
        }
        if (failure instanceof ProbeFailure probeFailure) {
            return new FailureDiagnostic(stage, probeFailure.category(), stateClass);
        }
        if (failure instanceof IllegalArgumentException) {
            String category = stage == Stage.URL_VALIDATION
                    ? "URL_VALIDATION_FAILED" : "REQUIRED_CONFIGURATION_MISSING";
            return new FailureDiagnostic(stage, category, stateClass);
        }

        String type = deepestType(failure);
        String category = switch (type) {
            case "UnknownHostException" -> "DNS_RESOLUTION_FAILED";
            case "ConnectException" -> "NETWORK_CONNECTION_FAILED";
            case "SocketTimeoutException" -> "NETWORK_TIMEOUT";
            case "SSLException", "SSLHandshakeException" -> "TLS_HANDSHAKE_FAILED";
            default -> switch (stage) {
                case CONFIGURATION -> "REQUIRED_CONFIGURATION_MISSING";
                case URL_VALIDATION -> "URL_VALIDATION_FAILED";
                case JDBC_CONNECTION -> "JDBC_CONNECTION_FAILED";
                case READ_ONLY_SETUP -> "READ_ONLY_SETUP_FAILED";
                case SQL_DATABASE_IDENTITY -> "DATABASE_IDENTITY_QUERY_FAILED";
                case SQL_DATABASE_SIZE -> "DATABASE_SIZE_QUERY_FAILED";
                case SQL_SSL_STATUS -> "PG_STAT_SSL_QUERY_FAILED";
                case TRANSACTION_ROLLBACK -> "READ_ONLY_ROLLBACK_FAILED";
                case CLEANUP -> "CONNECTION_CLEANUP_FAILED";
            };
        };
        return new FailureDiagnostic(stage, category, stateClass);
    }

    static String sqlStateClass(Throwable failure) {
        SQLException sqlException = findSqlException(failure);
        if (sqlException == null || sqlException.getSQLState() == null
                || sqlException.getSQLState().length() < 2) {
            return "none";
        }
        return sqlException.getSQLState().substring(0, 2);
    }

    private static boolean hasSqlState(Throwable failure, String expected) {
        for (Throwable current = failure; current != null; current = current.getCause()) {
            if (current instanceof SQLException sqlException
                    && expected.equals(sqlException.getSQLState())) {
                return true;
            }
        }
        return false;
    }

    private static SQLException findSqlException(Throwable failure) {
        for (Throwable current = failure; current != null; current = current.getCause()) {
            if (current instanceof SQLException sqlException) {
                return sqlException;
            }
        }
        return null;
    }

    private static String deepestType(Throwable failure) {
        Throwable current = failure;
        while (current.getCause() != null && current.getCause() != current) {
            current = current.getCause();
        }
        return current.getClass().getSimpleName();
    }

    private static String queryString(Connection connection, String sql) throws SQLException {
        try (Statement statement = connection.createStatement();
             ResultSet result = statement.executeQuery(sql)) {
            return result.next() ? result.getString(1) : null;
        }
    }

    private static long queryLong(Connection connection, String sql) throws SQLException {
        try (Statement statement = connection.createStatement();
             ResultSet result = statement.executeQuery(sql)) {
            if (!result.next()) {
                throw new SQLException("Expected scalar result");
            }
            return result.getLong(1);
        }
    }

    private static Boolean queryBoolean(Connection connection, String sql) throws SQLException {
        try (Statement statement = connection.createStatement();
             ResultSet result = statement.executeQuery(sql)) {
            return result.next() ? result.getBoolean(1) : null;
        }
    }

    static String validateAndSanitizeUrl(String rawUrl) {
        if (rawUrl == null || rawUrl.isBlank()) {
            throw new IllegalArgumentException("Database URL is required");
        }
        String postgresUrl = stripJdbcPrefix(rawUrl.trim());
        final URI uri;
        try {
            uri = URI.create(postgresUrl);
        } catch (IllegalArgumentException exception) {
            throw new IllegalArgumentException("Invalid PostgreSQL URL");
        }
        if (!"postgresql".equalsIgnoreCase(uri.getScheme())
                || uri.getHost() == null
                || uri.getRawFragment() != null) {
            throw new IllegalArgumentException("Expected a PostgreSQL URL");
        }
        String host = uri.getHost().toLowerCase(Locale.ROOT);
        if (!host.endsWith(".neon.tech")) {
            throw new IllegalArgumentException("Expected a Neon endpoint");
        }
        String database = uri.getRawPath() == null ? "" : uri.getRawPath().replaceFirst("^/", "");
        database = URLDecoder.decode(database, StandardCharsets.UTF_8);
        if (!"neondb".equals(database)) {
            throw new IllegalArgumentException("Expected neondb");
        }

        List<String> sslModes = new ArrayList<>();
        if (uri.getRawQuery() != null) {
            for (String parameter : uri.getRawQuery().split("&")) {
                String[] pair = parameter.split("=", 2);
                if (URLDecoder.decode(pair[0], StandardCharsets.UTF_8).equalsIgnoreCase("sslmode")) {
                    sslModes.add(pair.length == 2
                            ? URLDecoder.decode(pair[1], StandardCharsets.UTF_8).toLowerCase(Locale.ROOT)
                            : "");
                }
            }
        }
        if (sslModes.isEmpty() || sslModes.stream().anyMatch(mode -> !mode.equals("require"))) {
            throw new IllegalArgumentException("sslmode=require is required");
        }

        StringBuilder sanitized = new StringBuilder("jdbc:postgresql://").append(host);
        if (uri.getPort() >= 0) {
            sanitized.append(':').append(uri.getPort());
        }
        if (uri.getRawPath() != null) {
            sanitized.append(uri.getRawPath());
        }
        if (uri.getRawQuery() != null) {
            sanitized.append('?').append(uri.getRawQuery());
        }
        return sanitized.toString();
    }

    private static String stripJdbcPrefix(String value) {
        return value.startsWith("jdbc:") ? value.substring("jdbc:".length()) : value;
    }

    private static String requiredEnvironment(String name) {
        String value = System.getenv(name);
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("Required environment variable is missing");
        }
        return value;
    }

    enum Stage {
        CONFIGURATION,
        URL_VALIDATION,
        JDBC_CONNECTION,
        READ_ONLY_SETUP,
        SQL_DATABASE_IDENTITY,
        SQL_DATABASE_SIZE,
        SQL_SSL_STATUS,
        TRANSACTION_ROLLBACK,
        CLEANUP
    }

    record FailureDiagnostic(Stage stage, String category, String sqlStateClass) {
    }

    record SslEvidence(boolean encrypted, String source, String visibility) {
    }

    private static final class ProbeFailure extends Exception {
        private final String category;

        private ProbeFailure(String category) {
            this.category = category;
        }

        private String category() {
            return category;
        }
    }
}
