package com.sree.swingengine.backtest.redesign;

import com.sree.swingengine.backtest.*;
import com.sree.swingengine.market.calendar.NseTradingCalendar;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.*;
import java.nio.file.*;
import java.io.IOException;

/** Hard TRAIN cap and immutable chronological folds. No external date overrides. */
public final class TrainV2Protocol {
    private TrainV2Protocol() {}
    public enum Fold { DEVELOPMENT, FORWARD_1, FORWARD_2 }
    public record Window(Fold fold, List<LocalDate> sessions) {
        public Window { sessions=List.copyOf(sessions); }
        public LocalDate start() { return sessions.getFirst(); }
        public LocalDate end() { return sessions.getLast(); }
        public BacktestConfig config() { return BacktestConfig.defaults(start(),end(),
                new BacktestConfig.Costs(true,new BigDecimal("5"),new BigDecimal("5"),new BigDecimal("10"))); }
    }
    public static Window window(Fold fold) {
        var all=NseTradingCalendar.loadDefault().tradingSessionsBetween(LocalDate.of(2025,7,1),LocalDate.of(2026,3,23));
        if(all.size()!=182) throw new IllegalStateException("Frozen TRAIN session count changed");
        var sessions=switch(fold) {
            case DEVELOPMENT -> all.subList(0,91);
            case FORWARD_1 -> all.subList(91,137);
            case FORWARD_2 -> all.subList(137,182);
        };
        var expectedEnd=switch(fold) {
            case DEVELOPMENT -> LocalDate.of(2025,11,11);
            case FORWARD_1 -> LocalDate.of(2026,1,16);
            case FORWARD_2 -> LocalDate.of(2026,3,23);
        };
        var result=new Window(fold,sessions);
        if(!result.end().equals(expectedEnd)) throw new IllegalStateException("Frozen fold boundary changed");
        return result;
    }
    public static void requireBoundedHistory(Window window, BacktestEngine.History history) {
        if(history.prices().stream().anyMatch(p->p.getTradingDate().isAfter(window.end()))
                ||history.indicators().stream().anyMatch(i->i.getTradingDate().isAfter(window.end())))
            throw new IllegalArgumentException("History exceeds authorized fold; future folds remain locked");
    }
    public static Window authorize(Fold fold, String frozenSpec, ForwardEvidence evidence) {
        if(fold!=Fold.DEVELOPMENT && !FrozenBreakoutV2.SPEC.equals(frozenSpec))
            throw new IllegalStateException("Freeze one candidate before forward access");
        if(fold==Fold.FORWARD_2 && (evidence==null||!evidence.passed||!evidence.spec.equals(frozenSpec)))
            throw new IllegalStateException("FORWARD-2 locked: matching frozen candidate must pass FORWARD-1");
        return window(fold);
    }
    /** Can only be produced by evaluating actual FORWARD-1 trades; no manual pass constructor. */
    public static final class ForwardEvidence {
        private final String spec;
        private final boolean passed;
        private final List<String> failures;
        private ForwardEvidence(String spec,List<String> failures) {
            this.spec=Objects.requireNonNull(spec);this.failures=List.copyOf(failures);this.passed=failures.isEmpty();
        }
        public boolean passed() { return passed; }
        public List<String> failures() { return failures; }
    }
    public static ForwardEvidence evaluateForward1(String spec,List<BacktestTrade> baseline,List<BacktestTrade> candidate) {
        for(var t:java.util.stream.Stream.concat(baseline.stream(),candidate.stream()).toList()) {
            var w=window(Fold.FORWARD_1);
            if(t.plan().getSetup()!=com.sree.swingengine.analysis.strategy.StrategyAnalysisResult.Setup.BREAKOUT
                    ||t.plan().getEvaluationDate().isBefore(w.start())||t.plan().getEvaluationDate().isAfter(w.end())
                    ||(t.entryDate()!=null&&(t.entryDate().isBefore(w.start())||t.entryDate().isAfter(w.end())))
                    ||(t.exitDate()!=null&&(t.exitDate().isBefore(w.start())||t.exitDate().isAfter(w.end()))))
                throw new IllegalArgumentException("FORWARD-1 evidence only");
        }
        return new ForwardEvidence(spec,gateFailures(baseline,candidate));
    }
    public static void claimForwardRun(Path marker) throws IOException {
        Files.writeString(marker,FrozenBreakoutV2.SPEC+"\n",StandardOpenOption.CREATE_NEW,StandardOpenOption.WRITE);
    }
    public static List<String> gateFailures(List<BacktestTrade> baseline,List<BacktestTrade> candidate) {
        var b=BacktestMetrics.calculate(baseline);var c=BacktestMetrics.calculate(candidate);
        var closed=candidate.stream().filter(BacktestTrade::completed).toList();
        var failures=new ArrayList<String>();
        if(c.completedTrades()<20) failures.add("fewer than 20 completed trades");
        if(closed.stream().map(t->t.plan().getSymbol()).distinct().count()<15) failures.add("fewer than 15 symbols");
        if(c.completedTrades()<.4*b.completedTrades()) failures.add("retains less than 40% of baseline");
        if(c.expectancyR()==null||b.expectancyR()==null||c.expectancyR().signum()<=0
                ||c.expectancyR().subtract(b.expectancyR()).compareTo(new BigDecimal("0.10"))<0) failures.add("expectancy gate");
        if(c.profitFactor()==null||b.profitFactor()==null||c.profitFactor().compareTo(new BigDecimal("1.15"))<0
                ||c.profitFactor().compareTo(b.profitFactor())<=0) failures.add("profit factor gate");
        if(c.averageLosingR()==null||b.averageLosingR()==null||c.averageLosingR().abs()
                .compareTo(b.averageLosingR().abs().multiply(new BigDecimal("1.10")))>0) failures.add("average loss gate");
        var net=new TreeMap<String,BigDecimal>();var positive=new TreeMap<String,BigDecimal>();
        for(var t:closed){net.merge(t.plan().getSymbol(),t.realizedR(),BigDecimal::add);
            if(t.realizedR().signum()>0) positive.merge(t.plan().getSymbol(),t.realizedR(),BigDecimal::add);}
        var sum=positive.values().stream().reduce(BigDecimal.ZERO,BigDecimal::add);
        if(sum.signum()==0||positive.values().stream().anyMatch(v->v.compareTo(sum.multiply(new BigDecimal(".35")))>0)) failures.add("winner concentration gate");
        var top=net.entrySet().stream().sorted(Map.Entry.<String,BigDecimal>comparingByValue().reversed()
                .thenComparing(Map.Entry.comparingByKey())).limit(2).map(Map.Entry::getKey).toList();
        var remainder=BacktestMetrics.calculate(closed.stream().filter(t->!top.contains(t.plan().getSymbol())).toList());
        if(remainder.expectancyR()==null||remainder.expectancyR().signum()<=0) failures.add("top-two exclusion gate");
        return List.copyOf(failures);
    }
}
