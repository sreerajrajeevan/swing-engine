package com.sree.swingengine.market.client.upstox;

import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.http.MediaType;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;
import org.springframework.web.util.UriComponentsBuilder;

import java.time.LocalDate;
import java.util.List;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * Read-only Upstox Analytics Token client for daily candle validation.
 *
 * <p>This adapter does not map candles to DailyPrice and has no database,
 * strategy, or order-management dependency.</p>
 */
public final class UpstoxAnalyticsClient {
    public static final String DEFAULT_BASE_URL = "https://api.upstox.com";
    private static final Pattern NSE_ISIN_INSTRUMENT =
            Pattern.compile("NSE_EQ\\|INE[A-Z0-9]{9,11}");
    private final RestClient restClient;
    private final String token;

    public UpstoxAnalyticsClient(RestClient.Builder builder, String token) {
        this(builder, token, DEFAULT_BASE_URL);
    }

    public UpstoxAnalyticsClient(RestClient.Builder builder, String token, String baseUrl) {
        this.token = requireToken(token);
        this.restClient = Objects.requireNonNull(builder, "builder")
                .baseUrl(Objects.requireNonNull(baseUrl, "baseUrl"))
                .build();
    }

    public List<UpstoxDailyCandle> getDailyCandles(
            String instrumentKey, LocalDate fromDate, LocalDate toDate) {
        if (instrumentKey == null || !NSE_ISIN_INSTRUMENT.matcher(instrumentKey).matches()) {
            throw new IllegalArgumentException("Instrument must be an NSE equity key containing an ISIN");
        }
        if (fromDate == null || toDate == null || fromDate.isAfter(toDate)) {
            throw new IllegalArgumentException("Invalid requested candle range");
        }

        var uri = UriComponentsBuilder.fromPath("/v3/historical-candle")
                .pathSegment(instrumentKey, "days", "1", toDate.toString(), fromDate.toString())
                .build()
                .encode()
                .toUri();
        try {
            JsonNode response = restClient.get()
                    .uri(uri)
                    .accept(MediaType.APPLICATION_JSON)
                    .header("Authorization", "Bearer " + token)
                    .retrieve()
                    .body(JsonNode.class);
            return UpstoxHistoricalCandleParser.parse(response, fromDate, toDate);
        } catch (RestClientResponseException ex) {
            // Deliberately suppress response bodies and exception messages, which may contain sensitive data.
            throw new UpstoxRequestException("HTTP_" + ex.getStatusCode().value(),
                    "Upstox historical candle request failed with HTTP " + ex.getStatusCode().value());
        } catch (RestClientException ex) {
            // Do not include transport exception details or request headers in logs/output.
            throw new UpstoxRequestException("TRANSPORT", "Upstox historical candle request failed (transport)");
        }
    }

    private static String requireToken(String value) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("UPSTOX_ANALYTICS_TOKEN is required");
        }
        return value.trim();
    }

    public static final class UpstoxRequestException extends RuntimeException {
        private final String category;

        public UpstoxRequestException(String category, String safeMessage) {
            super(safeMessage);
            this.category = category;
        }

        public String category() {
            return category;
        }
    }
}
