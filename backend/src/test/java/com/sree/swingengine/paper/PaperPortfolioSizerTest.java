package com.sree.swingengine.paper;

import org.junit.jupiter.api.Test;
import java.math.BigDecimal;
import java.time.LocalDate;
import static com.sree.swingengine.paper.PaperTestFixtures.n;
import static org.assertj.core.api.Assertions.*;

class PaperPortfolioSizerTest {
    PaperPortfolioPolicy policy=new PaperPortfolioPolicy(n("100000"),n("0.5"),n("10"),10,n("100"),null);
    PaperPortfolio portfolio(){return PaperPortfolio.open(PaperJournal.open(StrategyVersion.BASELINE_V1,LocalDate.of(2026,9,28)),policy);}

    @Test void proposedControlsSizeFromStopRiskAndTenPercentPositionCap(){
        var size=new PaperPortfolioSizer().size(portfolio(),policy,n("100"),n("90"),n("10"),n("5"));
        assertThat(size.accepted()).isTrue();assertThat(size.quantity()).isEqualTo(48);
        assertThat(size.riskBudget()).isEqualByComparingTo("500");assertThat(size.allocationQuantity()).isEqualByComparingTo("100");
    }
    @Test void availableCashAndRemainingGrossExposureLimitQuantity(){
        var cashLimited=portfolio();cashLimited.applyCash(n("-98000"));
        var cashSize=new PaperPortfolioSizer().size(cashLimited,policy,n("100"),n("90"),n("10"),n("5"));
        assertThat(cashSize.quantity()).isEqualTo(19);
        var exposurePolicy=new PaperPortfolioPolicy(n("100000"),n("100"),n("100"),10,n("5"),null);
        var exposurePortfolio=PaperPortfolio.open(PaperJournal.open(StrategyVersion.BASELINE_V1,LocalDate.of(2026,9,28)),exposurePolicy);
        var exposureSize=new PaperPortfolioSizer().size(exposurePortfolio,exposurePolicy,n("100"),n("90"),n("10"),n("5"));
        assertThat(exposureSize.exposureQuantity()).isEqualByComparingTo("50");assertThat(exposureSize.quantity()).isEqualTo(50);
    }
    @Test void invalidStopsAndZeroAffordableQuantityAreRejected(){
        var sizer=new PaperPortfolioSizer();
        assertThat(sizer.size(portfolio(),policy,n("100"),n("100"),n("10"),n("5")).accepted()).isFalse();
        var empty=portfolio();empty.applyCash(n("-100000"));
        assertThat(sizer.size(empty,policy,n("100"),n("90"),n("10"),n("5")).rejection()).contains("NO_AVAILABLE_CASH");
    }
    @Test void maxPositionCountAndGrossExposureCannotExceedOneHundredPercent(){
        assertThatThrownBy(()->new PaperPortfolioPolicy(n("100000"),n("0.5"),n("10"),10,n("100.01"),null))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("maxGrossExposurePercent");
        assertThatThrownBy(()->new PaperPortfolioPolicy(n("100000"),n("0.5"),n("10"),0,n("100"),null))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("maxConcurrentPositions");
    }
}
