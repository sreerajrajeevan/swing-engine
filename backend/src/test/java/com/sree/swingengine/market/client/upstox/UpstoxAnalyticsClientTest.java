package com.sree.swingengine.market.client.upstox;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.time.LocalDate;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.*;
import static org.springframework.test.web.client.response.MockRestResponseCreators.*;

class UpstoxAnalyticsClientTest {
    @Test
    void sendsOnlyGetWithBearerTokenAndEscapedIsinInstrumentKey() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        server.expect(method(HttpMethod.GET))
                .andExpect(requestTo("https://api.upstox.com/v3/historical-candle/NSE_EQ%7CINE002A01018/days/1/2025-01-02/2025-01-01"))
                .andExpect(header("Authorization", "Bearer test-token-never-log"))
                .andRespond(withSuccess("""
                        {"status":"success","data":{"candles":[
                          ["2025-01-01T00:00:00+05:30",100,103,98,101,500]
                        ]}}
                        """, org.springframework.http.MediaType.APPLICATION_JSON));

        var client = new UpstoxAnalyticsClient(builder, "test-token-never-log");
        var result = client.getDailyCandles("NSE_EQ|INE002A01018",
                LocalDate.parse("2025-01-01"), LocalDate.parse("2025-01-02"));
        assertEquals(1, result.size());
        server.verify();
    }

    @Test
    void rejectsUnsupportedInstrumentAndInvalidToken() {
        assertThrows(IllegalArgumentException.class,
                () -> new UpstoxAnalyticsClient(RestClient.builder(), " "));
        var client = new UpstoxAnalyticsClient(RestClient.builder(), "test-token");
        assertThrows(IllegalArgumentException.class, () -> client.getDailyCandles("RELIANCE",
                LocalDate.parse("2025-01-01"), LocalDate.parse("2025-01-02")));
    }

    @Test
    void suppressesUpstreamErrorBodyAndCredentialsFromSafeFailure() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        server.expect(anything())
                .andRespond(withStatus(org.springframework.http.HttpStatus.UNAUTHORIZED)
                        .body("test-token-never-log raw provider error"));
        var client = new UpstoxAnalyticsClient(builder, "test-token-never-log");
        var error = assertThrows(UpstoxAnalyticsClient.UpstoxRequestException.class, () ->
                client.getDailyCandles("NSE_EQ|INE002A01018",
                        LocalDate.parse("2025-01-01"), LocalDate.parse("2025-01-02")));
        assertEquals("HTTP_401", error.category());
        assertFalse(error.getMessage().contains("test-token"));
        assertFalse(error.getMessage().contains("raw provider error"));
        server.verify();
    }
}
