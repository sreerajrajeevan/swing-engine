package com.sree.swingengine.market;

import com.sree.swingengine.entity.DailyPrice;
import com.sree.swingengine.entity.Stock;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.BatchPreparedStatementSetter;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;

/**
 * Append-only bulk persistence for provider candles. The database unique key is
 * the final idempotency guard so a retry can never replace an existing price.
 */
@Repository
@RequiredArgsConstructor
public class DailyPriceBatchWriter {
    private static final String INSERT_SQL = """
            INSERT INTO daily_price
                (stock_id, trading_date, open, high, low, close, volume, created_at, updated_at)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
            ON CONFLICT (stock_id, trading_date) DO NOTHING
            """;

    private final JdbcTemplate jdbcTemplate;

    @Transactional
    public int append(Stock stock, List<DailyPrice> prices) {
        if (prices == null || prices.isEmpty()) {
            return 0;
        }
        if (stock.getId() == null) {
            throw new IllegalArgumentException("Persisted stock identity is required for price append");
        }
        LocalDateTime importedAt = LocalDateTime.now(ZoneOffset.UTC);
        int[] outcomes = jdbcTemplate.batchUpdate(INSERT_SQL, new BatchPreparedStatementSetter() {
            @Override
            public void setValues(PreparedStatement ps, int index) throws SQLException {
                DailyPrice price = prices.get(index);
                ps.setLong(1, stock.getId());
                ps.setDate(2, Date.valueOf(price.getTradingDate()));
                ps.setBigDecimal(3, price.getOpen());
                ps.setBigDecimal(4, price.getHigh());
                ps.setBigDecimal(5, price.getLow());
                ps.setBigDecimal(6, price.getClose());
                ps.setLong(7, price.getVolume());
                ps.setTimestamp(8, Timestamp.valueOf(importedAt));
                ps.setTimestamp(9, Timestamp.valueOf(importedAt));
            }

            @Override
            public int getBatchSize() {
                return prices.size();
            }
        });
        int appended = 0;
        for (int outcome : outcomes) {
            if (outcome > 0) {
                appended += outcome;
            }
        }
        return appended;
    }
}
