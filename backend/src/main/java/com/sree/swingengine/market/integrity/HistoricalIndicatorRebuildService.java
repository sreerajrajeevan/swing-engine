package com.sree.swingengine.market.integrity;

import com.sree.swingengine.entity.DailyIndicator;
import com.sree.swingengine.entity.Stock;
import com.sree.swingengine.market.indicator.IndicatorHistoryCalculator;
import com.sree.swingengine.repository.DailyIndicatorRepository;
import com.sree.swingengine.repository.DailyPriceRepository;
import com.sree.swingengine.repository.StockRepository;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;

/** Rebuilds only symbols whose price history intersects an explicitly backfilled range. */
@Service
public class HistoricalIndicatorRebuildService {
    private final StockRepository stocks;
    private final DailyPriceRepository prices;
    private final DailyIndicatorRepository indicators;
    private final IndicatorHistoryCalculator calculator;

    public HistoricalIndicatorRebuildService(StockRepository stocks, DailyPriceRepository prices,
            DailyIndicatorRepository indicators, IndicatorHistoryCalculator calculator) {
        this.stocks = stocks; this.prices = prices; this.indicators = indicators; this.calculator = calculator;
    }

    public record Result(int symbolsConsidered, int symbolsRebuilt, int rowsInserted, int rowsUpdated,
                         int failed, java.util.List<String> failures) {}

    public Result rebuild(LocalDate from, LocalDate to) {
        return rebuild(from, to, null);
    }

    /** Explicit end prevents touching sealed research partitions and prospective stored indicators. */
    public Result rebuild(LocalDate from, LocalDate to, LocalDate through) {
        if (from == null || to == null || to.isBefore(from) || (through != null && through.isBefore(to)))
            throw new IllegalArgumentException("Ordered backfill and rebuild bounds required");
        int considered = 0, rebuilt = 0, inserted = 0, updated = 0, failed = 0;
        var failures = new ArrayList<String>();
        var universe = stocks.findAll().stream().sorted(Comparator.comparing(Stock::getSymbol)).toList();
        for (var stock : universe) {
            var source = prices.findByStockOrderByTradingDateAsc(stock).stream()
                    .filter(p -> through == null || !p.getTradingDate().isAfter(through)).toList();
            var earliest = source.stream().map(p -> p.getTradingDate())
                    .filter(d -> !d.isBefore(from) && !d.isAfter(to)).min(LocalDate::compareTo).orElse(null);
            if (earliest == null) continue;
            considered++;
            try {
                var actual = new HashMap<LocalDate, DailyIndicator>();
                for (var row : indicators.findByStockOrderByTradingDateAsc(stock)) {
                    if (through != null && row.getTradingDate().isAfter(through)) continue;
                    if (actual.put(row.getTradingDate(), row) != null)
                        throw new IllegalStateException("duplicate indicator date " + row.getTradingDate());
                }
                var changed = new ArrayList<DailyIndicator>();
                int stockInserted = 0, stockUpdated = 0;
                for (var expected : calculator.calculate(stock, source)) {
                    if (expected.getTradingDate().isBefore(earliest) || (through != null && expected.getTradingDate().isAfter(through))) continue;
                    normalize(expected);
                    var stored = actual.get(expected.getTradingDate());
                    if (stored == null) { changed.add(expected); stockInserted++; }
                    else if (copyIfDifferent(stored, expected)) { changed.add(stored); stockUpdated++; }
                }
                if (!changed.isEmpty()) indicators.saveAll(changed);
                inserted += stockInserted; updated += stockUpdated; rebuilt++;
                System.out.printf("HISTORICAL_INDICATOR %s inserted=%d updated=%d%n",
                        stock.getSymbol(), stockInserted, stockUpdated);
            } catch (RuntimeException error) {
                failed++; failures.add(stock.getSymbol() + ": " + error.getMessage());
            }
        }
        return new Result(considered, rebuilt, inserted, updated, failed, java.util.List.copyOf(failures));
    }

    private static BigDecimal scale(BigDecimal value, int digits) {
        return value == null ? null : value.setScale(digits, RoundingMode.HALF_UP);
    }
    private static void normalize(DailyIndicator row) {
        row.setEma20(scale(row.getEma20(),4)); row.setEma50(scale(row.getEma50(),4));
        row.setEma200(scale(row.getEma200(),4)); row.setRsi14(scale(row.getRsi14(),4));
        row.setMacd(scale(row.getMacd(),4)); row.setMacdSignal(scale(row.getMacdSignal(),4));
        row.setMacdHistogram(scale(row.getMacdHistogram(),4)); row.setAdx(scale(row.getAdx(),4));
        row.setPlusDi(scale(row.getPlusDi(),4)); row.setMinusDi(scale(row.getMinusDi(),4));
        row.setAtr14(scale(row.getAtr14(),10)); row.setBbUpper(scale(row.getBbUpper(),10));
        row.setBbMiddle(scale(row.getBbMiddle(),10)); row.setBbLower(scale(row.getBbLower(),10));
        row.setStochasticK(scale(row.getStochasticK(),10)); row.setStochasticD(scale(row.getStochasticD(),10));
        row.setSupertrend(scale(row.getSupertrend(),8)); row.setObv(scale(row.getObv(),0));
        row.setMfi(scale(row.getMfi(),2)); row.setVolumeSma20(scale(row.getVolumeSma20(),2));
        row.setRelativeVolume(scale(row.getRelativeVolume(),4));
    }
    private static boolean same(BigDecimal first, BigDecimal second) {
        return first == null ? second == null : second != null && first.compareTo(second) == 0;
    }
    private static boolean copyIfDifferent(DailyIndicator a, DailyIndicator e) {
        boolean changed = !same(a.getEma20(),e.getEma20()) || !same(a.getEma50(),e.getEma50())
                || !same(a.getEma200(),e.getEma200()) || !same(a.getRsi14(),e.getRsi14())
                || !same(a.getMacd(),e.getMacd()) || !same(a.getMacdSignal(),e.getMacdSignal())
                || !same(a.getMacdHistogram(),e.getMacdHistogram()) || !same(a.getAdx(),e.getAdx())
                || !same(a.getPlusDi(),e.getPlusDi()) || !same(a.getMinusDi(),e.getMinusDi())
                || !same(a.getAtr14(),e.getAtr14()) || !same(a.getBbUpper(),e.getBbUpper())
                || !same(a.getBbMiddle(),e.getBbMiddle()) || !same(a.getBbLower(),e.getBbLower())
                || !same(a.getStochasticK(),e.getStochasticK()) || !same(a.getStochasticD(),e.getStochasticD())
                || !same(a.getSupertrend(),e.getSupertrend()) || a.getSupertrendDirection()!=e.getSupertrendDirection()
                || !same(a.getObv(),e.getObv()) || !same(a.getMfi(),e.getMfi())
                || !same(a.getVolumeSma20(),e.getVolumeSma20()) || !same(a.getRelativeVolume(),e.getRelativeVolume());
        if (!changed) return false;
        a.setEma20(e.getEma20()); a.setEma50(e.getEma50()); a.setEma200(e.getEma200()); a.setRsi14(e.getRsi14());
        a.setMacd(e.getMacd()); a.setMacdSignal(e.getMacdSignal()); a.setMacdHistogram(e.getMacdHistogram());
        a.setAdx(e.getAdx()); a.setPlusDi(e.getPlusDi()); a.setMinusDi(e.getMinusDi()); a.setAtr14(e.getAtr14());
        a.setBbUpper(e.getBbUpper()); a.setBbMiddle(e.getBbMiddle()); a.setBbLower(e.getBbLower());
        a.setStochasticK(e.getStochasticK()); a.setStochasticD(e.getStochasticD()); a.setSupertrend(e.getSupertrend());
        a.setSupertrendDirection(e.getSupertrendDirection()); a.setObv(e.getObv()); a.setMfi(e.getMfi());
        a.setVolumeSma20(e.getVolumeSma20()); a.setRelativeVolume(e.getRelativeVolume()); return true;
    }
}
