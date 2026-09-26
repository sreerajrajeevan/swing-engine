package com.sree.swingengine.paper;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.math.*;
import java.util.*;
import java.util.stream.Collectors;

@Service
public class PaperPerformanceService {
    private final PaperSignalRepository signals;private final PaperTradeRepository trades;
    public PaperPerformanceService(PaperSignalRepository signals,PaperTradeRepository trades){this.signals=signals;this.trades=trades;}
    record Key(StrategyVersion version,com.sree.swingengine.analysis.strategy.StrategyAnalysisResult.Setup setup){}
    @Transactional(readOnly=true) public PaperPerformanceReport report(){
        var allSignals=signals.findAll();var bySignal=trades.findAll().stream().collect(Collectors.toMap(PaperTrade::getSignal,t->t));
        var groups=allSignals.stream().collect(Collectors.groupingBy(s->new Key(s.getStrategyVersion(),s.getSetupType()),LinkedHashMap::new,Collectors.toList()));
        var rows=new ArrayList<PaperPerformanceReport.Row>();groups.forEach((key,group)->{
            var completed=group.stream().filter(s->Set.of(PaperSignalStatus.STOPPED,PaperSignalStatus.TARGET_HIT,PaperSignalStatus.TIMEOUT).contains(s.getStatus())).toList();
            var rs=completed.stream().map(bySignal::get).filter(Objects::nonNull).map(PaperTrade::getRealizedR).filter(Objects::nonNull).toList();
            int wins=(int)rs.stream().filter(r->r.signum()>0).count(),losses=(int)rs.stream().filter(r->r.signum()<0).count(),even=rs.size()-wins-losses;
            var positive=rs.stream().filter(r->r.signum()>0).reduce(BigDecimal.ZERO,BigDecimal::add);
            var negative=rs.stream().filter(r->r.signum()<0).reduce(BigDecimal.ZERO,BigDecimal::add);
            int stops=(int)group.stream().filter(s->s.getStatus()==PaperSignalStatus.STOPPED).count();
            int targets=(int)group.stream().filter(s->s.getStatus()==PaperSignalStatus.TARGET_HIT).count();
            int timeouts=(int)group.stream().filter(s->s.getStatus()==PaperSignalStatus.TIMEOUT).count();
            var holding=completed.stream().map(bySignal::get).filter(Objects::nonNull).map(PaperTrade::getHoldingSessions).reduce(0,Integer::sum);
            int n=rs.size();var sample=n<30?PaperPerformanceReport.SampleStatus.INSUFFICIENT_SAMPLE:n<50?PaperPerformanceReport.SampleStatus.EARLY_SAMPLE:PaperPerformanceReport.SampleStatus.MEANINGFUL_SAMPLE;
            rows.add(new PaperPerformanceReport.Row(key.version(),key.setup(),group.stream().map(PaperSignal::getEvaluationDate).min(Comparator.naturalOrder()).orElse(null),
                    group.stream().map(PaperSignal::getEvaluationDate).max(Comparator.naturalOrder()).orElse(null),group.size(),
                    (int)group.stream().filter(s->bySignal.get(s)!=null&&bySignal.get(s).getActualEntryDate()!=null).count(),n,
                    (int)group.stream().filter(s->s.getStatus()==PaperSignalStatus.FILLED).count(),
                    (int)group.stream().filter(s->s.getStatus()==PaperSignalStatus.ENTRY_EXPIRED).count(),wins,losses,even,
                    ratio(BigDecimal.valueOf(wins),n),ratio(positive.add(negative),n),ratio(positive,wins),ratio(negative,losses),
                    losses==0?null:positive.divide(negative.negate(),MathContext.DECIMAL128),ratio(BigDecimal.valueOf(stops),n),
                    ratio(BigDecimal.valueOf(targets),n),ratio(BigDecimal.valueOf(timeouts),n),ratio(BigDecimal.valueOf(holding),n),
                    (int)group.stream().map(PaperSignal::getSymbol).distinct().count(),sample));
        });
        rows.sort(Comparator.comparing((PaperPerformanceReport.Row r)->r.strategyVersion().name()).thenComparing(r->r.setup().name()));
        return new PaperPerformanceReport(List.copyOf(rows));
    }
    static BigDecimal ratio(BigDecimal a,int n){return n==0?null:a.divide(BigDecimal.valueOf(n),MathContext.DECIMAL128);}
}
