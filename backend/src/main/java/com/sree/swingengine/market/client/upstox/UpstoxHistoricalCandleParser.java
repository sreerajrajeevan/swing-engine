package com.sree.swingengine.market.client.upstox;

import com.fasterxml.jackson.databind.JsonNode;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Strict parser for Upstox Historical Candle V3 responses. Never fills missing sessions. */
public final class UpstoxHistoricalCandleParser {
    private UpstoxHistoricalCandleParser() {}

    public static List<UpstoxDailyCandle> parse(JsonNode response, LocalDate from, LocalDate to) {
        if (from == null || to == null || from.isAfter(to)) {
            throw new IllegalArgumentException("Invalid requested candle range");
        }
        if (response == null || !"success".equals(response.path("status").asText())) {
            throw new IllegalArgumentException("Upstox response status is not success");
        }
        JsonNode candles = response.path("data").path("candles");
        if (!candles.isArray()) {
            throw new IllegalArgumentException("Upstox response has no candle array");
        }

        List<UpstoxDailyCandle> parsed = new ArrayList<>();
        Set<LocalDate> dates = new HashSet<>();
        for (JsonNode row : candles) {
            if (!row.isArray() || row.size() < 6) {
                throw new IllegalArgumentException("Upstox candle has fewer than six documented fields");
            }
            LocalDate date = parseDate(row.get(0));
            if (date.isBefore(from) || date.isAfter(to)) {
                throw new IllegalArgumentException("Upstox candle is outside the requested range");
            }
            if (!dates.add(date)) {
                throw new IllegalArgumentException("Duplicate Upstox candle date");
            }

            BigDecimal open = decimal(row.get(1));
            BigDecimal high = decimal(row.get(2));
            BigDecimal low = decimal(row.get(3));
            BigDecimal close = decimal(row.get(4));
            long volume = volume(row.get(5));
            if (open.signum() <= 0 || high.signum() <= 0 || low.signum() <= 0 || close.signum() <= 0
                    || low.compareTo(open.min(close)) > 0 || high.compareTo(open.max(close)) < 0
                    || low.compareTo(high) > 0) {
                throw new IllegalArgumentException("Invalid Upstox OHLC geometry");
            }
            parsed.add(new UpstoxDailyCandle(date, open, high, low, close, volume));
        }
        parsed.sort(Comparator.comparing(UpstoxDailyCandle::date));
        return List.copyOf(parsed);
    }

    private static LocalDate parseDate(JsonNode node) {
        if (node == null || !node.isTextual()) {
            throw new IllegalArgumentException("Upstox candle timestamp is missing");
        }
        try {
            return OffsetDateTime.parse(node.asText()).toLocalDate();
        } catch (DateTimeParseException ex) {
            throw new IllegalArgumentException("Upstox candle timestamp is invalid");
        }
    }

    private static BigDecimal decimal(JsonNode node) {
        if (node == null || !(node.isNumber() || node.isTextual())) {
            throw new IllegalArgumentException("Upstox candle price is missing");
        }
        try {
            return new BigDecimal(node.asText());
        } catch (NumberFormatException ex) {
            throw new IllegalArgumentException("Upstox candle price is invalid");
        }
    }

    private static long volume(JsonNode node) {
        BigDecimal value = decimal(node);
        try {
            long volume = value.setScale(0, RoundingMode.UNNECESSARY).longValueExact();
            if (volume < 0) {
                throw new IllegalArgumentException("Upstox candle volume is negative");
            }
            return volume;
        } catch (ArithmeticException ex) {
            throw new IllegalArgumentException("Upstox candle volume is not a nonnegative integer");
        }
    }
}
