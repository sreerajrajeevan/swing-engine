package com.sree.swingengine.ops;

import com.sree.swingengine.entity.DailyIndicator;
import com.sree.swingengine.entity.DailyPrice;
import com.sree.swingengine.market.calendar.CompletedNseSessionSelector;
import com.sree.swingengine.market.calendar.NseTradingCalendar;
import com.sree.swingengine.paper.*;
import com.sree.swingengine.repository.DailyIndicatorRepository;
import com.sree.swingengine.repository.DailyPriceRepository;
import com.sree.swingengine.repository.StockRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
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
                           List<StaleSymbol> staleSymbols, List<String> ema200WarmupSymbols, List<String> warnings) {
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
                    .append("Stale symbols: ").append(staleSymbols.size()).append('\n')
                    .append("EMA200 warmup pending (<200 price observations): ").append(ema200WarmupSymbols.size()).append('\n');
            ema200WarmupSymbols.stream().limit(50).forEach(symbol -> out.append("  ").append(symbol).append('\n'));
            if (ema200WarmupSymbols.size() > 50) out.append("  ... ").append(ema200WarmupSymbols.size() - 50).append(" more\n");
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
    private final PaperPortfolioRepository portfolios;
    private final PaperTradingProperties paperProperties;
    private final NseTradingCalendar calendar;
    private final CompletedNseSessionSelector completedSessions;
    private final RuntimeDatabaseAccessAudit databaseAccessAudit;

    @Autowired
    public OpsStatusService(DailyPriceRepository prices, DailyIndicatorRepository indicators,
                            StockRepository stocks, PaperJournalRepository journals,
                            PaperSignalRepository signals, PaperPortfolioRepository portfolios,
                            PaperTradingProperties paperProperties, NseTradingCalendar calendar,
                            CompletedNseSessionSelector completedSessions,
                            RuntimeDatabaseAccessAudit databaseAccessAudit) {
        this.prices = prices; this.indicators = indicators; this.stocks = stocks; this.journals = journals;
        this.signals = signals; this.portfolios = portfolios; this.paperProperties = paperProperties;
        this.calendar = calendar; this.completedSessions = completedSessions; this.databaseAccessAudit = databaseAccessAudit;
    }

    /** Compatibility constructor for focused status-only callers. */
    public OpsStatusService(DailyPriceRepository prices, DailyIndicatorRepository indicators,
                            StockRepository stocks, PaperJournalRepository journals,
                            PaperSignalRepository signals, PaperTradingProperties paperProperties,
                            NseTradingCalendar calendar, CompletedNseSessionSelector completedSessions) {
        this(prices, indicators, stocks, journals, signals, null, paperProperties, calendar, completedSessions, null);
    }

    @Transactional(readOnly = true)
    public Snapshot snapshot() {
        final LocalDate safe;
        try {
            safe = completedSessions.select(date -> false);
        } catch (RuntimeException failure) {
            throw new IllegalStateException("NSE_CALENDAR_UNAVAILABLE: safe completed session cannot be selected");
        }
        if (safe == null) throw new IllegalStateException("NSE_CALENDAR_UNAVAILABLE: no safe completed session");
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
        var ema200WarmupSymbols = new ArrayList<String>();
        var warnings = new ArrayList<String>();
        for (var stock : stocks.findAllByActiveTrue().stream()
                .sorted(Comparator.comparing(s -> s.getSymbol() == null ? "" : s.getSymbol())).toList()) {
            var price = prices.findTopByStockOrderByTradingDateDesc(stock).orElse(null);
            var indicator = indicators.findTopByStockOrderByTradingDateDesc(stock).orElse(null);
            LocalDate priceDate = price == null ? null : price.getTradingDate();
            LocalDate indicatorDate = indicator == null ? null : indicator.getTradingDate();
            if (priceDate == null || priceDate.isBefore(safe)) {
                int lag = priceDate == null || priceDate.isBefore(calendar.coverageStart())
                        ? -1 : calendar.sessionDistance(priceDate, safe);
                stale.add(new StaleSymbol(stock.getSymbol(), priceDate, lag));
            }
            if (priceDate != null && (indicatorDate == null || indicatorDate.isBefore(priceDate)))
                warnings.add(stock.getSymbol() + " indicators trail prices: " + indicatorDate + " < " + priceDate);
            if (indicatorDate != null && priceDate != null && indicatorDate.isAfter(priceDate))
                warnings.add(stock.getSymbol() + " indicator is ahead of price: " + indicatorDate + " > " + priceDate);
            if (priceDate != null && priceDate.equals(safe) && !valid(price))
                warnings.add(stock.getSymbol() + " has an invalid latest OHLCV bar");
            if (indicatorDate != null && indicatorDate.equals(safe)) {
                long observations = prices.countByStockAndTradingDateLessThanEqual(stock, safe);
                if (expectedEma200Warmup(indicator, observations)) {
                    ema200WarmupSymbols.add(stock.getSymbol());
                } else if (!valid(indicator, observations)) {
                    warnings.add(stock.getSymbol() + " has incomplete or invalid required latest indicators");
                }
            }
        }
        if (duplicatePrices > 0) warnings.add("Duplicate DailyPrice stock/session keys: " + duplicatePrices);
        if (duplicateIndicators > 0) warnings.add("Duplicate DailyIndicator stock/session keys: " + duplicateIndicators);
        if (futurePrices > 0 || futureIndicators > 0)
            warnings.add("Rows exist after the latest safe completed session");
        if (latestPrice == null || !safe.equals(latestPrice))
            warnings.add("Global price watermark does not equal latest safe completed session");
        if (latestIndicator == null || !safe.equals(latestIndicator))
            warnings.add("Global indicator watermark does not equal latest safe completed session");

        return new Snapshot(latestPrice, latestIndicator, safe,
                journal == null ? null : journal.getStartSession(),
                journal == null ? null : journal.getLastProcessedSession(), paperProperties.isScheduleEnabled(),
                active, open, completed, duplicatePrices, duplicateIndicators, futurePrices, futureIndicators,
                calendar.coverageStart(), calendar.coverageEnd(), List.copyOf(stale),
                List.copyOf(ema200WarmupSymbols), List.copyOf(warnings));
    }

    /** Runtime-cycle preflight: verifies restricted DB access and frozen portfolio settings without modifying data. */
    @Transactional(readOnly = true)
    public void requireRuntimeAccessAndRiskSettings() {
        var findings = new ArrayList<String>();
        if (paperProperties.isScheduleEnabled()) findings.add("PAPER_SCHEDULER_MUST_REMAIN_DISABLED");
        try {
            requireNoOpenPositionAcrossJournalGap();
        } catch (RuntimeException gapFailure) {
            findings.add("PAPER_JOURNAL_GAP_WITH_OPEN_POSITIONS");
        }
        try {
            var policy = paperProperties.requirePortfolioPolicy();
            if (policy.startingCapital().compareTo(new BigDecimal("100000")) != 0
                    || policy.riskPercentPerTrade().compareTo(new BigDecimal("0.5")) != 0
                    || policy.maxPositionAllocationPercent().compareTo(new BigDecimal("10")) != 0
                    || policy.maxConcurrentPositions() != 10
                    || policy.maxGrossExposurePercent().compareTo(new BigDecimal("100")) != 0)
                findings.add("PAPER_RISK_POLICY_MISMATCH");
        } catch (RuntimeException invalidRisk) {
            findings.add("PAPER_RISK_POLICY_MISSING_OR_INVALID");
        }
        try {
            if (databaseAccessAudit == null) findings.add("RUNTIME_DATABASE_ACCESS_AUDIT_UNAVAILABLE");
            else findings.addAll(databaseAccessAudit.audit());
        } catch (RuntimeException databaseAuditFailure) {
            findings.add("RUNTIME_DATABASE_ACCESS_AUDIT_FAILED");
        }
        if (!findings.isEmpty()) throw new IllegalStateException("PAPER_RUNTIME_GUARD_FAILED: " + String.join(", ", findings));
    }

    /** Refuse to replay missed bars for an already-open position after a journal gap. */
    private void requireNoOpenPositionAcrossJournalGap() {
        var journal = journals.findByStrategyVersion(StrategyVersion.production()).orElse(null);
        if (journal == null || journal.getLastProcessedSession() == null) return;
        LocalDate safe = completedSessions.select(date -> false);
        if (safe == null || !safe.isAfter(journal.getLastProcessedSession())) return;
        if (calendar.sessionDistance(journal.getLastProcessedSession(), safe) <= 1) return;
        boolean openPosition = signals.findAll().stream().anyMatch(signal ->
                signal.getStrategyVersion() == StrategyVersion.production()
                        && signal.getStatus() == PaperSignalStatus.FILLED);
        if (openPosition) throw new IllegalStateException("PAPER_JOURNAL_GAP_WITH_OPEN_POSITIONS");
    }

    @Transactional(readOnly = true)
    public String paperReadinessReport() {
        var findings = new ArrayList<String>();
        try {
            requireNoOpenPositionAcrossJournalGap();
        } catch (RuntimeException gapFailure) {
            findings.add("PAPER_JOURNAL_GAP_WITH_OPEN_POSITIONS");
        }
        try {
            if (databaseAccessAudit == null) findings.add("RUNTIME_DATABASE_ACCESS_AUDIT_UNAVAILABLE");
            else findings.addAll(databaseAccessAudit.audit());
        } catch (RuntimeException databaseAuditFailure) {
            findings.add("RUNTIME_DATABASE_ACCESS_AUDIT_FAILED");
        }
        if (!findings.isEmpty())
            throw new IllegalStateException("PAPER_READINESS_FAILED: " + String.join(", ", findings));
        final Snapshot snapshot;
        try {
            snapshot = snapshot();
        } catch (RuntimeException integrityQueryFailure) {
            throw new IllegalStateException("PAPER_READINESS_FAILED: DATABASE_INTEGRITY_QUERY_FAILED");
        }
        var activeStocks = stocks.findAllByActiveTrue();
        if (activeStocks.isEmpty()) findings.add("ACTIVE_UNIVERSE_EMPTY");
        if (!snapshot.staleSymbols().isEmpty()) findings.add("ACTIVE_STOCK_PRICES_STALE");
        if (!snapshot.warnings().isEmpty()) findings.add("MARKET_DATA_INTEGRITY_FAILURE");
        if (snapshot.latestSafeSession() == null || !snapshot.latestSafeSession().equals(snapshot.latestPrice())
                || !snapshot.latestSafeSession().equals(snapshot.latestIndicator()))
            findings.add("MARKET_DATA_WATERMARK_MISMATCH");
        if (snapshot.duplicatePrices() != 0 || snapshot.duplicateIndicators() != 0) findings.add("DUPLICATE_MARKET_DATA_KEYS");
        if (snapshot.futurePrices() != 0 || snapshot.futureIndicators() != 0) findings.add("FUTURE_MARKET_DATA_ROWS");
        try {
            var nextNormal = calendar.sessions().stream().anyMatch(s -> s.date().isAfter(snapshot.latestSafeSession())
                    && s.type() == NseTradingCalendar.SessionType.NORMAL);
            if (!nextNormal) findings.add("NSE_CALENDAR_FUTURE_COVERAGE_MISSING");
        } catch (RuntimeException invalidCalendar) {
            findings.add("NSE_CALENDAR_COVERAGE_INVALID");
        }

        if (paperProperties.isEnabled()) findings.add("PAPER_TRADING_MUST_REMAIN_DISABLED_DURING_READINESS");
        if (paperProperties.isScheduleEnabled()) findings.add("PAPER_SCHEDULER_MUST_REMAIN_DISABLED");
        try {
            var policy = paperProperties.requirePortfolioPolicy();
            if (policy.startingCapital().compareTo(new BigDecimal("100000")) != 0
                    || policy.riskPercentPerTrade().compareTo(new BigDecimal("0.5")) != 0
                    || policy.maxPositionAllocationPercent().compareTo(new BigDecimal("10")) != 0
                    || policy.maxConcurrentPositions() != 10
                    || policy.maxGrossExposurePercent().compareTo(new BigDecimal("100")) != 0)
                findings.add("PAPER_RISK_POLICY_MISMATCH");
        } catch (RuntimeException invalidRisk) {
            findings.add("PAPER_RISK_POLICY_MISSING_OR_INVALID");
        }

        var journal = journals.findByStrategyVersion(StrategyVersion.production()).orElse(null);
        var allSignals = signals.findAll();
        if (journal == null) {
            if (!allSignals.isEmpty()) findings.add("PAPER_RECORDS_WITHOUT_JOURNAL");
        } else {
            LocalDate start = journal.getStartSession();
            LocalDate watermark = journal.getLastProcessedSession();
            if (start == null || watermark == null || watermark.isBefore(start)
                    || watermark.isAfter(snapshot.latestSafeSession()))
                findings.add("PAPER_JOURNAL_WATERMARK_INVALID");
            if (start != null && (!isNormalSession(start) || !isNormalSession(watermark)))
                findings.add("PAPER_JOURNAL_SESSION_UNSUPPORTED");
            if (portfolios == null || portfolios.findByJournal(journal).isEmpty())
                findings.add("PAPER_PORTFOLIO_MISSING");
            for (var signal : allSignals) {
                if (signal.getStrategyVersion() != StrategyVersion.production()
                        || signal.getJournal() == null || !journal.equals(signal.getJournal())
                        || signal.getEvaluationDate() == null || start == null || watermark == null || signal.getEvaluationDate().isBefore(start)
                        || signal.getEvaluationDate().isAfter(watermark)
                        || !Boolean.TRUE.equals(signal.getEvaluationDataFinal())
                        || signal.getSourceLatestPriceDate() == null
                        || !signal.getSourceLatestPriceDate().equals(signal.getEvaluationDate()))
                    findings.add("PAPER_SIGNAL_PROVENANCE_OR_JOURNAL_MISMATCH");
            }
            if (portfolios != null) {
                var portfolio = portfolios.findByJournal(journal).orElse(null);
                if (portfolio != null && (portfolio.getStartingCapital().compareTo(new BigDecimal("100000")) != 0
                        || portfolio.getRiskPercentPerTrade().compareTo(new BigDecimal("0.5")) != 0
                        || portfolio.getMaxPositionAllocationPercent().compareTo(new BigDecimal("10")) != 0
                        || portfolio.getMaxConcurrentPositions() != 10
                        || portfolio.getMaxGrossExposurePercent().compareTo(new BigDecimal("100")) != 0
                        || portfolio.getCash().signum() < 0 || portfolio.getGrossExposure().signum() < 0))
                    findings.add("PAPER_PORTFOLIO_RISK_OR_BALANCE_MISMATCH");
            }
        }

        if (!findings.isEmpty())
            throw new IllegalStateException("PAPER_READINESS_FAILED: " + String.join(", ", findings)
                    + "\n" + snapshot.format());
        return "PAPER READINESS PASS\n" + snapshot.format()
                + "\nActive eligible stocks checked: " + activeStocks.size()
                + "\nDatabase runtime role and protected-data grants: PASS"
                + "\nRisk limits: ₹100000 capital, 0.5% risk, 10% per-stock cap, 10 positions, 100% gross, no leverage"
                + "\nPaper cycle and scheduler: DISABLED";
    }

    @Transactional(readOnly = true)
    public String integrityReport() {
        var snapshot = snapshot();
        if (!snapshot.staleSymbols().isEmpty() || !snapshot.warnings().isEmpty()
                || snapshot.duplicatePrices() != 0 || snapshot.duplicateIndicators() != 0
                || snapshot.futurePrices() != 0 || snapshot.futureIndicators() != 0)
            throw new IllegalStateException("DATA_INTEGRITY_FAILED\n" + snapshot.format());
        return "DATA INTEGRITY PASS\n" + snapshot.format();
    }

    private boolean isNormalSession(LocalDate date) {
        if (date == null) return false;
        return calendar.sessions().stream().anyMatch(s -> s.date().equals(date)
                && s.type() == NseTradingCalendar.SessionType.NORMAL);
    }

    private static boolean valid(DailyPrice p) {
        return p.getOpen() != null && p.getHigh() != null && p.getLow() != null && p.getClose() != null
                && p.getVolume() != null && p.getOpen().signum() > 0 && p.getHigh().signum() > 0
                && p.getLow().signum() > 0 && p.getClose().signum() > 0 && p.getVolume() >= 0
                && p.getHigh().compareTo(p.getLow()) >= 0
                && p.getHigh().compareTo(p.getOpen().max(p.getClose())) >= 0
                && p.getLow().compareTo(p.getOpen().min(p.getClose())) <= 0;
    }

    private static boolean valid(DailyIndicator i, long priceObservations) {
        return i.getEma20() != null && i.getEma50() != null
                && (priceObservations < 200 || i.getEma200() != null)
                && i.getAtr14() != null && i.getAtr14().signum() > 0;
    }

    private static boolean expectedEma200Warmup(DailyIndicator i, long priceObservations) {
        return priceObservations < 200 && i.getEma200() == null
                && i.getEma20() != null && i.getEma50() != null
                && i.getAtr14() != null && i.getAtr14().signum() > 0;
    }
}
