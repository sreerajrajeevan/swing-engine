package com.sree.swingengine.analysis.sizing;

import com.sree.swingengine.analysis.planning.TradePlan;
import com.sree.swingengine.analysis.model.StockAnalysisResult;
import com.sree.swingengine.analysis.overall.OverallScoreResult;
import com.sree.swingengine.analysis.strategy.StrategyAnalysisResult.Setup;
import org.junit.jupiter.api.Test;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.time.LocalDate;
import static org.assertj.core.api.Assertions.*;
import static com.sree.swingengine.analysis.sizing.PositionSizingResult.Status.*;
import static com.sree.swingengine.analysis.sizing.PositionSizingResult.Constraint.*;

class PositionSizerTest {
    final PositionSizer sizer = new PositionSizer();
    static BigDecimal n(String s) { return s == null ? null : new BigDecimal(s); }
    AccountRiskProfile profile(String capital, String risk, String exposure, String cap) {
        return new AccountRiskProfile(n(capital), n(risk), n(exposure), n(cap));
    }
    AccountRiskProfile standard() { return profile("100000", "1", "50", null); }
    TradePlan.TradePlanBuilder plan(String entry, String stop) {
        return TradePlan.builder().status(TradePlan.Status.ACTIONABLE).symbol("TEST")
                .evaluationDate(LocalDate.of(2026,9,22)).tradingDate(LocalDate.of(2026,9,18))
                .setup(Setup.BREAKOUT).setupScore(100).entryPrice(n(entry)).stopLoss(n(stop));
    }
    @Test void normalRiskLimited() {
        var p=plan("1000","960").riskPerShare(n("40.00")).build();
        var r=sizer.size(p,standard());
        assertThat(r.getStatus()).isEqualTo(SIZED);
        assertThat(r.getQuantity()).isEqualTo(BigInteger.valueOf(25));
        assertThat(r.getActualPlannedRiskAmount()).isEqualByComparingTo("1000");
        assertThat(r.getPositionValue()).isEqualByComparingTo("25000");
        assertThat(r.getPositionExposurePercent()).isEqualByComparingTo("25");
        assertThat(r.getConfiguredRiskPercent()).isEqualByComparingTo("1");
        assertThat(r.getLimitingConstraints()).containsExactly(RISK_LIMIT);
        assertThat(r.getSymbol()).isEqualTo(p.getSymbol());
        assertThat(r.getEvaluationDate()).isEqualTo(p.getEvaluationDate());
        assertThat(r.getTradingDate()).isEqualTo(p.getTradingDate());
    }
    @Test void exposureLimited() {
        var r=sizer.size(plan("1000","990").build(),profile("100000","1","20",null));
        assertThat(r.getQuantity()).isEqualTo(BigInteger.valueOf(20));
        assertThat(r.getLimitingConstraints()).containsExactly(EXPOSURE_LIMIT);
        assertThat(r.getActualPlannedRiskAmount()).isEqualByComparingTo("200");
    }
    @Test void absoluteCapLimited() {
        var r=sizer.size(plan("1000","960").build(),profile("100000","1","50","12500"));
        assertThat(r.getQuantity()).isEqualTo(BigInteger.valueOf(12));
        assertThat(r.getLimitingConstraints()).containsExactly(ABSOLUTE_CAP);
        assertThat(r.getPositionValue()).isEqualByComparingTo("12000");
    }
    @Test void exactBoundaryIncludesAllTiedLimits() {
        var r=sizer.size(plan("1000","960").build(),profile("100000","1","25","25000"));
        assertThat(r.getQuantity()).isEqualTo(BigInteger.valueOf(25));
        assertThat(r.getLimitingConstraints()).containsExactly(RISK_LIMIT,EXPOSURE_LIMIT,ABSOLUTE_CAP);
    }
    @Test void floorDoesNotRoundUpNearBoundary() {
        var r=sizer.size(plan("1000","960").build(),profile("99999.99999999999999999999999999999999","1","100",null));
        assertThat(r.getQuantity()).isEqualTo(BigInteger.valueOf(24));
    }
    @Test void insufficientRiskExposureOrAbsoluteCapNeverForcesOne() {
        for(var profile : new AccountRiskProfile[]{profile("100","1","100",null),
                profile("100","100","1",null),profile("100","100","100","1")}) {
            var r=sizer.size(plan("10","8").build(),profile);
            assertThat(r.getStatus()).isEqualTo(NOT_ACTIONABLE);
            assertThat(r.getQuantity()).isEqualTo(BigInteger.ZERO);
            assertThat(r.getActualPlannedRiskAmount()).isEqualByComparingTo("0");
            assertThat(r.getPositionValue()).isEqualByComparingTo("0");
        }
    }
    @Test void notActionablePlanHasNoSize() {
        var r=sizer.size(plan("1000","960").status(TradePlan.Status.NOT_ACTIONABLE).build(),standard());
        assertThat(r.getStatus()).isEqualTo(NOT_ACTIONABLE); assertThat(r.getQuantity()).isNull();
    }
    @Test void unavailableAndMissingPlansHaveNoSize() {
        for(var status : new TradePlan.Status[]{null,TradePlan.Status.UNAVAILABLE}) {
            var r=sizer.size(plan("1000","960").status(status).build(),standard());
            assertThat(r.getStatus()).isEqualTo(UNAVAILABLE); assertThat(r.getQuantity()).isNull();
        }
        assertThat(sizer.size(null,standard()).getStatus()).isEqualTo(UNAVAILABLE);
    }
    @Test void invalidAccountCapitalRejected() {
        for(String x:new String[]{null,"0","-1"})
            assertThatIllegalArgumentException().isThrownBy(()->profile(x,"1","20",null));
    }
    @Test void invalidRiskPercentageRejected() {
        for(String x:new String[]{null,"0","-1","100.00001"})
            assertThatIllegalArgumentException().isThrownBy(()->profile("100",x,"20",null));
    }
    @Test void invalidExposurePercentageRejected() {
        for(String x:new String[]{null,"0","-1","100.00001"})
            assertThatIllegalArgumentException().isThrownBy(()->profile("100","1",x,null));
    }
    @Test void invalidAbsoluteCapAndAbsentProfileRejected() {
        for(String x:new String[]{"0","-1"})
            assertThatIllegalArgumentException().isThrownBy(()->profile("100","1","20",x));
        assertThatIllegalArgumentException().isThrownBy(()->sizer.size(plan("1000","960").build(),null));
    }
    @Test void invalidPricesAndZeroRiskRejected() {
        for(String[] pair:new String[][]{{null,"1"},{"10",null},{"0","1"},{"-1","1"},
                {"10","0"},{"10","-1"},{"10","10"},{"10","11"}}) {
            var r=sizer.size(plan(pair[0],pair[1]).build(),standard());
            assertThat(r.getStatus()).isEqualTo(UNAVAILABLE); assertThat(r.getQuantity()).isNull();
        }
    }
    @Test void inconsistentStoredRiskRejected() {
        for(String risk:new String[]{"0","-1","39.99999999999999999999"})
            assertThat(sizer.size(plan("1000","960").riskPerShare(n(risk)).build(),standard()).getStatus()).isEqualTo(UNAVAILABLE);
    }
    @Test void exactInvariantsAcrossDecimalInputsAndCaps() {
        for(int i=1;i<=200;i++) {
            var entry=n("100.123456789123456789").add(BigDecimal.valueOf(i));
            var risk=n("0.031415926535897932").multiply(BigDecimal.valueOf(i));
            var p=profile("123456.789123456789","0.731","23.456","20000.123456789");
            var r=sizer.size(plan(entry.toPlainString(),entry.subtract(risk).toPlainString()).build(),p);
            assertThat(r.getStatus()).isEqualTo(SIZED);
            assertThat(r.getActualPlannedRiskAmount()).isLessThanOrEqualTo(r.getMaxAllowedRiskAmount());
            assertThat(r.getPositionValue()).isLessThanOrEqualTo(r.getExposureCap()).isLessThanOrEqualTo(p.maxPositionValue());
            var next=new BigDecimal(r.getQuantity().add(BigInteger.ONE));
            assertThat(next.multiply(risk).compareTo(r.getMaxAllowedRiskAmount())>0
                    || next.multiply(entry).compareTo(r.getExposureCap())>0
                    || next.multiply(entry).compareTo(p.maxPositionValue())>0).isTrue();
        }
    }
    @Test void largeValuesDoNotOverflowOrLoseDecimalPrecision() {
        var p=profile("1000000000000000000000000000000000000000000","1","100",null);
        var r=sizer.size(plan("1.00000000000000000001","0.00000000000000000001").build(),p);
        assertThat(r.getQuantity()).isEqualTo(new BigInteger("10000000000000000000000000000000000000000"));
        assertThat(r.getActualPlannedRiskAmount()).isEqualByComparingTo(p.accountCapital().movePointLeft(2));
        assertThat(r.getPositionValue()).isEqualByComparingTo(new BigDecimal(r.getQuantity()).multiply(n("1.00000000000000000001")));
    }
    @Test void deterministicAndIndependentOfSetupAndScores() {
        var a=StockAnalysisResult.builder().tradePlan(plan("1000","960").setup(Setup.BREAKOUT).setupScore(100).build())
                .overall(OverallScoreResult.builder().finalScore(100.0).build()).build();
        var b=StockAnalysisResult.builder().tradePlan(plan("1000","960").setup(Setup.PULLBACK).setupScore(60).build())
                .overall(OverallScoreResult.builder().finalScore(10.0).build()).build();
        var expected=sizer.size(a.getTradePlan(),standard());
        assertThat(sizer.size(a.getTradePlan(),standard())).isEqualTo(expected);
        assertThat(sizer.size(b.getTradePlan(),standard()).getQuantity()).isEqualTo(expected.getQuantity());
    }
}
