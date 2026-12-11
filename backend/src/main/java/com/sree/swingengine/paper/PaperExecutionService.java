package com.sree.swingengine.paper;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sree.swingengine.analysis.planning.TradePlan;
import com.sree.swingengine.backtest.*;
import com.sree.swingengine.entity.DailyPrice;
import com.sree.swingengine.market.calendar.NseTradingCalendar;
import com.sree.swingengine.repository.DailyPriceRepository;
import com.sree.swingengine.repository.StockRepository;
import org.springframework.stereotype.Service;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.annotation.Transactional;
import lombok.extern.slf4j.Slf4j;
import java.math.*;
import java.time.LocalDate;
import java.util.*;

@Slf4j @Service
public class PaperExecutionService {
    public record Update(PaperSignalStatus before,PaperSignalStatus after,BacktestTrade result) {}
    private final PaperTradeRepository trades;private final PaperSignalRepository signals;private final DailyPriceRepository prices;
    private final StockRepository stocks;
    private final NseTradingCalendar calendar;private final TradeSimulator simulator;private final ObjectMapper json;
    private final PaperEntryTimingGuard timingGuard;
    private final PaperPortfolioService portfolioService;
    @Autowired
    public PaperExecutionService(PaperTradeRepository trades,PaperSignalRepository signals,DailyPriceRepository prices,StockRepository stocks,
                                 NseTradingCalendar calendar,TradeSimulator simulator,ObjectMapper json,PaperEntryTimingGuard timingGuard,
                                 PaperPortfolioService portfolioService){
        this.trades=trades;this.signals=signals;this.prices=prices;this.stocks=stocks;this.calendar=calendar;this.simulator=simulator;
        this.json=json;this.timingGuard=timingGuard;this.portfolioService=portfolioService;}
    public PaperExecutionService(PaperTradeRepository trades,PaperSignalRepository signals,DailyPriceRepository prices,StockRepository stocks,
                                 NseTradingCalendar calendar,TradeSimulator simulator,ObjectMapper json,PaperEntryTimingGuard timingGuard){
        this(trades,signals,prices,stocks,calendar,simulator,json,timingGuard,null);
    }

    @Transactional public Update update(PaperSignal signal,LocalDate throughSession,LocalDate lastProcessedSession){
        var before=signal.getStatus();if(before.terminal())return new Update(before,before,null);
        if(throughSession.isBefore(signal.getEvaluationDate()))throw new IllegalArgumentException("Cannot evaluate paper outcome before its signal");
        var trade=trades.findBySignal(signal).orElseThrow();
        if(before==PaperSignalStatus.WAITING_FOR_ENTRY){
            var rejection=timingGuard.rejectionReason(signal,throughSession,lastProcessedSession,trade.getEntryExpirySessions());
            if(rejection!=null){
                var rejectedSession=firstEntryOr(throughSession,signal);
                trade.rejectEntry(rejectedSession,rejection);signal.transition(PaperSignalStatus.UNAVAILABLE);
                trades.save(trade);signals.save(signal);log.warn("Paper entry rejected for {} on {}: {}",signal.getSymbol(),rejectedSession,rejection);
                return new Update(before,signal.getStatus(),null);
            }
        }
        var costs=new BacktestConfig.Costs(true,trade.getEntrySlippageBps(),trade.getExitSlippageBps(),trade.getFeeBpsPerSide());
        var config=new BacktestConfig(signal.getEvaluationDate(),throughSession,BacktestConfig.DEFAULT_WARMUP,
                trade.getEntryExpirySessions(),trade.getMaxHoldingSessions(),costs);
        var sessions=calendar.tradingSessionsBetween(signal.getEvaluationDate(),throughSession);
        var stock=stocks.findBySymbol(signal.getSymbol()).orElseThrow(()->new IllegalStateException("Unknown paper symbol "+signal.getSymbol()));
        var history=prices.findByStockOrderByTradingDateAsc(stock);
        var plan=plan(signal);
        List<LocalDate> executionSessions=sessions;
        BacktestTrade result;
        if(before==PaperSignalStatus.FILLED){
            if(trade.getActualEntryDate()==null||trade.getRawEntryPrice()==null||trade.getActualEntryFill()==null)
                throw new IllegalStateException("Filled paper trade is missing its immutable entry snapshot");
            if(lastProcessedSession!=null&&!throughSession.isAfter(lastProcessedSession))return new Update(before,before,null);
            executionSessions=sessions.stream().filter(d->d.isAfter(trade.getActualEntryDate())
                    &&(lastProcessedSession==null||d.isAfter(lastProcessedSession))).toList();
            if(executionSessions.isEmpty())return new Update(before,before,null);
            result=continueOpenPosition(plan,history,executionSessions,config,trade);
            if(result.exitReason()==BacktestTrade.ExitReason.UNAVAILABLE||result.exitReason()==BacktestTrade.ExitReason.INVALID)
                throw new IllegalStateException("Open paper position cannot be safely advanced: "+result.reason());
        }else result=simulator.simulate(plan,history,sessions,config);
        if(before==PaperSignalStatus.WAITING_FOR_ENTRY&&result.filled()){
            var rejection=timingGuard.proposedEntryRejection(signal,result.entryDate());
            if(rejection!=null){
                trade.rejectEntry(result.entryDate(),rejection);signal.transition(PaperSignalStatus.UNAVAILABLE);
                trades.save(trade);signals.save(signal);log.warn("Paper entry rejected for {} on {}: {}",signal.getSymbol(),result.entryDate(),rejection);
                return new Update(before,signal.getStatus(),null);
            }
        }
        if(result.filled()&&portfolioService!=null){
            var decision=portfolioService.recordFill(signal,trade,result,before==PaperSignalStatus.WAITING_FOR_ENTRY);
            if(!decision.accepted()){
                var reason="PORTFOLIO_RISK_LIMIT: "+decision.reason();trade.rejectEntry(result.entryDate(),reason);
                signal.transition(PaperSignalStatus.UNAVAILABLE);trades.save(trade);signals.save(signal);
                return new Update(before,signal.getStatus(),null);
            }
        }
        if(result.completed()&&portfolioService!=null)portfolioService.recordExit(signal,result);
        var excursion=excursion(result,history,executionSessions);trade.apply(result,excursion);var after=status(result);
        // A fill and exit may occur in one daily bar/run; preserve the lifecycle without inventing an extra run.
        if(before==PaperSignalStatus.WAITING_FOR_ENTRY&&result.filled()&&after!=PaperSignalStatus.FILLED)
            signal.transition(PaperSignalStatus.FILLED);
        if(after!=signal.getStatus())signal.transition(after);trades.save(trade);signals.save(signal);
        if(result.filled()&&portfolioService!=null)portfolioService.recordHolding(signal,result.holdingSessions());
        return new Update(before,signal.getStatus(),result);
    }


    /** Advances a filled paper trade from its frozen database entry; never replays the entry session. */
    private BacktestTrade continueOpenPosition(TradePlan plan,List<DailyPrice> history,List<LocalDate> sessions,
                                               BacktestConfig config,PaperTrade trade){
        var entryDate=trade.getActualEntryDate();var rawEntry=trade.getRawEntryPrice();var entryFill=trade.getActualEntryFill();
        int holding=trade.getHoldingSessions();
        var risk=plan.getEntryPrice()==null||plan.getStopLoss()==null?null:plan.getEntryPrice().subtract(plan.getStopLoss());
        if(entryDate==null||!positive(rawEntry)||!positive(entryFill)||!positive(plan.getEntryPrice())
                ||!positive(plan.getStopLoss())||!positive(plan.getTarget1())||risk==null||risk.signum()<=0
                ||plan.getStopLoss().compareTo(plan.getEntryPrice())>=0||plan.getTarget1().compareTo(plan.getEntryPrice())<=0
                ||holding<1||holding>=config.maxHoldingSessions())
            return continuationUnavailable(plan,entryDate,rawEntry,entryFill,holding,risk,"Invalid persisted open-position state");
        var byDate=new HashMap<LocalDate,DailyPrice>();var duplicates=new HashSet<LocalDate>();
        for(var price:history)if(price!=null&&price.getTradingDate()!=null&&byDate.put(price.getTradingDate(),price)!=null)
            duplicates.add(price.getTradingDate());
        for(var date:sessions.stream().filter(d->d.isAfter(entryDate)&&!d.isAfter(config.end())).distinct().sorted().toList()){
            var bar=byDate.get(date);
            if(duplicates.contains(date)||!validOutcomeBar(bar))
                return continuationUnavailable(plan,entryDate,rawEntry,entryFill,holding,risk,"Missing/invalid outcome session "+date);
            holding++;
            if(bar.getVolume()==0){
                if(holding==config.maxHoldingSessions())
                    return continuationUnavailable(plan,entryDate,rawEntry,entryFill,holding,risk,"No volume at mandatory timeout");
                continue;
            }
            BigDecimal exit=null;BacktestTrade.ExitReason reason=null;
            if(bar.getOpen().compareTo(plan.getStopLoss())<=0){exit=bar.getOpen();reason=BacktestTrade.ExitReason.STOP;}
            else if(bar.getOpen().compareTo(plan.getTarget1())>=0){exit=plan.getTarget1();reason=BacktestTrade.ExitReason.TARGET;}
            if(exit==null&&bar.getLow().compareTo(plan.getStopLoss())<=0){exit=plan.getStopLoss();reason=BacktestTrade.ExitReason.STOP;}
            if(exit==null&&bar.getHigh().compareTo(plan.getTarget1())>=0){exit=plan.getTarget1();reason=BacktestTrade.ExitReason.TARGET;}
            if(exit==null&&holding==config.maxHoldingSessions()){exit=bar.getClose();reason=BacktestTrade.ExitReason.TIMEOUT;}
            if(exit!=null){
                var fill=exit.multiply(BigDecimal.ONE.subtract(config.costs().exitSlippageBps().movePointLeft(4)));
                var fees=entryFill.add(fill).multiply(trade.getFeeBpsPerSide().movePointLeft(4));
                var gross=exit.subtract(rawEntry);var net=fill.subtract(entryFill).subtract(fees);
                return new BacktestTrade(plan,entryDate,rawEntry,entryFill,date,exit,fill,reason,holding,gross,fees,net,risk,
                        net.divide(risk,MathContext.DECIMAL128),"Continued persisted entry; adverse-first OHLC; original planned risk retained");
            }
        }
        return continuationUnavailable(plan,entryDate,rawEntry,entryFill,holding,risk,"No new outcome session; position remains open",
                BacktestTrade.ExitReason.DATA_END);
    }
    private BacktestTrade continuationUnavailable(TradePlan plan,LocalDate entryDate,BigDecimal rawEntry,BigDecimal entryFill,
                                                  int holding,BigDecimal risk,String reason){
        return continuationUnavailable(plan,entryDate,rawEntry,entryFill,holding,risk,reason,BacktestTrade.ExitReason.UNAVAILABLE);
    }
    private BacktestTrade continuationUnavailable(TradePlan plan,LocalDate entryDate,BigDecimal rawEntry,BigDecimal entryFill,
                                                  int holding,BigDecimal risk,String reason,BacktestTrade.ExitReason exitReason){
        return new BacktestTrade(plan,entryDate,rawEntry,entryFill,null,null,null,exitReason,holding,null,null,null,risk,null,reason);
    }
    private static boolean positive(BigDecimal value){return value!=null&&value.signum()>0;}
    private boolean validOutcomeBar(DailyPrice p){
        return p!=null&&p.getTradingDate()!=null&&positive(p.getOpen())&&positive(p.getClose())&&positive(p.getHigh())&&positive(p.getLow())
                &&p.getHigh().compareTo(p.getLow())>=0&&p.getHigh().compareTo(p.getOpen().max(p.getClose()))>=0
                &&p.getLow().compareTo(p.getOpen().min(p.getClose()))<=0&&p.getVolume()!=null&&p.getVolume()>=0;
    }

    private LocalDate firstEntryOr(LocalDate fallback,PaperSignal signal){
        try{return calendar.nextTradingSession(signal.getEvaluationDate());}catch(RuntimeException ignored){return fallback;}
    }

    private TradePlan plan(PaperSignal s){
        try{return TradePlan.builder().symbol(s.getSymbol()).evaluationDate(s.getEvaluationDate()).tradingDate(s.getTradingDate())
                .setup(s.getSetupType()).setupScore(s.getSetupScore()).status(TradePlan.Status.ACTIONABLE).entryMethod(s.getEntryMethod())
                .entryPrice(s.getPlannedEntry()).stopLoss(s.getStopLoss()).target1(s.getTarget1()).target2(s.getTarget2())
                .riskPerShare(s.getRiskPerShare()).rewardRisk1(s.getRewardRisk1()).rewardRisk2(s.getRewardRisk2())
                .reasons(json.readValue(s.getReasonsJson(),new TypeReference<List<String>>(){}))
                .calculationBreakdown(json.readValue(s.getCalculationBreakdownJson(),new TypeReference<Map<String,BigDecimal>>(){})).build();
        }catch(Exception e){throw new IllegalStateException("Frozen paper plan cannot be reconstructed",e);}
    }
    private PaperSignalStatus status(BacktestTrade r){
        if(r.completed())return switch(r.exitReason()){case STOP->PaperSignalStatus.STOPPED;case TARGET->PaperSignalStatus.TARGET_HIT;case TIMEOUT->PaperSignalStatus.TIMEOUT;default->throw new IllegalStateException();};
        if(r.exitReason()==BacktestTrade.ExitReason.ENTRY_EXPIRED)return PaperSignalStatus.ENTRY_EXPIRED;
        if(r.exitReason()==BacktestTrade.ExitReason.INVALID||r.exitReason()==BacktestTrade.ExitReason.UNAVAILABLE)return PaperSignalStatus.UNAVAILABLE;
        return r.filled()?PaperSignalStatus.FILLED:PaperSignalStatus.WAITING_FOR_ENTRY;
    }

    static PaperTrade.Excursion excursion(BacktestTrade t,List<DailyPrice> prices,List<LocalDate> sessions){
        if(t==null||!t.filled()||t.initialRiskPerShare()==null||t.initialRiskPerShare().signum()<=0)return null;
        var byDate=new HashMap<LocalDate,DailyPrice>();for(var p:prices)if(p.getTradingDate()!=null)byDate.put(p.getTradingDate(),p);
        BigDecimal entry=t.rawEntryPrice(),risk=t.initialRiskPerShare(),best=entry,worst=entry,half=entry.add(risk.multiply(new BigDecimal("0.5")));
        LocalDate halfDate=null;boolean ambiguous=false;LocalDate end=t.exitDate()==null?sessions.getLast():t.exitDate();
        for(var date:sessions.stream().filter(d->!d.isBefore(t.entryDate())&&!d.isAfter(end)).toList()){
            var p=byDate.get(date);if(p==null)continue;boolean entryDay=date.equals(t.entryDate()),exitDay=date.equals(t.exitDate());
            boolean entryAtOpen=entryDay&&p.getOpen().compareTo(entry)==0;
            if(entryDay&&!entryAtOpen)ambiguous=true;
            if(!exitDay&&(date.isAfter(t.entryDate())||entryAtOpen)){best=best.max(p.getHigh());worst=worst.min(p.getLow());if(halfDate==null&&p.getHigh().compareTo(half)>=0)halfDate=date;}
            else if(!exitDay){best=best.max(p.getClose());worst=worst.min(p.getClose());if(halfDate==null&&p.getClose().compareTo(half)>=0)halfDate=date;}
            if(exitDay){best=best.max(t.rawExitPrice());worst=worst.min(t.rawExitPrice());
                if(t.exitReason()==BacktestTrade.ExitReason.TARGET&&halfDate==null)halfDate=date;
                if(t.exitReason()==BacktestTrade.ExitReason.STOP&&p.getHigh().compareTo(half)>=0)ambiguous=true;
                if(p.getLow().compareTo(t.plan().getStopLoss())<=0&&p.getHigh().compareTo(t.plan().getTarget1())>=0)ambiguous=true;}
        }
        return new PaperTrade.Excursion(best.subtract(entry).divide(risk,MathContext.DECIMAL128),
                entry.subtract(worst).divide(risk,MathContext.DECIMAL128),halfDate,ambiguous);
    }
}
