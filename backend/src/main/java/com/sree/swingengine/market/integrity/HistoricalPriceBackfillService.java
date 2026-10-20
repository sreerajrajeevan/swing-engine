package com.sree.swingengine.market.integrity;

import com.sree.swingengine.entity.DailyPrice;
import com.sree.swingengine.entity.Stock;
import com.sree.swingengine.market.calendar.NseTradingCalendar;
import com.sree.swingengine.market.client.angel.AngelOneClient;
import com.sree.swingengine.market.mapper.CandleMapper;
import com.sree.swingengine.repository.DailyPriceRepository;
import com.sree.swingengine.repository.StockRepository;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;

/** Explicit bounded, append-only prefix backfill through the configured Angel ONE_DAY adapter. */
@Service
public class HistoricalPriceBackfillService {
    public static final LocalDate FROM = LocalDate.of(2024, 1, 1);
    public static final LocalDate TO = LocalDate.of(2024, 7, 9);

    private final AngelOneClient client;
    private final StockRepository stocks;
    private final DailyPriceRepository prices;
    private final CandleMapper mapper;
    private final NseTradingCalendar calendar;

    public HistoricalPriceBackfillService(AngelOneClient client, StockRepository stocks,
            DailyPriceRepository prices, CandleMapper mapper, NseTradingCalendar calendar) {
        this.client = client;
        this.stocks = stocks;
        this.prices = prices;
        this.mapper = mapper;
        this.calendar = calendar;
    }

    public record SymbolResult(String symbol, int providerRows, int existingRows, int rowsAdded,
                               boolean noData, String failure) {}
    public record Result(int requested, int succeeded, int failed, int noData, int tokenMissing,
                         int providerRows, int existingRows, int rowsAdded,
                         List<String> failedSymbols, List<String> noDataSymbols) {}

    public Result backfill() {
        return backfill(FROM, TO, 1000L);
    }

    Result backfill(LocalDate from, LocalDate to, long throttleMillis) {
        if (from == null || to == null || to.isBefore(from)) throw new IllegalArgumentException("Valid range required");
        if (from.isBefore(calendar.coverageStart()) || to.isAfter(calendar.coverageEnd()))
            throw new IllegalArgumentException("Backfill range must be covered by the canonical calendar");
        var universe = stocks.findAll().stream().sorted(Comparator.comparing(Stock::getSymbol)).toList();
        int succeeded = 0, failed = 0, noData = 0, tokenMissing = 0;
        int providerRows = 0, existingRows = 0, rowsAdded = 0;
        var failures = new ArrayList<String>();
        var empty = new ArrayList<String>();
        for (int index = 0; index < universe.size(); index++) {
            var stock = universe.get(index);
            SymbolResult result;
            if (stock.getSymbolToken() == null || stock.getSymbolToken().isBlank()) {
                result = new SymbolResult(stock.getSymbol(), 0, 0, 0, false, "missing symbol token");
                tokenMissing++;
            } else {
                try {
                    result = backfillOne(stock, from, to);
                } catch (RuntimeException failure) {
                    result = new SymbolResult(stock.getSymbol(), 0, 0, 0, false,
                            failure.getMessage() == null ? failure.getClass().getSimpleName() : failure.getMessage());
                }
            }
            providerRows += result.providerRows(); existingRows += result.existingRows(); rowsAdded += result.rowsAdded();
            if (result.failure() == null) {
                succeeded++;
                if (result.noData()) { noData++; empty.add(result.symbol()); }
            } else {
                failed++; failures.add(result.symbol() + ": " + result.failure());
            }
            System.out.printf("HISTORICAL_PRICE [%d/%d] %s provider=%d existing=%d added=%d status=%s%n",
                    index + 1, universe.size(), result.symbol(), result.providerRows(), result.existingRows(),
                    result.rowsAdded(), result.failure() == null ? (result.noData() ? "NO_DATA" : "OK") : "FAILED");
            if (index < universe.size() - 1 && throttleMillis > 0) {
                try { Thread.sleep(throttleMillis); }
                catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException("Historical backfill interrupted", interrupted);
                }
            }
        }
        return new Result(universe.size(), succeeded, failed, noData, tokenMissing, providerRows, existingRows,
                rowsAdded, List.copyOf(failures), List.copyOf(empty));
    }

    SymbolResult backfillOne(Stock stock, LocalDate from, LocalDate to) {
        var response = client.downloadHistoricalCandles(stock.getSymbolToken(), from, to);
        return importResponse(stock, from, to, response);
    }

    /** Reuse an archived provider response without another broker request; all validation is unchanged. */
    public SymbolResult importResponse(Stock stock, LocalDate from, LocalDate to,
            com.sree.swingengine.market.client.angel.dto.AngelHistoricalCandleResponse response) {
        if (from == null || to == null || to.isBefore(from)
                || from.isBefore(calendar.coverageStart()) || to.isAfter(calendar.coverageEnd()))
            throw new IllegalArgumentException("Import range must be covered by canonical calendar");
        if (response == null || !response.isStatus())
            throw new IllegalStateException("provider request failed: " + (response == null ? "null response" : response.getMessage()));
        if (response.getData() == null || response.getData().isEmpty())
            return new SymbolResult(stock.getSymbol(), 0, 0, 0, true, null);

        var provider = new ArrayList<DailyPrice>();
        var dates = new HashSet<LocalDate>();
        for (var candle : response.getData()) {
            var row = mapper.toEntity(stock, candle);
            validate(row, from, to, dates);
            provider.add(row);
        }
        provider.sort(Comparator.comparing(DailyPrice::getTradingDate));

        var existing = new HashMap<LocalDate, DailyPrice>();
        for (var row : prices.findByStockOrderByTradingDateAsc(stock)) {
            if (!row.getTradingDate().isBefore(from) && !row.getTradingDate().isAfter(to))
                existing.put(row.getTradingDate(), row);
        }
        int matched = 0;
        var additions = new ArrayList<DailyPrice>();
        for (var row : provider) {
            var stored = existing.get(row.getTradingDate());
            if (stored == null) additions.add(row);
            else {
                matched++;
                if (!same(stored.getOpen(), row.getOpen()) || !same(stored.getHigh(), row.getHigh())
                        || !same(stored.getLow(), row.getLow()) || !same(stored.getClose(), row.getClose())
                        || !stored.getVolume().equals(row.getVolume()))
                    throw new IllegalStateException("provider conflicts with existing row on " + row.getTradingDate());
            }
        }
        if (!additions.isEmpty()) prices.saveAll(additions);
        return new SymbolResult(stock.getSymbol(), provider.size(), matched, additions.size(), false, null);
    }

    private void validate(DailyPrice row, LocalDate from, LocalDate to, HashSet<LocalDate> dates) {
        var date = row.getTradingDate();
        if (date == null || date.isBefore(from) || date.isAfter(to) || !calendar.isTradingSession(date)
                || !dates.add(date)) throw new IllegalStateException("duplicate or non-canonical candle date: " + date);
        if (!positive(row.getOpen()) || !positive(row.getHigh()) || !positive(row.getLow()) || !positive(row.getClose())
                || row.getHigh().compareTo(row.getLow()) < 0
                || row.getLow().compareTo(row.getOpen().min(row.getClose())) > 0
                || row.getHigh().compareTo(row.getOpen().max(row.getClose())) < 0
                || row.getVolume() == null || row.getVolume() < 0)
            throw new IllegalStateException("invalid OHLCV on " + date);
    }

    private static boolean positive(BigDecimal value) { return value != null && value.signum() > 0; }
    private static boolean same(BigDecimal first, BigDecimal second) {
        return first == null ? second == null : second != null && first.compareTo(second) == 0;
    }
}
