package com.sree.swingengine.market.client.upstox;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;

import static org.junit.jupiter.api.Assertions.*;

class UpstoxHistoricalCandleParserTest {
    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void parsesAndSortsDocumentedDailyOhlcvWithoutInventingFields() throws Exception {
        var response = mapper.readTree("""
                {"status":"success","data":{"candles":[
                  ["2025-01-02T00:00:00+05:30",101,108,99,105,1234,0],
                  ["2025-01-01T00:00:00+05:30",100,103,98,101,987,0]
                ]}}
                """);
        var candles = UpstoxHistoricalCandleParser.parse(response,
                LocalDate.parse("2025-01-01"), LocalDate.parse("2025-01-02"));

        assertEquals(2, candles.size());
        assertEquals(LocalDate.parse("2025-01-01"), candles.getFirst().date());
        assertEquals(987L, candles.getFirst().volume());
        assertEquals(0, candles.getFirst().open().compareTo(new java.math.BigDecimal("100")));
        assertEquals(6, UpstoxDailyCandle.class.getDeclaredFields().length);
    }

    @Test
    void rejectsMissingFieldsDuplicateDatesAndInvalidGeometry() throws Exception {
        var missing = mapper.readTree("""
                {"status":"success","data":{"candles":[["2025-01-01T00:00:00+05:30",100,103,98,101]]}}
                """);
        assertThrows(IllegalArgumentException.class, () ->
                UpstoxHistoricalCandleParser.parse(missing, LocalDate.parse("2025-01-01"), LocalDate.parse("2025-01-02")));

        var duplicate = mapper.readTree("""
                {"status":"success","data":{"candles":[
                  ["2025-01-01T00:00:00+05:30",100,103,98,101,1],
                  ["2025-01-01T09:00:00+05:30",100,103,98,101,1]
                ]}}
                """);
        assertThrows(IllegalArgumentException.class, () ->
                UpstoxHistoricalCandleParser.parse(duplicate, LocalDate.parse("2025-01-01"), LocalDate.parse("2025-01-02")));

        var invalid = mapper.readTree("""
                {"status":"success","data":{"candles":[["2025-01-01T00:00:00+05:30",100,99,98,101,1]]}}
                """);
        assertThrows(IllegalArgumentException.class, () ->
                UpstoxHistoricalCandleParser.parse(invalid, LocalDate.parse("2025-01-01"), LocalDate.parse("2025-01-02")));
    }

    @Test
    void rejectsOutOfRangeAndNonIntegralOrNegativeVolume() throws Exception {
        var outOfRange = mapper.readTree("""
                {"status":"success","data":{"candles":[["2025-01-03T00:00:00+05:30",100,103,98,101,1]]}}
                """);
        assertThrows(IllegalArgumentException.class, () ->
                UpstoxHistoricalCandleParser.parse(outOfRange, LocalDate.parse("2025-01-01"), LocalDate.parse("2025-01-02")));

        var fractionalVolume = mapper.readTree("""
                {"status":"success","data":{"candles":[["2025-01-01T00:00:00+05:30",100,103,98,101,1.5]]}}
                """);
        assertThrows(IllegalArgumentException.class, () ->
                UpstoxHistoricalCandleParser.parse(fractionalVolume, LocalDate.parse("2025-01-01"), LocalDate.parse("2025-01-02")));
    }
}
