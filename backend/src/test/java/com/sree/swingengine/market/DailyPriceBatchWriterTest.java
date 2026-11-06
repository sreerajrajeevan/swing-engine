package com.sree.swingengine.market;

import com.sree.swingengine.entity.DailyPrice;
import com.sree.swingengine.entity.Stock;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.BatchPreparedStatementSetter;
import org.springframework.jdbc.core.JdbcTemplate;

import java.math.BigDecimal;
import java.sql.PreparedStatement;
import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

class DailyPriceBatchWriterTest {

    @Test
    @SuppressWarnings("unchecked")
    void appendsValidatedPricesWithConflictSafeBatchInsert() throws Exception {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.batchUpdate(anyString(), any(BatchPreparedStatementSetter.class))).thenAnswer(invocation -> {
            String sql = invocation.getArgument(0);
            assertEquals(true, sql.contains("ON CONFLICT (stock_id, trading_date) DO NOTHING"));
            BatchPreparedStatementSetter setter = invocation.getArgument(1);
            assertEquals(2, setter.getBatchSize());
            PreparedStatement first = mock(PreparedStatement.class);
            PreparedStatement second = mock(PreparedStatement.class);
            setter.setValues(first, 0);
            setter.setValues(second, 1);
            verify(first).setLong(1, 7L);
            verify(first).setDate(2, java.sql.Date.valueOf(LocalDate.of(2026, 11, 5)));
            verify(first).setBigDecimal(3, new BigDecimal("100.0000"));
            verify(first).setLong(7, 1500L);
            return new int[]{1, 1};
        });

        Stock stock = Stock.builder().symbol("TEST").build();
        stock.setId(7L);
        DailyPrice first = price(stock, LocalDate.of(2026, 11, 5));
        DailyPrice second = price(stock, LocalDate.of(2026, 11, 6));

        assertEquals(2, new DailyPriceBatchWriter(jdbc).append(stock, List.of(first, second)));
    }

    @Test
    void rejectsUnpersistedStockAndDoesNotWrite() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        Stock stock = Stock.builder().symbol("TEST").build();
        assertThrows(IllegalArgumentException.class,
                () -> new DailyPriceBatchWriter(jdbc).append(stock, List.of(price(stock, LocalDate.now()))));
        verifyNoInteractions(jdbc);
    }

    @Test
    void emptyRetryDoesNotIssueSql() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        Stock stock = Stock.builder().symbol("TEST").build();
        assertEquals(0, new DailyPriceBatchWriter(jdbc).append(stock, List.of()));
        verifyNoInteractions(jdbc);
    }

    private static DailyPrice price(Stock stock, LocalDate date) {
        return DailyPrice.builder()
                .stock(stock)
                .tradingDate(date)
                .open(new BigDecimal("100.0000"))
                .high(new BigDecimal("102.0000"))
                .low(new BigDecimal("99.0000"))
                .close(new BigDecimal("101.0000"))
                .volume(1500L)
                .build();
    }
}
