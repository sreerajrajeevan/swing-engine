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
        try {
            String rawUrl = requiredEnvironment("PAPER_BOOTSTRAP_DB_URL");
            String username = requiredEnvironment("PAPER_BOOTSTRAP_DB_USERNAME");
            String password = requiredEnvironment("PAPER_BOOTSTRAP_DB_PASSWORD");
            String jdbcUrl = validateAndSanitizeUrl(rawUrl);

            try (Connection connection = DriverManager.getConnection(jdbcUrl, username, password)) {
                connection.setReadOnly(true);
                connection.setAutoCommit(false);
                try (Statement statement = connection.createStatement();
                     ResultSet result = statement.executeQuery("""
                             SELECT current_database(),
                                    pg_database_size(current_database()),
                                    COALESCE((SELECT ssl FROM pg_stat_ssl
                                              WHERE pid = pg_backend_pid()), FALSE)
                             """)) {
                    if (!result.next()) {
                        throw new SQLException("No connection status row");
                    }
                    String database = result.getString(1);
                    long sizeBytes = result.getLong(2);
                    boolean ssl = result.getBoolean(3);
                    if (!"neondb".equals(database) || !ssl || result.next()) {
                        throw new SQLException("Configured database or SSL verification failed");
                    }

                    System.out.println("NEON_CONNECTION=PASS");
                    System.out.println("database=neondb");
                    System.out.println("ssl=true");
                    System.out.println("logical_database_bytes=" + sizeBytes);
                    System.out.printf(Locale.ROOT, "logical_database_mib=%.2f%n",
                            sizeBytes / (1024.0 * 1024.0));
                    System.out.println("endpoint_host=" + URI.create(stripJdbcPrefix(rawUrl)).getHost());
                    System.out.println("branch_name=not exposed by standard PostgreSQL session; compare endpoint host with Neon Console production connection details");
                } finally {
                    connection.rollback();
                }
            }
        } catch (Exception exception) {
            System.err.println("NEON_CONNECTION=FAIL (connection details and credentials redacted)");
            System.err.println("NEON_FAILURE_CATEGORY=" + failureCategory(exception));
            System.exit(1);
        }
    }

    static String failureCategory(Throwable failure) {
        for (Throwable current = failure; current != null; current = current.getCause()) {
            if (current instanceof SQLException sqlException) {
                String sqlState = sqlException.getSQLState();
                if (sqlState != null && sqlState.startsWith("28")) {
                    return "DATABASE_AUTHENTICATION_OR_AUTHORIZATION";
                }
                if (sqlState != null && sqlState.startsWith("08")) {
                    return "DATABASE_CONNECTION_OR_TLS";
                }
            }
            String type = current.getClass().getSimpleName();
            if ("UnknownHostException".equals(type)) {
                return "DNS_RESOLUTION";
            }
            if ("ConnectException".equals(type)) {
                return "NETWORK_CONNECTION";
            }
            if ("SocketTimeoutException".equals(type)) {
                return "NETWORK_TIMEOUT";
            }
            if ("SSLException".equals(type) || "SSLHandshakeException".equals(type)) {
                return "TLS_HANDSHAKE";
            }
            if (current instanceof IllegalArgumentException) {
                return "LOCAL_CONFIGURATION";
            }
        }
        return "CONNECTION_CHECK_FAILED";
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
}
