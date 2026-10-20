package com.sree.swingengine.market.integrity;

import com.sree.swingengine.entity.DailyPrice;
import com.sree.swingengine.market.calendar.NseTradingCalendar;
import com.sree.swingengine.repository.DailyPriceRepository;
import com.sree.swingengine.repository.StockRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;

/** Appends exact official NSE bars for documented gaps that the configured provider omitted. */
@Service
public class OfficialHistoricalGapImportService {
    public static final String RESOURCE = "/market-data/historical-prefix-official-bars.csv";
    private final StockRepository stocks;
    private final DailyPriceRepository prices;
    private final NseTradingCalendar calendar;

    public OfficialHistoricalGapImportService(StockRepository stocks, DailyPriceRepository prices,
            NseTradingCalendar calendar) {
        this.stocks = stocks; this.prices = prices; this.calendar = calendar;
    }

    public record Result(int declared, int added, int alreadyPresent) {}
    record OfficialBar(String symbol, LocalDate date, BigDecimal previousClose, BigDecimal open,
                       BigDecimal high, BigDecimal low, BigDecimal close, long volume,
                       String series, String sourceReference) {}

    @Transactional
    public Result apply() { return apply(load()); }

    Result apply(List<OfficialBar> bars) {
        int added = 0, present = 0;
        var keys = new HashSet<String>();
        for (var bar : bars.stream().sorted(Comparator.comparing(OfficialBar::symbol)
                .thenComparing(OfficialBar::date)).toList()) {
            if (!keys.add(bar.symbol() + "|" + bar.date()))
                throw new IllegalStateException("Duplicate official gap row: " + bar.symbol() + " " + bar.date());
            if (!calendar.isTradingSession(bar.date()))
                throw new IllegalStateException("Official gap date is not a canonical session: " + bar.date());
            validate(bar);
            var stock = stocks.findBySymbol(bar.symbol()).orElseThrow(
                    () -> new IllegalStateException("Official gap stock missing: " + bar.symbol()));
            var history = prices.findByStockOrderByTradingDateAsc(stock);
            var previous = history.stream().filter(row -> row.getTradingDate().isBefore(bar.date()))
                    .max(Comparator.comparing(DailyPrice::getTradingDate)).orElseThrow(
                            () -> new IllegalStateException("Previous price missing for " + bar.symbol() + " " + bar.date()));
            if (!same(previous.getClose(), bar.previousClose()))
                throw new IllegalStateException("Official previous close does not match stored scale for "
                        + bar.symbol() + " " + bar.date());
            var existing = prices.findByStockAndTradingDate(stock, bar.date());
            if (existing.isPresent()) {
                if (!matches(existing.get(), bar))
                    throw new IllegalStateException("Official gap conflicts with existing row: "
                            + bar.symbol() + " " + bar.date());
                present++;
            } else {
                prices.save(DailyPrice.builder().stock(stock).tradingDate(bar.date()).open(bar.open())
                        .high(bar.high()).low(bar.low()).close(bar.close()).volume(bar.volume()).build());
                added++;
            }
        }
        return new Result(bars.size(), added, present);
    }

    private static void validate(OfficialBar bar) {
        if (bar.sourceReference() == null || bar.sourceReference().isBlank()
                || bar.series() == null || bar.series().isBlank()
                || !positive(bar.previousClose()) || !positive(bar.open()) || !positive(bar.high())
                || !positive(bar.low()) || !positive(bar.close()) || bar.volume() < 0
                || bar.high().compareTo(bar.low()) < 0
                || bar.low().compareTo(bar.open().min(bar.close())) > 0
                || bar.high().compareTo(bar.open().max(bar.close())) < 0)
            throw new IllegalStateException("Invalid official gap row: " + bar.symbol() + " " + bar.date());
    }

    private static boolean matches(DailyPrice row, OfficialBar bar) {
        return same(row.getOpen(), bar.open()) && same(row.getHigh(), bar.high())
                && same(row.getLow(), bar.low()) && same(row.getClose(), bar.close())
                && row.getVolume() == bar.volume();
    }
    private static boolean positive(BigDecimal value) { return value != null && value.signum() > 0; }
    private static boolean same(BigDecimal first, BigDecimal second) {
        return first == null ? second == null : second != null && first.compareTo(second) == 0;
    }

    private static List<OfficialBar> load() {
        try (var input = OfficialHistoricalGapImportService.class.getResourceAsStream(RESOURCE)) {
            if (input == null) throw new IllegalStateException("Missing official gap resource " + RESOURCE);
            try (var reader = new BufferedReader(new InputStreamReader(input))) {
                if (!"symbol,trading_date,previous_close,open,high,low,close,volume,series,source_reference,retrieved_date"
                        .equals(reader.readLine())) throw new IllegalStateException("Unexpected official gap header");
                var rows = new ArrayList<OfficialBar>(); String line;
                while ((line = reader.readLine()) != null) {
                    if (line.isBlank()) continue;
                    var f = line.split(",", 11);
                    if (f.length != 11) throw new IllegalStateException("Malformed official gap row");
                    rows.add(new OfficialBar(f[0], LocalDate.parse(f[1]), new BigDecimal(f[2]),
                            new BigDecimal(f[3]), new BigDecimal(f[4]), new BigDecimal(f[5]),
                            new BigDecimal(f[6]), Long.parseLong(f[7]), f[8], f[9]));
                }
                return List.copyOf(rows);
            }
        } catch (Exception error) {
            throw new IllegalStateException("Cannot load official historical gap bars", error);
        }
    }
}
