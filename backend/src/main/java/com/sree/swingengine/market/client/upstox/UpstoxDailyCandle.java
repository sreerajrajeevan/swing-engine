package com.sree.swingengine.market.client.upstox;

import java.math.BigDecimal;
import java.time.LocalDate;

/**
 * Read-only Upstox daily OHLCV value object.
 *
 * <p>It intentionally contains no turnover, trade count, corporate-action,
 * adjustment-basis, or persistence fields because the historical candle API
 * does not establish those values.</p>
 */
public record UpstoxDailyCandle(
        LocalDate date,
        BigDecimal open,
        BigDecimal high,
        BigDecimal low,
        BigDecimal close,
        long volume) {
}
