package com.sree.swingengine.paper;

import com.sree.swingengine.entity.DailyPrice;
import com.sree.swingengine.entity.Stock;
import com.sree.swingengine.market.calendar.CompletedNseSessionSelector;
import com.sree.swingengine.market.calendar.NseTradingCalendar;
import com.sree.swingengine.ops.OpsStatusService;
import com.sree.swingengine.ops.RuntimeDatabaseAccessAudit;
import com.sree.swingengine.repository.DailyPriceRepository;
import com.sree.swingengine.repository.StockRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Comparator;
import java.util.List;

/**
 * Explicit, one-time reconciliation for already-journaled paper records after a missed-session gap.
 * It never analyzes stocks or creates signals/entries. Existing frozen positions are advanced only by
 * the production PaperExecutionService and its unchanged simulator.
 */
@Service
public class PaperGapReconciliationService {
    public record Result(LocalDate previousWatermark, LocalDate reconciledThrough,
                         int existingOpenPositions, int waitingEntriesRejected,
                         int stopped, int targetHit, int timedOut, int stillOpen,
                         BigDecimal cash, BigDecimal equity, BigDecimal realizedPnl,
                         BigDecimal unrealizedPnl, BigDecimal grossExposure) {
        public String format() {
            return """
                    PAPER JOURNAL GAP RECONCILIATION (existing records only)
                    Previous watermark: %s
                    Reconciled through completed session: %s
                    Existing open positions before reconciliation: %d
                    Waiting entries rejected without fills: %d
                    Existing positions exited: stop=%d target=%d timeout=%d
                    Positions remaining open: %d
                    Cash / equity: %s / %s
                    Realized / unrealized P&L: %s / %s
                    Gross exposure: %s
                    New signals or entry fills created: 0
                    Market data refreshed or modified: no
                    """.formatted(previousWatermark, reconciledThrough, existingOpenPositions,
                    waitingEntriesRejected, stopped, targetHit, timedOut, stillOpen,
                    cash, equity, realizedPnl, unrealizedPnl, grossExposure).strip();
        }
    }

    @Value("${paper.gap-reconciliation.confirm:false}") private boolean confirmed;
    @Value("${paper.gap-reconciliation.expected-session:}") private String expectedSession;
    private static final List<PaperSignalStatus> ACTIVE =
            List.of(PaperSignalStatus.WAITING_FOR_ENTRY, PaperSignalStatus.FILLED);
    private final PaperTradingProperties properties;
    private final PaperJournalRepository journals;
    private final PaperPortfolioRepository portfolios;
    private final PaperSignalRepository signals;
    private final PaperTradeRepository trades;
    private final PaperPositionRepository positions;
    private final DailyPriceRepository prices;
    private final StockRepository stocks;
    private final NseTradingCalendar calendar;
    private final CompletedNseSessionSelector sessions;
    private final OpsStatusService status;
    private final PaperAutomationGuard safety;
    private final RuntimeDatabaseAccessAudit databaseAudit;
    private final PaperExecutionService execution;
    private final PaperPortfolioService portfolioService;

    public PaperGapReconciliationService(PaperTradingProperties properties,
            PaperJournalRepository journals, PaperPortfolioRepository portfolios,
            PaperSignalRepository signals, PaperTradeRepository trades,
            PaperPositionRepository positions, DailyPriceRepository prices,
            StockRepository stocks, NseTradingCalendar calendar,
            CompletedNseSessionSelector sessions, OpsStatusService status,
            PaperAutomationGuard safety, RuntimeDatabaseAccessAudit databaseAudit,
            PaperExecutionService execution, PaperPortfolioService portfolioService) {
        this.properties = properties; this.journals = journals; this.portfolios = portfolios;
        this.signals = signals; this.trades = trades; this.positions = positions;
        this.prices = prices; this.stocks = stocks; this.calendar = calendar;
        this.sessions = sessions; this.status = status; this.safety = safety;
        this.databaseAudit = databaseAudit; this.execution = execution;
        this.portfolioService = portfolioService;
    }

    @Transactional
    public Result reconcile() {
        if (!confirmed) throw new IllegalStateException("PAPER_GAP_RECONCILIATION_EXPLICIT_CONFIRMATION_REQUIRED");
        if (properties.isEnabled() || properties.isScheduleEnabled())
            throw new IllegalStateException("PAPER_GAP_RECONCILIATION_REQUIRES_TRADING_AND_SCHEDULER_DISABLED");
        var configuredPolicy = properties.requirePortfolioPolicy();
        requireApprovedPolicy(configuredPolicy);
        var accessFindings = databaseAudit.audit();
        if (!accessFindings.isEmpty())
            throw new IllegalStateException("PAPER_GAP_RECONCILIATION_DATABASE_ACCESS_FAILED: "
                    + String.join(",", accessFindings));

        var journal = journals.findByStrategyVersion(StrategyVersion.production())
                .orElseThrow(() -> new IllegalStateException("PAPER_GAP_RECONCILIATION_JOURNAL_MISSING"));
        var previous = journal.getLastProcessedSession();
        var target = sessions.select(date -> false);
        requireNormalSession(previous);
        requireNormalSession(target);
        final LocalDate expected;
        try { expected = LocalDate.parse(expectedSession); }
        catch (RuntimeException invalid) { throw new IllegalStateException("PAPER_GAP_RECONCILIATION_EXPECTED_SESSION_REQUIRED"); }
        if (!target.equals(expected))
            throw new IllegalStateException("PAPER_GAP_RECONCILIATION_TARGET_MISMATCH:expected="
                    + expected + ",safe="+ target);
        if (!target.isAfter(previous))
            throw new IllegalStateException("PAPER_GAP_RECONCILIATION_NO_FORWARD_GAP");
        if (calendar.sessionDistance(previous, target) <= 1)
            throw new IllegalStateException("PAPER_GAP_RECONCILIATION_NOT_REQUIRED");

        var snapshot = status.snapshot();
        safety.requireFreshCompletedSession(target, snapshot);

        // Serialize against the regular cycle using the same portfolio row lock; never create a portfolio here.
        var portfolio = portfolios.findByJournalForUpdate(journal)
                .orElseThrow(() -> new IllegalStateException("PAPER_GAP_RECONCILIATION_PORTFOLIO_MISSING"));
        requirePortfolioPolicy(portfolio, configuredPolicy);

        var active = signals.findAll().stream()
                .filter(s -> s.getStrategyVersion() == StrategyVersion.production()
                        && (s.getStatus() == PaperSignalStatus.WAITING_FOR_ENTRY
                        || s.getStatus() == PaperSignalStatus.FILLED))
                .sorted(Comparator.comparing(PaperSignal::getEvaluationDate)
                        .thenComparing(PaperSignal::getSymbol))
                .toList();
        if (active.stream().anyMatch(s -> s.getJournal() == null || !journal.equals(s.getJournal())
                || s.getEvaluationDate().isAfter(previous)
                || s.getEvaluationDate().isBefore(journal.getStartSession())
                || !Boolean.TRUE.equals(s.getEvaluationDataFinal())
                || s.getSourceLatestPriceDate() == null
                || !s.getSourceLatestPriceDate().equals(s.getEvaluationDate())))
            throw new IllegalStateException("PAPER_GAP_RECONCILIATION_SIGNAL_PROVENANCE_INVALID");

        int openBefore = 0;
        for (var signal : active) {
            if (signal.getStatus() == PaperSignalStatus.FILLED) {
                openBefore++;
                preflightExistingPosition(signal, target);
            } else if (trades.findBySignal(signal).isEmpty()) {
                throw new IllegalStateException("PAPER_GAP_RECONCILIATION_PENDING_TRADE_MISSING:" + signal.getSymbol());
            }
        }
        if (openBefore == 0)
            throw new IllegalStateException("PAPER_GAP_RECONCILIATION_NO_OPEN_POSITIONS");

        int rejected = 0, stopped = 0, targetsHit = 0, timeouts = 0, stillOpen = 0;
        for (var signal : active) {
            var before = signal.getStatus();
            var update = execution.update(signal, target, previous);
            requireSafeLifecycleUpdate(before, update);
            if (before == PaperSignalStatus.WAITING_FOR_ENTRY) {
                rejected++;
            } else {
                switch (update.after()) {
                    case STOPPED -> stopped++;
                    case TARGET_HIT -> targetsHit++;
                    case TIMEOUT -> timeouts++;
                    case FILLED -> stillOpen++;
                    default -> throw new IllegalStateException("PAPER_GAP_RECONCILIATION_UNSUPPORTED_EXIT:"
                            + signal.getSymbol() + ":" + update.after());
                }
            }
        }

        // markToMarket and watermark update share this transaction; any missing/invalid bar rolls back all changes.
        portfolioService.markToMarket(journal, target);
        journal.markProcessed(target);
        journals.save(journal);
        var balances = portfolioService.snapshot(journal);
        return new Result(previous, target, openBefore, rejected, stopped, targetsHit, timeouts,
                balances.openPositions(), balances.cash(), balances.equity(), balances.realizedPnl(),
                balances.unrealizedPnl(), balances.grossExposure());
    }

    static void requireSafeLifecycleUpdate(PaperSignalStatus before, PaperExecutionService.Update update) {
        if (update == null) throw new IllegalStateException("PAPER_GAP_RECONCILIATION_EMPTY_EXECUTION_RESULT");
        if (before == PaperSignalStatus.WAITING_FOR_ENTRY) {
            if (update.after() != PaperSignalStatus.UNAVAILABLE || update.result() != null
                    || update.after() == PaperSignalStatus.FILLED)
                throw new IllegalStateException("PAPER_GAP_RECONCILIATION_REFUSED_ENTRY_BACKFILL");
            return;
        }
        if (before == PaperSignalStatus.FILLED
                && (update.result() == null || !update.result().filled()
                || !(update.after() == PaperSignalStatus.FILLED
                || update.after() == PaperSignalStatus.STOPPED
                || update.after() == PaperSignalStatus.TARGET_HIT
                || update.after() == PaperSignalStatus.TIMEOUT)))
            throw new IllegalStateException("PAPER_GAP_RECONCILIATION_EXISTING_TRADE_STATE_INVALID");
    }

    private void preflightExistingPosition(PaperSignal signal, LocalDate target) {
        var trade = trades.findBySignal(signal)
                .orElseThrow(() -> new IllegalStateException("PAPER_GAP_RECONCILIATION_FILLED_TRADE_MISSING:" + signal.getSymbol()));
        if (trade.getActualEntryDate() == null || trade.getActualEntryDate().isAfter(target))
            throw new IllegalStateException("PAPER_GAP_RECONCILIATION_ENTRY_PROVENANCE_INVALID:" + signal.getSymbol());
        var position = positions.findBySignal(signal)
                .orElseThrow(() -> new IllegalStateException("PAPER_GAP_RECONCILIATION_PORTFOLIO_POSITION_MISSING:" + signal.getSymbol()));
        if (position.getState() != PaperPosition.State.OPEN
                || !trade.getActualEntryDate().equals(position.getEntrySession()))
            throw new IllegalStateException("PAPER_GAP_RECONCILIATION_POSITION_STATE_MISMATCH:" + signal.getSymbol());

        var stock = stocks.findBySymbol(signal.getSymbol())
                .orElseThrow(() -> new IllegalStateException("PAPER_GAP_RECONCILIATION_STOCK_MISSING:" + signal.getSymbol()));
        var sessionsToCheck = calendar.tradingSessionsBetween(signal.getEvaluationDate(), target);
        for (var date : sessionsToCheck) {
            requireNormalSession(date);
            var bar = prices.findByStockAndTradingDate(stock, date)
                    .orElseThrow(() -> new IllegalStateException("PAPER_GAP_RECONCILIATION_MISSING_BAR:"
                            + signal.getSymbol() + ":" + date));
            if (!valid(bar))
                throw new IllegalStateException("PAPER_GAP_RECONCILIATION_INVALID_BAR:"
                        + signal.getSymbol() + ":" + date);
        }
    }

    private void requireNormalSession(LocalDate date) {
        if (date == null || calendar.sessions().stream().noneMatch(s -> s.date().equals(date)
                && s.type() == NseTradingCalendar.SessionType.NORMAL))
            throw new IllegalStateException("PAPER_GAP_RECONCILIATION_UNSUPPORTED_SESSION:" + date);
    }

    private static boolean valid(DailyPrice p) {
        return p.getOpen() != null && p.getHigh() != null && p.getLow() != null && p.getClose() != null
                && p.getVolume() != null && p.getOpen().signum() > 0 && p.getHigh().signum() > 0
                && p.getLow().signum() > 0 && p.getClose().signum() > 0 && p.getVolume() >= 0
                && p.getHigh().compareTo(p.getLow()) >= 0
                && p.getHigh().compareTo(p.getOpen().max(p.getClose())) >= 0
                && p.getLow().compareTo(p.getOpen().min(p.getClose())) <= 0;
    }

    private static void requireApprovedPolicy(PaperPortfolioPolicy policy) {
        if (policy.startingCapital().compareTo(new BigDecimal("100000")) != 0
                || policy.riskPercentPerTrade().compareTo(new BigDecimal("0.5")) != 0
                || policy.maxPositionAllocationPercent().compareTo(new BigDecimal("10")) != 0
                || policy.maxConcurrentPositions() != 10
                || policy.maxGrossExposurePercent().compareTo(new BigDecimal("100")) != 0)
            throw new IllegalStateException("PAPER_GAP_RECONCILIATION_RISK_POLICY_MISMATCH");
    }

    private static void requirePortfolioPolicy(PaperPortfolio portfolio, PaperPortfolioPolicy policy) {
        if (portfolio.getStartingCapital().compareTo(policy.startingCapital()) != 0
                || portfolio.getRiskPercentPerTrade().compareTo(policy.riskPercentPerTrade()) != 0
                || portfolio.getMaxPositionAllocationPercent().compareTo(policy.maxPositionAllocationPercent()) != 0
                || portfolio.getMaxConcurrentPositions() != policy.maxConcurrentPositions()
                || portfolio.getMaxGrossExposurePercent().compareTo(policy.maxGrossExposurePercent()) != 0)
            throw new IllegalStateException("PAPER_GAP_RECONCILIATION_STORED_RISK_POLICY_MISMATCH");
    }
}
