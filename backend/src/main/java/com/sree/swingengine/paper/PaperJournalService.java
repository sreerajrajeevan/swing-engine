package com.sree.swingengine.paper;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sree.swingengine.analysis.model.StockAnalysisResult;
import com.sree.swingengine.analysis.sizing.*;
import com.sree.swingengine.backtest.BacktestConfig;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.math.BigDecimal;
import java.time.*;

@Service
public class PaperJournalService {
    public static final BacktestConfig.Costs PAPER_COSTS=new BacktestConfig.Costs(true,new BigDecimal("5"),new BigDecimal("5"),new BigDecimal("10"));
    public record Capture(PaperSignal signal,boolean created) {}
    private final PaperJournalRepository journals;private final PaperSignalRepository signals;private final PaperTradeRepository trades;
    private final PositionSizer sizer;private final ObjectMapper json;private final Clock clock;
    @Autowired public PaperJournalService(PaperJournalRepository journals,PaperSignalRepository signals,PaperTradeRepository trades,
                                          PositionSizer sizer,ObjectMapper json){this(journals,signals,trades,sizer,json,Clock.systemUTC());}
    public PaperJournalService(PaperJournalRepository journals,PaperSignalRepository signals,PaperTradeRepository trades,
                               PositionSizer sizer,ObjectMapper json,Clock clock){this.journals=journals;this.signals=signals;this.trades=trades;this.sizer=sizer;this.json=json;this.clock=clock;}

    @Transactional public PaperJournal openOrGet(LocalDate session){
        var version=StrategyVersion.production();var existing=journals.findByStrategyVersion(version);
        if(existing.isPresent()){existing.get().requireProspective(session);return existing.get();}
        return journals.save(PaperJournal.open(version,session));
    }
    @Transactional(readOnly=true) public PaperJournal requireExistingProductionJournal(){
        return journals.findByStrategyVersion(StrategyVersion.production())
                .orElseThrow(()->new IllegalStateException("Cannot initialize paper portfolio without an existing prospective journal"));
    }
    @Transactional public Capture capture(PaperJournal journal,StockAnalysisResult analysis,AccountRiskProfile profile,
                                          boolean evaluationDataFinal){
        if(profile==null)throw new IllegalStateException("Cannot create a paper signal without explicit risk sizing settings");
        var p=analysis.getTradePlan();journal.requireProspective(p.getEvaluationDate());
        var existing=signals.findByStrategyVersionAndSymbolAndEvaluationDateAndSetupType(
                journal.getStrategyVersion(),p.getSymbol(),p.getEvaluationDate(),p.getSetup());
        if(existing.isPresent())return new Capture(existing.get(),false);
        PositionSizingResult sizing=profile==null?null:sizer.size(p,profile);
        try{
            var signal=PaperSignal.freeze(journal,journal.getStrategyVersion(),analysis,json.writeValueAsString(p.getReasons()),
                    json.writeValueAsString(p.getCalculationBreakdown()),sizing,Instant.now(clock),evaluationDataFinal);
            signal=signals.save(signal);
            trades.save(PaperTrade.pending(signal,PAPER_COSTS.entrySlippageBps(),PAPER_COSTS.exitSlippageBps(),
                    PAPER_COSTS.feeBpsPerSide(),BacktestConfig.DEFAULT_ENTRY_EXPIRY,BacktestConfig.DEFAULT_MAX_HOLDING));
            return new Capture(signal,true);
        }catch(JsonProcessingException e){throw new IllegalStateException("Cannot freeze paper signal JSON",e);}
    }
    @Transactional public void markProcessed(PaperJournal journal,LocalDate session){journal.markProcessed(session);journals.save(journal);}
}
