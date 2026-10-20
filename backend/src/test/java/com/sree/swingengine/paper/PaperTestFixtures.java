package com.sree.swingengine.paper;

import com.sree.swingengine.analysis.model.StockAnalysisResult;
import com.sree.swingengine.analysis.momentum.*;
import com.sree.swingengine.analysis.overall.OverallScoreResult;
import com.sree.swingengine.analysis.planning.TradePlan;
import com.sree.swingengine.analysis.risk.*;
import com.sree.swingengine.analysis.strategy.StrategyAnalysisResult;
import com.sree.swingengine.analysis.trend.*;
import com.sree.swingengine.analysis.volume.*;
import com.sree.swingengine.entity.*;
import java.math.BigDecimal;
import java.time.*;
import java.util.*;

final class PaperTestFixtures {
    private PaperTestFixtures(){}
    static BigDecimal n(String x){return new BigDecimal(x);}
    static Stock stock(){return Stock.builder().symbol("TEST").companyName("Test").active(true).nifty500(true).build();}
    static TradePlan plan(LocalDate date,TradePlan.EntryMethod method){return TradePlan.builder().symbol("TEST")
            .evaluationDate(date).tradingDate(date).setup(method==TradePlan.EntryMethod.RESISTANCE_RETEST_LIMIT
                    ?StrategyAnalysisResult.Setup.BREAKOUT:StrategyAnalysisResult.Setup.PULLBACK).setupScore(80)
            .status(TradePlan.Status.ACTIONABLE).entryMethod(method).entryPrice(n("100")).stopLoss(n("90"))
            .target1(n("120")).target2(n("130")).riskPerShare(n("10")).rewardRisk1(n("2")).rewardRisk2(n("3"))
            .reasons(List.of("frozen reason")).calculationBreakdown(Map.of("ATR14",n("2"))).build();}
    static StockAnalysisResult analysis(LocalDate date,TradePlan.EntryMethod method){var p=plan(date,method);return StockAnalysisResult.builder()
            .stock(stock()).trend(TrendAnalysisResult.builder().score(80).strength(TrendStrength.STRONG).build())
            .momentum(MomentumAnalysisResult.builder().score(60).strength(MomentumStrength.STRONG).build())
            .volume(VolumeAnalysisResult.builder().score(55).strength(VolumeStrength.STRONG).build())
            .risk(RiskAnalysisResult.builder().score(75).strength(RiskStrength.STRONG).reasons(List.of("available")).build())
            .overall(OverallScoreResult.builder().finalScore(74d).build())
            .strategy(StrategyAnalysisResult.builder().status(StrategyAnalysisResult.Status.DETECTED).setup(p.getSetup())
                    .score(80).evaluationDate(date).tradingDate(date).reasons(List.of("signal")).build())
            .tradePlan(p).build();}
    static PaperSignal signal(LocalDate date,TradePlan.EntryMethod method){return signal(date,method,
            date.atTime(18,0).atZone(ZoneId.of("Asia/Kolkata")).toInstant(),true);}
    static PaperSignal signal(LocalDate date,TradePlan.EntryMethod method,Instant createdAt,boolean dataFinal){
        return PaperSignal.freeze(PaperJournal.open(StrategyVersion.BASELINE_V1,date),StrategyVersion.BASELINE_V1,
                analysis(date,method),"[\"frozen reason\"]","{\"ATR14\":2}",null,createdAt,dataFinal);}
    static DailyPrice bar(Stock stock,LocalDate date,String o,String h,String l,String c){return DailyPrice.builder().stock(stock).tradingDate(date)
            .open(n(o)).high(n(h)).low(n(l)).close(n(c)).volume(1000L).build();}
}
