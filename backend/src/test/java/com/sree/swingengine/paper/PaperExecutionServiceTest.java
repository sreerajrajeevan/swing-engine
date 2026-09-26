package com.sree.swingengine.paper;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sree.swingengine.analysis.planning.TradePlan;
import com.sree.swingengine.backtest.*;
import com.sree.swingengine.entity.*;
import com.sree.swingengine.market.calendar.NseTradingCalendar;
import com.sree.swingengine.repository.*;
import org.junit.jupiter.api.*;
import java.time.LocalDate;
import java.util.*;
import static com.sree.swingengine.paper.PaperTestFixtures.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class PaperExecutionServiceTest {
    NseTradingCalendar calendar=NseTradingCalendar.loadDefault();LocalDate t=LocalDate.of(2026,9,18);
    LocalDate d(int offset){var x=t;for(int i=0;i<offset;i++)x=calendar.nextTradingSession(x);return x;}
    Stock stock=stock();PaperTradeRepository trades=mock(PaperTradeRepository.class);PaperSignalRepository signals=mock(PaperSignalRepository.class);
    DailyPriceRepository prices=mock(DailyPriceRepository.class);StockRepository stocks=mock(StockRepository.class);
    PaperExecutionService service=new PaperExecutionService(trades,signals,prices,stocks,calendar,new TradeSimulator(),new ObjectMapper());
    PaperSignal signal(TradePlan.EntryMethod method){var s=PaperTestFixtures.signal(t,method);var trade=PaperTrade.pending(s,n("5"),n("5"),n("10"),3,20);
        when(trades.findBySignal(s)).thenReturn(Optional.of(trade));when(stocks.findBySymbol("TEST")).thenReturn(Optional.of(stock));return s;}
    void history(DailyPrice... bars){when(prices.findByStockOrderByTradingDateAsc(stock)).thenReturn(List.of(bars));}

    @Test void fillThenStopUpdatesOutcomeWithoutChangingFrozenPlan(){
        var s=signal(TradePlan.EntryMethod.RECOVERY_HIGH_STOP);var frozen=s.frozenSnapshot();history(bar(stock,d(1),"100","105","95","101"));
        var fill=service.update(s,d(1));assertThat(fill.after()).isEqualTo(PaperSignalStatus.FILLED);
        var pt=trades.findBySignal(s).orElseThrow();assertThat(pt.getActualEntryDate()).isEqualTo(d(1));
        history(bar(stock,d(1),"100","105","95","101"),bar(stock,d(2),"100","105","89","95"));
        assertThat(service.update(s,d(2)).after()).isEqualTo(PaperSignalStatus.STOPPED);
        assertThat(pt.getExitReason()).isEqualTo("STOP");assertThat(pt.getRealizedR()).isNegative();assertThat(s.frozenSnapshot()).isEqualTo(frozen);
    }
    @Test void entryExpiresOnExistingSimulatorBoundary(){
        var s=signal(TradePlan.EntryMethod.RECOVERY_HIGH_STOP);history(bar(stock,d(1),"95","99","91","95"),
                bar(stock,d(2),"95","99","91","95"),bar(stock,d(3),"95","99","91","95"));
        assertThat(service.update(s,d(3)).after()).isEqualTo(PaperSignalStatus.ENTRY_EXPIRED);
    }
    @Test void targetAndGapSemanticsComeFromSharedSimulator(){
        var s=signal(TradePlan.EntryMethod.RECOVERY_HIGH_STOP);history(bar(stock,d(1),"100","105","95","101"),bar(stock,d(2),"125","130","85","100"));
        var u=service.update(s,d(2));assertThat(u.after()).isEqualTo(PaperSignalStatus.TARGET_HIT);
        assertThat(u.result().rawEntryPrice()).isEqualByComparingTo("100");assertThat(u.result().rawExitPrice()).isEqualByComparingTo("120");
    }
    @Test void timeoutUsesConfiguredTwentyHoldingSessions(){
        var s=signal(TradePlan.EntryMethod.RECOVERY_HIGH_STOP);var bars=new ArrayList<DailyPrice>();
        for(int i=1;i<=20;i++)bars.add(bar(stock,d(i),"100","110","95","105"));history(bars.toArray(DailyPrice[]::new));
        var u=service.update(s,d(20));assertThat(u.after()).isEqualTo(PaperSignalStatus.TIMEOUT);assertThat(u.result().holdingSessions()).isEqualTo(20);
    }
    @Test void dailyStopTargetAmbiguityIsAdverseFirstAndExplicit(){
        var s=signal(TradePlan.EntryMethod.RECOVERY_HIGH_STOP);history(bar(stock,d(1),"100","125","85","105"));
        var u=service.update(s,d(1));var pt=trades.findBySignal(s).orElseThrow();
        assertThat(u.after()).isEqualTo(PaperSignalStatus.STOPPED);assertThat(pt.isDailyOhlcAmbiguous()).isTrue();
        assertThat(pt.getFirstHalfRDate()).isNull();
    }
    @Test void intradayLimitFillPreservesAmbiguityButCloseCanSafelyConfirmHalfR(){
        var s=signal(TradePlan.EntryMethod.RESISTANCE_RETEST_LIMIT);history(bar(stock,d(1),"110","125","99","105"));
        var u=service.update(s,d(1));var pt=trades.findBySignal(s).orElseThrow();
        assertThat(u.after()).isEqualTo(PaperSignalStatus.FILLED);assertThat(pt.isDailyOhlcAmbiguous()).isTrue();
        assertThat(pt.getFirstHalfRDate()).isEqualTo(d(1));
    }
}
