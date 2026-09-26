package com.sree.swingengine.market.integrity;

import com.sree.swingengine.entity.DailyIndicator;
import com.sree.swingengine.entity.DailyPrice;
import com.sree.swingengine.market.indicator.IndicatorHistoryCalculator;
import com.sree.swingengine.repository.DailyIndicatorRepository;
import com.sree.swingengine.repository.DailyPriceRepository;
import com.sree.swingengine.repository.StockRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

@Service
public class AuthoritativeDataRepairService {
    public static final String RESOURCE = "/market-data/authoritative-price-repairs.csv";
    private final StockRepository stocks;
    private final DailyPriceRepository prices;
    private final DailyIndicatorRepository indicators;
    private final IndicatorHistoryCalculator calculator;

    public AuthoritativeDataRepairService(StockRepository stocks, DailyPriceRepository prices,
            DailyIndicatorRepository indicators, IndicatorHistoryCalculator calculator) {
        this.stocks = stocks; this.prices = prices; this.indicators = indicators; this.calculator = calculator;
    }

    public record Result(int repairsDeclared, int priceRowsChanged, int indicatorRowsChanged) {}
    record Repair(String symbol, LocalDate date, BigDecimal beforeOpen, BigDecimal beforeHigh,
                  BigDecimal beforeLow, BigDecimal beforeClose, long beforeVolume,
                  BigDecimal afterOpen, BigDecimal afterHigh, BigDecimal afterLow,
                  BigDecimal afterClose, long afterVolume, String source) {}

    @Transactional
    public Result apply() {
        return apply(loadRepairs());
    }

    Result apply(List<Repair> repairs) {
        int priceChanges = 0, indicatorChanges = 0;
        var grouped = repairs.stream().collect(java.util.stream.Collectors.groupingBy(
                Repair::symbol, java.util.TreeMap::new, java.util.stream.Collectors.toList()));
        for (var entry : grouped.entrySet()) {
            var stock = stocks.findBySymbol(entry.getKey()).orElseThrow(
                    () -> new IllegalStateException("Repair stock missing: " + entry.getKey()));
            LocalDate earliest = null;
            for (var repair : entry.getValue()) {
                var target = prices.findByStockAndTradingDate(stock, repair.date()).orElseThrow(
                        () -> new IllegalStateException("Repair price missing: " + repair.symbol() + " " + repair.date()));
                if (matchesBefore(target, repair)) {
                    setAfter(target, repair); prices.save(target); priceChanges++;
                } else if (!matchesAfter(target, repair)) {
                    throw new IllegalStateException("Stored row matches neither audited before nor official after state: "
                            + repair.symbol() + " " + repair.date());
                }
                if (earliest == null || repair.date().isBefore(earliest)) earliest = repair.date();
            }
            var calculated = calculator.calculate(stock, prices.findByStockOrderByTradingDateAsc(stock));
            var persisted = indicators.findByStockOrderByTradingDateAsc(stock).stream()
                    .collect(java.util.stream.Collectors.toMap(DailyIndicator::getTradingDate, row -> row));
            var changed = new ArrayList<DailyIndicator>();
            for (var expected : calculated) {
                if (expected.getTradingDate().isBefore(earliest)) continue;
                var actual = persisted.get(expected.getTradingDate());
                if (actual == null) throw new IllegalStateException("Indicator row missing on " + expected.getTradingDate());
                normalizePersistenceScale(expected);
                if (copyIfDifferent(actual, expected)) changed.add(actual);
            }
            if (!changed.isEmpty()) indicators.saveAll(changed);
            indicatorChanges += changed.size();
        }
        return new Result(repairs.size(), priceChanges, indicatorChanges);
    }

    private static boolean matchesBefore(DailyPrice row, Repair r) {
        return same(row.getOpen(), r.beforeOpen()) && same(row.getHigh(), r.beforeHigh())
                && same(row.getLow(), r.beforeLow()) && same(row.getClose(), r.beforeClose())
                && row.getVolume() == r.beforeVolume();
    }
    private static boolean matchesAfter(DailyPrice row, Repair r) {
        return same(row.getOpen(), r.afterOpen()) && same(row.getHigh(), r.afterHigh())
                && same(row.getLow(), r.afterLow()) && same(row.getClose(), r.afterClose())
                && row.getVolume() == r.afterVolume();
    }
    private static void setAfter(DailyPrice row, Repair r) {
        row.setOpen(r.afterOpen()); row.setHigh(r.afterHigh()); row.setLow(r.afterLow());
        row.setClose(r.afterClose()); row.setVolume(r.afterVolume());
    }
    private static boolean same(BigDecimal first, BigDecimal second) {
        return first == null ? second == null : second != null && first.compareTo(second) == 0;
    }

    private static BigDecimal scale(BigDecimal value, int digits) {
        return value == null ? null : value.setScale(digits, RoundingMode.HALF_UP);
    }

    private static void normalizePersistenceScale(DailyIndicator row) {
        row.setEma20(scale(row.getEma20(),4));row.setEma50(scale(row.getEma50(),4));
        row.setEma200(scale(row.getEma200(),4));row.setRsi14(scale(row.getRsi14(),4));
        row.setMacd(scale(row.getMacd(),4));row.setMacdSignal(scale(row.getMacdSignal(),4));
        row.setMacdHistogram(scale(row.getMacdHistogram(),4));row.setAdx(scale(row.getAdx(),4));
        row.setPlusDi(scale(row.getPlusDi(),4));row.setMinusDi(scale(row.getMinusDi(),4));
        row.setAtr14(scale(row.getAtr14(),10));row.setBbUpper(scale(row.getBbUpper(),10));
        row.setBbMiddle(scale(row.getBbMiddle(),10));row.setBbLower(scale(row.getBbLower(),10));
        row.setStochasticK(scale(row.getStochasticK(),10));row.setStochasticD(scale(row.getStochasticD(),10));
        row.setSupertrend(scale(row.getSupertrend(),8));row.setObv(scale(row.getObv(),0));
        row.setMfi(scale(row.getMfi(),2));row.setVolumeSma20(scale(row.getVolumeSma20(),2));
        row.setRelativeVolume(scale(row.getRelativeVolume(),4));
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
        a.setEma20(e.getEma20());a.setEma50(e.getEma50());a.setEma200(e.getEma200());a.setRsi14(e.getRsi14());
        a.setMacd(e.getMacd());a.setMacdSignal(e.getMacdSignal());a.setMacdHistogram(e.getMacdHistogram());
        a.setAdx(e.getAdx());a.setPlusDi(e.getPlusDi());a.setMinusDi(e.getMinusDi());a.setAtr14(e.getAtr14());
        a.setBbUpper(e.getBbUpper());a.setBbMiddle(e.getBbMiddle());a.setBbLower(e.getBbLower());
        a.setStochasticK(e.getStochasticK());a.setStochasticD(e.getStochasticD());a.setSupertrend(e.getSupertrend());
        a.setSupertrendDirection(e.getSupertrendDirection());a.setObv(e.getObv());a.setMfi(e.getMfi());
        a.setVolumeSma20(e.getVolumeSma20());a.setRelativeVolume(e.getRelativeVolume());return true;
    }

    private static List<Repair> loadRepairs() {
        try (var input = AuthoritativeDataRepairService.class.getResourceAsStream(RESOURCE)) {
            if (input == null) throw new IllegalStateException("Missing repair resource " + RESOURCE);
            try (var reader = new BufferedReader(new InputStreamReader(input))) {
                reader.readLine(); var rows = new ArrayList<Repair>(); String line;
                while ((line = reader.readLine()) != null) {
                    if (line.isBlank()) continue; var f=line.split(",",14);
                    if (f.length!=14) throw new IllegalStateException("Malformed repair row");
                    rows.add(new Repair(f[0],LocalDate.parse(f[1]),new BigDecimal(f[2]),new BigDecimal(f[3]),
                            new BigDecimal(f[4]),new BigDecimal(f[5]),Long.parseLong(f[6]),new BigDecimal(f[7]),
                            new BigDecimal(f[8]),new BigDecimal(f[9]),new BigDecimal(f[10]),Long.parseLong(f[11]),f[12]));
                }
                return List.copyOf(rows);
            }
        } catch (Exception e) { throw new IllegalStateException("Cannot load authoritative repairs",e); }
    }
}
