package com.sree.swingengine.backtest;

import com.sree.swingengine.analysis.AnalysisService;
import com.sree.swingengine.analysis.planning.TradePlan;
import com.sree.swingengine.analysis.risk.RiskStrength;
import com.sree.swingengine.analysis.strategy.StrategyAnalysisResult.Setup;
import com.sree.swingengine.entity.*;
import com.sree.swingengine.repository.*;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import java.time.LocalDate;
import java.util.*;

@Service
@RequiredArgsConstructor
public class BacktestEngine {
    private final HistoricalContextBuilder contexts;
    private final AnalysisService analysis;
    private final TradeSimulator simulator;
    private final DailyPriceRepository prices;
    private final DailyIndicatorRepository indicators;

    public record History(Stock stock, List<DailyPrice> prices, List<DailyIndicator> indicators) {}

    /** Caller supplies an authoritative exchange session calendar; no per-date database reads. */
    public BacktestResult runStored(List<Stock> stocks, List<LocalDate> sessions, BacktestConfig config) {
        return run(stocks.stream().map(s -> new History(s, prices.findByStockOrderByTradingDateAsc(s),
                indicators.findByStockOrderByTradingDateAsc(s))).toList(), sessions, config);
    }

    public BacktestResult run(List<History> histories, List<LocalDate> sessions, BacktestConfig config) {
        Objects.requireNonNull(config);
        if (sessions == null || sessions.stream().anyMatch(Objects::isNull)
                || sessions.stream().distinct().count()!=sessions.size())
            throw new IllegalArgumentException("Unique, dated exchange sessions required");
        if (histories.stream().anyMatch(h -> h.stock()==null || h.stock().getSymbol()==null)
                || histories.stream().map(h -> h.stock().getSymbol()).distinct().count()!=histories.size())
            throw new IllegalArgumentException("Unique stock symbols required");
        var calendar=sessions.stream().filter(d -> !d.isBefore(config.start()) && !d.isAfter(config.end())).sorted().toList();
        var evaluations=new ArrayList<BacktestResult.Evaluation>();
        var trades=new ArrayList<BacktestTrade>();
        var exclusions=new TreeMap<String,Long>();
        for (var h : histories.stream().sorted(Comparator.comparing(x -> x.stock().getSymbol())).toList()) {
            for (var date : calendar) {
                com.sree.swingengine.analysis.common.AnalysisContext context;
                try { context=contexts.build(h.stock(),h.prices(),h.indicators(),date,config.minimumWarmup()); }
                catch (IllegalArgumentException e) {
                    exclusions.merge("HISTORY_UNAVAILABLE",1L,Long::sum);
                    evaluations.add(new BacktestResult.Evaluation(h.stock().getSymbol(),date,"HISTORY_UNAVAILABLE",e.getMessage(),null));
                    continue;
                }
                // The shared production pipeline sees ONLY prefixes. Freeze its plan before simulation.
                var a=analysis.analyze(context,date,date);
                var plan=a.getTradePlan();
                String status=a.getRisk().getStrength()==RiskStrength.UNAVAILABLE ? "RISK_UNAVAILABLE"
                        : plan.getStatus()==TradePlan.Status.ACTIONABLE ? "SIGNAL" : "NO_ACTIONABLE_PLAN";
                String reason=status.equals("RISK_UNAVAILABLE") ? String.join("; ",a.getRisk().getReasons())
                        : plan.getInvalidationReason()!=null ? plan.getInvalidationReason() : String.join("; ",plan.getReasons());
                evaluations.add(new BacktestResult.Evaluation(h.stock().getSymbol(),date,status,reason,a));
                if (status.equals("SIGNAL")) trades.add(simulator.simulate(plan,h.prices(),calendar,config));
                else exclusions.merge(status,1L,Long::sum);
            }
        }
        var groups=new EnumMap<Setup,BacktestMetrics>(Setup.class);
        for (var setup : List.of(Setup.BREAKOUT,Setup.PULLBACK))
            groups.put(setup,BacktestMetrics.calculate(trades.stream().filter(t -> t.plan().getSetup()==setup).toList()));
        return new BacktestResult(config,histories.size(),evaluations.size(),List.copyOf(evaluations),List.copyOf(trades),
                BacktestMetrics.calculate(trades),Collections.unmodifiableMap(groups),Collections.unmodifiableMap(exclusions));
    }
}
