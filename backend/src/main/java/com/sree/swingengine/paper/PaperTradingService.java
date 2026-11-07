package com.sree.swingengine.paper;

import com.sree.swingengine.analysis.AnalysisService;
import com.sree.swingengine.analysis.risk.RiskStrength;
import com.sree.swingengine.analysis.strategy.StrategyAnalysisResult.Setup;
import com.sree.swingengine.repository.StockRepository;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.time.LocalDate;
import java.util.*;

@Slf4j @Service
public class PaperTradingService {
    private static final List<PaperSignalStatus> ACTIVE=List.of(PaperSignalStatus.WAITING_FOR_ENTRY,PaperSignalStatus.FILLED);
    private final StockRepository stocks;private final AnalysisService analysis;private final PaperJournalService journalService;
    private final PaperExecutionService execution;private final PaperSignalRepository signals;private final PaperTradingProperties properties;
    private final PaperPortfolioService portfolios;
    public PaperTradingService(StockRepository stocks,AnalysisService analysis,PaperJournalService journalService,
                               PaperExecutionService execution,PaperSignalRepository signals,PaperTradingProperties properties,
                               PaperPortfolioService portfolios){
        this.stocks=stocks;this.analysis=analysis;this.journalService=journalService;this.execution=execution;this.signals=signals;this.properties=properties;this.portfolios=portfolios;}

    /** Initializes the shared account only for an existing journal; does not analyze, signal, execute, or advance the watermark. */
    @Transactional public PaperPortfolio initializePortfolioOnly(){
        var policy=properties.requirePortfolioPolicy();
        var journal=journalService.requireExistingProductionJournal();
        return portfolios.openOrGet(journal,policy);
    }

    @Transactional public PaperDailySummary processSession(LocalDate session,boolean evaluationDataFinal){
        Objects.requireNonNull(session);var policy=properties.requirePortfolioPolicy();var profile=policy.accountRiskProfile();
        var journal=journalService.openOrGet(session);portfolios.openOrGet(journal,policy);
        portfolios.markAtOpen(journal,session);
        int ok=0,failed=0,newSignals=0,breakouts=0,pullbacks=0,actionable=0,riskUnavailable=0,stale=0;
        var rejectedByReason = new TreeMap<String,Integer>();
        var universe=stocks.findAllByActiveTrue().stream().sorted(Comparator.comparing(s->s.getSymbol()==null?"":s.getSymbol())).toList();
        for(var stock:universe){try{
            var a=analysis.analyze(stock,session);ok++;
            if(a.getRisk()==null||a.getRisk().getStrength()==RiskStrength.UNAVAILABLE){
                riskUnavailable++; reject(rejectedByReason,"RISK_UNAVAILABLE"); continue;
            }
            var p=a.getTradePlan();
            if(p==null){
                reject(rejectedByReason,"NO_TRADE_PLAN"); continue;
            }
            if(p.getStatus()!=com.sree.swingengine.analysis.planning.TradePlan.Status.ACTIONABLE){
                var reason=p.getInvalidationReason();
                if(reason!=null&&reason.toLowerCase(Locale.ROOT).contains("stale"))stale++;
                reject(rejectedByReason,reason==null?"NO_ACTIONABLE_PLAN":reason);
                continue;
            }
            var capture=journalService.capture(journal,a,profile,evaluationDataFinal);
            if(capture.created()){actionable++;newSignals++;if(p.getSetup()==Setup.BREAKOUT)breakouts++;if(p.getSetup()==Setup.PULLBACK)pullbacks++;}
        }catch(RuntimeException e){failed++;reject(rejectedByReason,"ANALYSIS_ERROR");log.warn("Paper analysis failed for {} on {}",stock.getSymbol(),session,e);}}
        int filled=0,targets=0,stops=0,expired=0,timeouts=0;
        var previousWatermark=journal.getLastProcessedSession();
        for(var signal:signals.findByStatusIn(ACTIVE).stream().filter(s->s.getStrategyVersion()==StrategyVersion.production()
                &&!s.getEvaluationDate().isBefore(journal.getStartSession())&&!s.getEvaluationDate().isAfter(session))
                .sorted(Comparator.comparing(PaperSignal::getEvaluationDate).thenComparing(PaperSignal::getSymbol)).toList()){
            var u=execution.update(signal,session,previousWatermark);
            if(u.result()!=null&&u.before()==PaperSignalStatus.WAITING_FOR_ENTRY&&u.result().filled()
                    &&session.equals(u.result().entryDate()))filled++;
            if(u.before()!=u.after())switch(u.after()){
                case TARGET_HIT->targets++;case STOPPED->stops++;case ENTRY_EXPIRED->expired++;case TIMEOUT->timeouts++;default->{} }
        }
        portfolios.markToMarket(journal,session);
        journalService.markProcessed(journal,session);
        var portfolio = portfolios.snapshot(journal);
        return new PaperDailySummary(session,universe.size(),ok,failed,newSignals,breakouts,pullbacks,actionable,
                filled,targets,stops,expired,timeouts,(int)signals.countByStatusIn(ACTIVE),riskUnavailable,stale,
                portfolio.openPositions(),portfolio.cash(),portfolio.equity(),portfolio.realizedPnl(),
                portfolio.unrealizedPnl(),portfolio.grossExposure(),rejectedByReason,journal.getLastProcessedSession());
    }

    private static void reject(Map<String,Integer> reasons,String reason) {
        reasons.merge(reason,1,Integer::sum);
    }
}
