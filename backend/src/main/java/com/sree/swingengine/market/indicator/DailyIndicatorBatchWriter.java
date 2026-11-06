package com.sree.swingengine.market.indicator;

import com.sree.swingengine.entity.DailyIndicator;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.BatchPreparedStatementSetter;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Types;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.List;

/**
 * Persists a stock's calculated indicator history in one JDBC batch.
 * The unique stock/date key makes retries safe without overwriting existing rows.
 */
@Repository
@RequiredArgsConstructor
public class DailyIndicatorBatchWriter {
    private static final String INSERT_SQL = """
            INSERT INTO daily_indicator (
                stock_id, trading_date, ema20, ema50, ema200, rsi14, macd, macd_signal,
                macd_histogram, adx, plus_di, minus_di, atr14, bb_upper, bb_middle, bb_lower,
                stochastic_k, stochastic_d, supertrend, supertrend_direction, obv, mfi,
                volume_sma20, relative_volume, created_at, updated_at
            ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            ON CONFLICT (stock_id, trading_date) DO NOTHING
            """;

    private final JdbcTemplate jdbcTemplate;

    @Transactional
    public void insertMissing(List<DailyIndicator> indicators) {
        if (indicators == null || indicators.isEmpty()) {
            return;
        }
        for (DailyIndicator indicator : indicators) {
            if (indicator == null || indicator.getStock() == null || indicator.getStock().getId() == null
                    || indicator.getTradingDate() == null) {
                throw new IllegalArgumentException("Persisted stock and trading date are required for indicators");
            }
        }
        LocalDateTime persistedAt = LocalDateTime.now();
        jdbcTemplate.batchUpdate(INSERT_SQL, new BatchPreparedStatementSetter() {
            @Override
            public void setValues(PreparedStatement statement, int index) throws SQLException {
                DailyIndicator indicator = indicators.get(index);
                statement.setLong(1, indicator.getStock().getId());
                statement.setDate(2, java.sql.Date.valueOf(indicator.getTradingDate()));
                statement.setBigDecimal(3, indicator.getEma20());
                statement.setBigDecimal(4, indicator.getEma50());
                statement.setBigDecimal(5, indicator.getEma200());
                statement.setBigDecimal(6, indicator.getRsi14());
                statement.setBigDecimal(7, indicator.getMacd());
                statement.setBigDecimal(8, indicator.getMacdSignal());
                statement.setBigDecimal(9, indicator.getMacdHistogram());
                statement.setBigDecimal(10, indicator.getAdx());
                statement.setBigDecimal(11, indicator.getPlusDi());
                statement.setBigDecimal(12, indicator.getMinusDi());
                statement.setBigDecimal(13, indicator.getAtr14());
                statement.setBigDecimal(14, indicator.getBbUpper());
                statement.setBigDecimal(15, indicator.getBbMiddle());
                statement.setBigDecimal(16, indicator.getBbLower());
                statement.setBigDecimal(17, indicator.getStochasticK());
                statement.setBigDecimal(18, indicator.getStochasticD());
                statement.setBigDecimal(19, indicator.getSupertrend());
                if (indicator.getSupertrendDirection() == null) {
                    statement.setNull(20, Types.VARCHAR);
                } else {
                    statement.setString(20, indicator.getSupertrendDirection().name());
                }
                statement.setBigDecimal(21, indicator.getObv());
                statement.setBigDecimal(22, indicator.getMfi());
                statement.setBigDecimal(23, indicator.getVolumeSma20());
                statement.setBigDecimal(24, indicator.getRelativeVolume());
                statement.setTimestamp(25, Timestamp.valueOf(persistedAt));
                statement.setTimestamp(26, Timestamp.valueOf(persistedAt));
            }

            @Override
            public int getBatchSize() {
                return indicators.size();
            }
        });
    }

    static String insertSqlForTest() {
        return INSERT_SQL;
    }
}
