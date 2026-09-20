import com.sree.swingengine.analysis.common.AnalysisContext;
import com.sree.swingengine.analysis.risk.RiskAnalyzer;
import com.sree.swingengine.entity.DailyIndicator;
import com.sree.swingengine.entity.DailyPrice;
import java.nio.file.*;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.io.*;
import java.sql.*;
import java.time.LocalDate;
import java.util.*;

/** Opt-in, read-only historical audit. Never starts Spring or calls market services. */
class RiskHistoryValidation {
    public static void main(String[] args) throws Exception {
        if (args.length != 3) throw new IllegalArgumentException("Arguments: properties-file output.csv as-of-date");
        var properties = new Properties();
        try (var reader = Files.newBufferedReader(Path.of(args[0]))) { properties.load(reader); }
        var connectionProperties = new Properties();
        connectionProperties.setProperty("user", properties.getProperty("spring.datasource.username"));
        connectionProperties.setProperty("password", properties.getProperty("spring.datasource.password"));
        connectionProperties.setProperty("connectTimeout", "5");
        Class.forName("org.postgresql.Driver");
        var analyzer = new RiskAnalyzer();
        try (var db = DriverManager.getConnection(properties.getProperty("spring.datasource.url"), connectionProperties);
             var output = Files.newBufferedWriter(Path.of(args[1]))) {
            db.setReadOnly(true);
            db.setAutoCommit(false);
            try (var query = db.prepareStatement("""
                    select s.id, s.symbol, p.trading_date, p.open, p.high, p.low, p.close, i.atr14
                    from daily_price p join stocks s on s.id=p.stock_id
                    left join daily_indicator i on i.stock_id=p.stock_id and i.trading_date=p.trading_date
                    where p.trading_date <= ? order by s.id, p.trading_date
                    """)) {
                query.setObject(1, LocalDate.parse(args[2]));
                query.setFetchSize(1000);
                query.setQueryTimeout(120);
                output.write("symbol,date,close,atr_percent,expansion,max_gap,score,reason,open,stored_atr,recomputed_atr,daily_gap\n");
                try (var rows = query.executeQuery()) {
                    long stockId = Long.MIN_VALUE;
                    var prior = new ArrayList<DailyPrice>();
                    BigDecimal smoothed = BigDecimal.ZERO;
                    while (rows.next()) {
                        if (stockId != rows.getLong(1)) { prior.clear(); smoothed = BigDecimal.ZERO; stockId = rows.getLong(1); }
                        var date = rows.getObject(3, LocalDate.class);
                        var bar = DailyPrice.builder().tradingDate(date).open(rows.getBigDecimal(4))
                                .high(rows.getBigDecimal(5)).low(rows.getBigDecimal(6)).close(rows.getBigDecimal(7)).build();
                        var indicator = DailyIndicator.builder().tradingDate(date).atr14(rows.getBigDecimal(8)).build();
                        var tr = bar.getHigh().subtract(bar.getLow());
                        BigDecimal gap = null;
                        if (!prior.isEmpty()) {
                            var previousClose = prior.getLast().getClose();
                            tr = tr.max(bar.getHigh().subtract(previousClose).abs()).max(bar.getLow().subtract(previousClose).abs());
                            if (previousClose.signum() > 0) gap = bar.getOpen().subtract(previousClose)
                                    .multiply(BigDecimal.valueOf(100)).divide(previousClose, 10, RoundingMode.HALF_UP);
                        }
                        smoothed = prior.size() < 14 ? smoothed.add(tr)
                                : smoothed.subtract(smoothed.divide(BigDecimal.valueOf(14), 10, RoundingMode.HALF_UP)).add(tr);
                        var referenceAtr = prior.size() < 13 ? null : smoothed.divide(BigDecimal.valueOf(14), 10, RoundingMode.HALF_UP);
                        // Strict prefix: no future prices or indicators enter the context.
                        var result = analyzer.analyze(AnalysisContext.builder().currentPrice(bar)
                                .currentIndicator(indicator).priceHistory(prior).build());
                        output.write(csv(rows.getString(2)) + "," + date + "," + bar.getClose() + ","
                                + value(result.getAtrPercent()) + "," + value(result.getRangeExpansionRatio()) + ","
                                + value(result.getMaximumGapPercent()) + "," + value(result.getScore()) + ","
                                + csv(result.getScore() == null ? String.join("; ", result.getReasons()) : "") + ","
                                + bar.getOpen() + "," + value(indicator.getAtr14()) + "," + value(referenceAtr) + "," + value(gap) + "\n");
                        prior.add(bar);
                    }
                }
            } finally { db.rollback(); }
        }
    }
    private static String value(Object value) { return value == null ? "" : value.toString(); }
    private static String csv(String value) { return "\"" + value.replace("\"", "\"\"") + "\""; }
}
