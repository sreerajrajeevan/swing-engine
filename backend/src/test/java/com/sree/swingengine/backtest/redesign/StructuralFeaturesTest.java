package com.sree.swingengine.backtest.redesign;

import com.sree.swingengine.analysis.planning.TradePlan;
import com.sree.swingengine.analysis.strategy.StrategyAnalysisResult.Setup;
import com.sree.swingengine.backtest.*;
import com.sree.swingengine.backtest.diagnostics.DiagnosticTrade;
import com.sree.swingengine.entity.*;
import com.sree.swingengine.market.enums.TrendDirection;
import org.junit.jupiter.api.Test;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.*;
import static org.assertj.core.api.Assertions.*;

class StructuralFeaturesTest {
    final LocalDate date=LocalDate.of(2025,10,1);
    BigDecimal n(double v){return BigDecimal.valueOf(v);}
    DailyPrice bar(LocalDate d,double open,double high,double low,double close){return DailyPrice.builder().tradingDate(d)
            .open(n(open)).high(n(high)).low(n(low)).close(n(close)).volume(1000L).build();}
    DailyIndicator indicator(LocalDate d){return DailyIndicator.builder().tradingDate(d).atr14(n(2)).ema20(n(99)).ema50(n(98)).ema200(n(97))
            .adx(n(25)).plusDi(n(30)).minusDi(n(10)).supertrendDirection(TrendDirection.BUY).rsi14(n(60))
            .macd(n(2)).macdSignal(n(1)).macdHistogram(n(1)).stochasticK(n(60)).stochasticD(n(50)).mfi(n(60))
            .relativeVolume(n(1.5)).obv(n(1000)).build();}
    BacktestEngine.History history(){var prices=new ArrayList<DailyPrice>();var indicators=new ArrayList<DailyIndicator>();
        for(int i=20;i>0;i--){prices.add(bar(date.minusDays(i),98,100,96,98));indicators.add(indicator(date.minusDays(i)));}
        prices.add(bar(date,100,104,100,103));indicators.add(indicator(date));
        return new BacktestEngine.History(Stock.builder().symbol("TEST").build(),prices,indicators);}
    TradePlan plan(){return TradePlan.builder().symbol("TEST").setup(Setup.BREAKOUT).evaluationDate(date).entryPrice(n(100.2)).riskPerShare(n(2.2)).stopLoss(n(98)).build();}
    @Test void baseResistanceAndWickUsePriorBarsAndSignalOnly(){
        var signal=StructuralFeatures.extract(plan(),history());
        assertThat(signal.get("base_duration")).isEqualTo(20);assertThat(signal.get("base_width_atr")).isEqualTo(2);
        assertThat(signal.get("resistance_touches")).isEqualTo(20);assertThat(signal.get("touch_episodes")).isEqualTo(1);
        assertThat(signal.get("breakout_atr")).isEqualTo(1.5);assertThat(signal.get("upper_wick_fraction")).isEqualTo(.25);
        assertThat(signal.get("risk_to_noise")).isEqualTo(.55);
        assertThat(FrozenBreakoutV2.accepts(Setup.BREAKOUT,signal)).isTrue();
    }
    @Test void futurePriceAndIndicatorMutationCannotChangeFeaturesOrCandidate(){
        var h=history();var first=StructuralFeatures.extract(plan(),h);
        h.prices().add(bar(date.plusDays(1),900,999,1,900));var future=indicator(date.plusDays(1));future.setAtr14(n(999));h.indicators().add(future);
        assertThat(StructuralFeatures.extract(plan(),h)).isEqualTo(first);
        future.setAdx(n(0));h.prices().getLast().setHigh(n(-1));
        assertThat(StructuralFeatures.extract(plan(),h)).isEqualTo(first);
        assertThatThrownBy(()->first.values().put("adx",0d)).isInstanceOf(UnsupportedOperationException.class);
    }
    @Test void exactFrozenBoundariesAndSetupIsolation(){
        var values=new LinkedHashMap<>(StructuralFeatures.extract(plan(),history()).values());
        values.put("adx",24.9999);assertThat(FrozenBreakoutV2.accepts(Setup.BREAKOUT,new StructuralFeatures.Signal(values))).isFalse();
        values.put("adx",25d);values.put("upper_wick_fraction",.250001);assertThat(FrozenBreakoutV2.accepts(Setup.BREAKOUT,new StructuralFeatures.Signal(values))).isFalse();
        values.put("upper_wick_fraction",.25);values.put("ema_alignment",0d);assertThat(FrozenBreakoutV2.accepts(Setup.BREAKOUT,new StructuralFeatures.Signal(values))).isFalse();
        assertThat(FrozenBreakoutV2.accepts(Setup.PULLBACK,null)).isFalse();
        var h=history();h.indicators().getLast().setEma20(n(98));
        assertThat(StructuralFeatures.extract(plan(),h).get("ema_alignment")).isZero();
    }
    @Test void signalFeaturesAndOutcomeExcursionsAreSeparateAndBoundaryAmbiguityIsExplicit(){
        var h=history();var entry=date.plusDays(1);h.prices().add(bar(entry,100,102,98,99));
        var trade=new BacktestTrade(plan(),entry,n(100),n(100),entry,n(98),n(98),BacktestTrade.ExitReason.STOP,1,null,null,null,n(2),n(-1),"test");
        var diagnosed=new DiagnosticTrade(null,null,new DiagnosticTrade.OutcomeFeatures(0,1,false,false,false,1,1));
        var excursion=StructuralFeatures.excursion(trade,diagnosed,h);
        assertThat(excursion.notConfirmedHalfR()).isTrue();assertThat(excursion.definitelyNeverHalfR()).isFalse();
        h.prices().getLast().setHigh(n(100.5));
        assertThat(StructuralFeatures.excursion(trade,diagnosed,h).definitelyNeverHalfR()).isTrue();
        assertThat(FrozenBreakoutV2.accepts(Setup.BREAKOUT,StructuralFeatures.extract(plan(),h))).isTrue();
    }
}
