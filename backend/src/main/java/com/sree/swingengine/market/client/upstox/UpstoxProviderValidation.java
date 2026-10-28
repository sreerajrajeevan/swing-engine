package com.sree.swingengine.market.client.upstox;

import org.springframework.web.client.RestClient;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;

/** Manual, bounded provider probe. Makes GET requests only and never touches the application database. */
public final class UpstoxProviderValidation {
    private static final List<Sample> SAMPLES = List.of(
            new Sample("RELIANCE", "NSE_EQ|INE002A01018"),
            new Sample("TCS", "NSE_EQ|INE467B01029"),
            new Sample("INFY", "NSE_EQ|INE009A01021"),
            new Sample("HDFCBANK", "NSE_EQ|INE040A01034"),
            new Sample("SBIN", "NSE_EQ|INE062A01020"));

    private UpstoxProviderValidation() {}

    public static void main(String[] args) {
        if (args.length != 2) {
            throw new IllegalArgumentException("Provide fromDate and toDate as YYYY-MM-DD");
        }
        String token = System.getenv("UPSTOX_ANALYTICS_TOKEN");
        if (token == null || token.isBlank()) {
            throw new IllegalStateException("Missing required GitHub secret: UPSTOX_ANALYTICS_TOKEN");
        }

        LocalDate from = LocalDate.parse(args[0]);
        LocalDate to = LocalDate.parse(args[1]);
        LocalDate todayIst = LocalDate.now(ZoneId.of("Asia/Kolkata"));
        if (from.isAfter(to) || from.isAfter(to.minusYears(1))
                || to.isBefore(from.plusYears(1)) || from.isBefore(to.minusYears(10))
                || !to.isBefore(todayIst)) {
            throw new IllegalArgumentException(
                    "Use a 1-to-10-year historical range ending before today's IST date");
        }

        var client = new UpstoxAnalyticsClient(RestClient.builder(), token);
        int minimumRows = Integer.MAX_VALUE;
        System.out.println("Upstox provider validation: read-only historical daily OHLCV");
        System.out.println("Requested range: " + from + " through " + to + " (today excluded)");
        System.out.println("Adjustment basis and finality: not established by this probe");
        for (Sample sample : SAMPLES) {
            var candles = client.getDailyCandles(sample.instrumentKey(), from, to);
            minimumRows = Math.min(minimumRows, candles.size());
            if (candles.size() < 200) {
                throw new IllegalStateException("Fewer than 200 daily observations returned for " + sample.symbol());
            }
            System.out.printf("%s: %d candles, %s through %s%n",
                    sample.symbol(), candles.size(),
                    candles.getFirst().date(), candles.getLast().date());
        }
        System.out.println("Minimum sample coverage: " + minimumRows + " candles");
        System.out.println("RESULT: sample OHLCV endpoint and instrument-key checks completed.");
        System.out.println("NOT VERIFIED: complete universe coverage, unadjusted prices, finality, turnover, trade counts, corporate actions.");
    }

    private record Sample(String symbol, String instrumentKey) {}
}
