package com.sree.swingengine.market;

import com.sree.swingengine.entity.DailyIndicator;
import com.sree.swingengine.entity.Stock;
import com.sree.swingengine.market.enums.TrendDirection;
import com.sree.swingengine.market.indicator.DailyIndicatorBatchWriter;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.BatchPreparedStatementSetter;
import org.springframework.jdbc.core.JdbcTemplate;

import java.math.BigDecimal;
import java.sql.PreparedStatement;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

class DailyIndicatorBatchWriterTest {

    @Test
    void writesIndicatorHistoryAsConflictSafeJdbcBatch() throws Exception {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.batchUpdate(anyString(), any(BatchPreparedStatementSetter.class))).thenAnswer(invocation -> {
            String sql = invocation.getArgument(0);
            assertTrue(sql.contains("ON CONFLICT (stock_id, trading_date) DO NOTHING"));
            assertTrue(sql.contains("stochastick, stochasticd"));
            assertTrue(!sql.contains("stochastic_k") && !sql.contains("stochastic_d"));
            BatchPreparedStatementSetter setter = invocation.getArgument(1);
            assertEquals(2, setter.getBatchSize());
            PreparedStatement first = mock(PreparedStatement.class);
            PreparedStatement second = mock(PreparedStatement.class);
            setter.setValues(first, 0);
            setter.setValues(second, 1);
            verify(first).setLong(1, 7L);
            verify(first).setDate(2, java.sql.Date.valueOf(LocalDate.of(2026, 11, 5)));
            verify(first).setBigDecimal(3, new BigDecimal("100.0000"));
            verify(first).setBigDecimal(13, new BigDecimal("2.5000000000"));
            verify(first).setString(20, TrendDirection.BUY.name());
            verify(first).setBigDecimal(21, new BigDecimal("500"));
            verify(first).setTimestamp(eq(25), any(Timestamp.class));
            verify(first).setTimestamp(eq(26), any(Timestamp.class));
            return new int[]{1, 1};
        });

        Stock stock = Stock.builder().symbol("TEST").build();
        stock.setId(7L);
        DailyIndicator first = indicator(stock, LocalDate.of(2026, 11, 5));
        DailyIndicator second = indicator(stock, LocalDate.of(2026, 11, 6));

        new DailyIndicatorBatchWriter(jdbc).insertMissing(List.of(first, second));
    }

    @Test
    void rejectsUnpersistedStockAndDoesNotWrite() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        Stock stock = Stock.builder().symbol("TEST").build();
        assertThrows(IllegalArgumentException.class,
                () -> new DailyIndicatorBatchWriter(jdbc).insertMissing(List.of(indicator(stock, LocalDate.now()))));
        verifyNoInteractions(jdbc);
    }

    @Test
    void emptyRetryDoesNotIssueSql() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        new DailyIndicatorBatchWriter(jdbc).insertMissing(List.of());
        verifyNoInteractions(jdbc);
    }

    private static DailyIndicator indicator(Stock stock, LocalDate date) {
        return DailyIndicator.builder()
                .stock(stock)
                .tradingDate(date)
                .ema20(new BigDecimal("100.0000"))
                .atr14(new BigDecimal("2.5000000000"))
                .supertrendDirection(TrendDirection.BUY)
                .obv(new BigDecimal("500"))
                .build();
    }
}
