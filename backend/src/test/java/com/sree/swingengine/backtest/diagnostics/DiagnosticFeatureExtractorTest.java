package com.sree.swingengine.backtest.diagnostics;

import com.sree.swingengine.analysis.model.StockAnalysisResult;
import com.sree.swingengine.analysis.momentum.MomentumAnalysisResult;
import com.sree.swingengine.analysis.overall.OverallScoreResult;
import com.sree.swingengine.analysis.planning.TradePlan;
import com.sree.swingengine.analysis.risk.*;
import com.sree.swingengine.analysis.strategy.StrategyAnalysisResult;
import com.sree.swingengine.analysis.trend.TrendAnalysisResult;
import com.sree.swingengine.analysis.volume.VolumeAnalysisResult;
import com.sree.swingengine.backtest.*;
import com.sree.swingengine.entity.*;
import com.sree.swingengine.market.enums.TrendDirection;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.*;

import static org.assertj.core.api.Assertions.assertThat;

class DiagnosticFeatureExtractorTest {
    final LocalDate signal=LocalDate.parse("2026-01-01"),entry=signal.plusDays(1),middle=signal.plusDays(2),exit=signal.plusDays(3);
    final DiagnosticFeatureExtractor extractor=new DiagnosticFeatureExtractor();

    @Test void futureOutcomeBarsCannotAlterSignalFeaturesAndOutcomeFieldsRemainSeparate() {
        var history=history();var trade=trade(StrategyAnalysisResult.Setup.BREAKOUT,-1);
        var evaluation=evaluation(trade.plan());var sessions=List.of(signal,entry,middle,exit);
        var first=extractor.extract(trade,evaluation,history,sessions);
        history.prices().stream().filter(p->middle.equals(p.getTradingDate())).findFirst().orElseThrow().setHigh(n("115"));
        history.indicators().stream().filter(i->middle.equals(i.getTradingDate())).findFirst().orElseThrow().setRsi14(n("99"));
        var second=extractor.extract(trade,evaluation,history,sessions);
        assertThat(second.signal()).isEqualTo(first.signal());
        assertThat(second.outcome().mfeR()).isGreaterThan(first.outcome().mfeR());
        assertThat(first.signal().breakoutDistanceAtr()).isNotNull();
        assertThat(first.signal().pullbackDepthAtr()).isNull();
        assertThat(first.identity().classification()).isEqualTo(DiagnosticTrade.Outcome.LOSS);
    }

    @Test void pullbackExtractionPopulatesOnlyPullbackSpecificFieldsAndClassifiesWinner() {
        var trade=trade(StrategyAnalysisResult.Setup.PULLBACK,1);
        var row=extractor.extract(trade,evaluation(trade.plan()),history(),List.of(signal,entry,middle,exit));
        assertThat(row.signal().pullbackDepthAtr()).isNotNull();
        assertThat(row.signal().recoveryCandleAtr()).isNotNull();
        assertThat(row.signal().breakoutDistanceAtr()).isNull();
        assertThat(row.identity().classification()).isEqualTo(DiagnosticTrade.Outcome.WIN);
    }

    private BacktestEngine.History history(){
        var stock=Stock.builder().symbol("TEST").active(true).build();
        var prices=new ArrayList<DailyPrice>();var indicators=new ArrayList<DailyIndicator>();
        for(int i=20;i>=0;i--){var date=signal.minusDays(i);prices.add(price(date,"99","100","98","99",1000));
            indicators.add(indicator(date));}
        prices.set(20,price(signal,"100","106","99","105",2000));
        prices.add(price(entry,"100.5","104","99","102",1000));
        prices.add(price(middle,"102","106","95","104",1000));
        prices.add(price(exit,"96","98","94","95.5",1000));
        indicators.add(indicator(entry));indicators.add(indicator(middle));indicators.add(indicator(exit));
        return new BacktestEngine.History(stock,prices,indicators);
    }
    private DailyPrice price(LocalDate d,String o,String h,String l,String c,long v){return DailyPrice.builder().tradingDate(d)
            .open(n(o)).high(n(h)).low(n(l)).close(n(c)).volume(v).build();}
    private DailyIndicator indicator(LocalDate d){return DailyIndicator.builder().tradingDate(d).ema20(n("100")).ema50(n("95"))
            .ema200(n("90")).adx(n("30")).plusDi(n("25")).minusDi(n("15")).atr14(n("5"))
            .rsi14(n("60")).macd(n("2")).macdSignal(n("1")).macdHistogram(n("1"))
            .stochasticK(n("60")).stochasticD(n("50")).mfi(n("55")).obv(n("10000"))
            .relativeVolume(n("2")).volumeSma20(n("1000")).supertrendDirection(TrendDirection.BUY).build();}
    private BacktestTrade trade(StrategyAnalysisResult.Setup setup,double realized){
        var plan=TradePlan.builder().symbol("TEST").evaluationDate(signal).tradingDate(signal).setup(setup).setupScore(90)
                .status(TradePlan.Status.ACTIONABLE).entryMethod(setup==StrategyAnalysisResult.Setup.BREAKOUT?
                        TradePlan.EntryMethod.RESISTANCE_RETEST_LIMIT:TradePlan.EntryMethod.RECOVERY_HIGH_STOP)
                .entryPrice(n("100.5")).stopLoss(n("95.5")).riskPerShare(n("5")).target1(n("110.5"))
                .target2(n("115.5")).rewardRisk1(n("2")).rewardRisk2(n("3")).calculationBreakdown(Map.of()).build();
        var reason=realized>0?BacktestTrade.ExitReason.TARGET:BacktestTrade.ExitReason.STOP;
        var rawExit=realized>0?n("110.5"):n("95.5");
        return new BacktestTrade(plan,entry,n("100.5"),n("100.5"),exit,rawExit,rawExit,reason,3,null,null,null,n("5"),
                BigDecimal.valueOf(realized),"test");
    }
    private BacktestResult.Evaluation evaluation(TradePlan plan){
        var analysis=StockAnalysisResult.builder().trend(TrendAnalysisResult.builder().score(80).build())
                .momentum(MomentumAnalysisResult.builder().score(70).build()).volume(VolumeAnalysisResult.builder().score(60).build())
                .risk(RiskAnalysisResult.builder().score(75).strength(RiskStrength.STRONG).atrPercent(4d)
                        .rangeExpansionRatio(1.2).maximumGapPercent(1d).build())
                .overall(OverallScoreResult.builder().finalScore(75d).build()).tradePlan(plan).build();
        return new BacktestResult.Evaluation("TEST",signal,"SIGNAL","test",analysis);
    }
    private static BigDecimal n(String value){return new BigDecimal(value);}
}
