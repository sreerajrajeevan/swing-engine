package com.sree.swingengine.ops;

import com.sree.swingengine.market.calendar.CompletedNseSessionSelector;
import com.sree.swingengine.market.calendar.NseTradingCalendar;
import com.sree.swingengine.paper.*;
import com.sree.swingengine.repository.DailyIndicatorRepository;
import com.sree.swingengine.repository.DailyPriceRepository;
import com.sree.swingengine.repository.StockRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

@Service
public class OpsStatusService {
    public record StaleSymbol(String symbol, LocalDate latestPrice, int sessionsBehind) {}
    public record Snapshot(LocalDate latestPrice, LocalDate latestIndicator, LocalDate latestSafeSession,
                           LocalDate journalStart, LocalDate journalWatermark, boolean schedulerEnabled,
                           long activeSignals, long openTrades, long completedTrades,
                           long duplicatePrices, long duplicateIndicators, long futurePrices,
                           long futureIndicators, LocalDate calendarStart, LocalDate calendarEnd,
                           List<StaleSymbol> staleSymbols, List<String> warnings) {
        public String format() {
            var out = new StringBuilder("OPS / RESEARCH CONSOLE - SYSTEM STATUS\n")
                    .append("Latest safe completed NSE session: ").append(latestSafeSession).append('\n')
                    .append("Latest DailyPrice / DailyIndicator: ").append(latestPrice).append(" / ")
                    .append(latestIndicator).append('\n')
                    .append("Paper journal start / watermark: ").append(journalStart).append(" / ")
                    .append(journalWatermark).append('\n')
                    .append("Paper scheduler: ").append(schedulerEnabled ? "ENABLED" : "DISABLED").append('\n')
                    .append("Active signals / open trades / completed trades: ").append(activeSignals).append(" / ")
                    .append(openTrades).append(" / ").append(completedTrades).append('\n')
                    .append("Calendar coverage: ").append(calendarStart).append("..").append(calendarEnd)
                    .append(" status=").append(latestSafeSession == null ? "UNAVAILABLE" : "COVERED").append('\n')
                    .append("Duplicate price/indicator keys: ").append(duplicatePrices).append(" / ")
                    .append(duplicateIndicators).append('\n')
                    .append("Rows after safe session (price/indicator): ").append(futurePrices).append(" / ")
                    .append(futureIndicators).append('\n')
                    .append("Stale symbols: ").append(staleSymbols.size()).append('\n');
            staleSymbols.stream().limit(50).forEach(s -> out.append("  ").append(s.symbol())
                    .append(" latest=").append(s.latestPrice()).append(" sessionsBehind=")
                    .append(s.sessionsBehind()).append('\n'));
            if (staleSymbols.size() > 50) out.append("  ... ").append(staleSymbols.size() - 50).append(" more\n");
            out.append("Integrity warnings: ").append(warnings.isEmpty() ? "NONE" : warnings.size()).append('\n');
            warnings.stream().limit(100).forEach(w -> out.append("  - ").append(w).append('\n'));
            if (warnings.size() > 100) out.append("  ... ").append(warnings.size() - 100).append(" more\n");
            return out.toString().strip();
        }
    }

    private final DailyPriceRepository prices;
    private final DailyIndicatorRepository indicators;
    private final StockRepository stocks;
    private final PaperJournalRepository journals;
    private final PaperSignalRepository signals;
    private final PaperTradingProperties paperProperties;
    private final NseTradingCalendar calendar;
    private final CompletedNseSessionSelector completedSessions;

    public OpsStatusService(DailyPriceRepository prices, DailyIndicatorRepository indicators,
                            StockRepository stocks, PaperJournalRepository journals,
                            PaperSignalRepository signals, PaperTradingProperties paperProperties,
                            NseTradingCalendar calendar, CompletedNseSessionSelector completedSessions) {
        this.prices = prices; this.indicators = indicators; this.stocks = stocks; this.journals = journals;
        this.signals = signals; this.paperProperties = paperProperties; this.calendar = calendar;
        this.completedSessions = completedSessions;
    }

    @Transactional(readOnly = true)
    public Snapshot snapshot() {
        LocalDate safe = completedSessions.select(date -> false);
        LocalDate latestPrice = prices.findLatestTradingDate();
        LocalDate latestIndicator = indicators.findLatestTradingDate();
        var journal = journals.findByStrategyVersion(StrategyVersion.production()).orElse(null);
        var allSignals = signals.findAll();
        long active = allSignals.stream().filter(s -> s.getStatus() == PaperSignalStatus.WAITING_FOR_ENTRY
                || s.getStatus() == PaperSignalStatus.FILLED).count();
        long open = allSignals.stream().filter(s -> s.getStatus() == PaperSignalStatus.FILLED).count();
        long completed = allSignals.stream().filter(s -> s.getStatus() == PaperSignalStatus.STOPPED
                || s.getStatus() == PaperSignalStatus.TARGET_HIT || s.getStatus() == PaperSignalStatus.TIMEOUT).count();
        long duplicatePrices = prices.countDuplicateStockDates();
        long duplicateIndicators = indicators.countDuplicateStockDates();
        long futurePrices = prices.countByTradingDateAfter(safe);
        long futureIndicators = indicators.countByTradingDateAfter(safe);

        var stale = new ArrayList<StaleSymbol>();
        var warnings = new ArrayList<String>();
        for (var stock : stocks.findAllByActiveTrue().stream().sorted(Comparator.comparing(s -> s.getSymbol() == null ? "" : s.getSymbol())).toList()) {
            var latest = prices.findTopByStockOrderByTradingDateDesc(stock).map(p -> p.getTradingDate()).orElse(null);
            if (latest == null || latest.isBefore(safe)) {
                int lag = latest == null || latest.isBefore(calendar.coverageStart()) ? -1 : calendar.sessionDistance(latest, safe);
                stale.add(new StaleSymbol(stock.getSymbol(), latest, lag));
            }
            var indicator = indicators.findTopByStockOrderByTradingDateDesc(stock).map(i -> i.getTradingDate()).orElse(null);
            if (latest != null && (indicator == null || indicator.isBefore(latest)))
                warnings.add(stock.getSymbol() + " indicators trail prices: " + indicator + " < " + latest);
            if (indicator != null && latest != null && indicator.isAfter(latest))
                warnings.add(stock.getSymbol() + " indicator is ahead of price: " + indicator + " > " + latest);
        }
        if (duplicatePrices > 0) warnings.add("Duplicate DailyPrice stock/session keys: " + duplicatePrices);
        if (duplicateIndicators > 0) warnings.add("Duplicate DailyIndicator stock/session keys: " + duplicateIndicators);
        if (futurePrices > 0 || futureIndicators > 0)
            warnings.add("Rows exist after the latest safe completed session");
        if (latestPrice != null && latestIndicator != null && latestIndicator.isBefore(latestPrice))
            warnings.add("Global indicator watermark trails price watermark");

        return new Snapshot(latestPrice, latestIndicator, safe,
                journal == null ? null : journal.getStartSession(),
                journal == null ? null : journal.getLastProcessedSession(), paperProperties.isScheduleEnabled(),
                active, open, completed, duplicatePrices, duplicateIndicators, futurePrices, futureIndicators,
                calendar.coverageStart(), calendar.coverageEnd(), List.copyOf(stale), List.copyOf(warnings));
    }

    public String integrityReport() {
        var snapshot = snapshot();
        return "DATA INTEGRITY AUDIT\n" + snapshot.format();
    }
}
