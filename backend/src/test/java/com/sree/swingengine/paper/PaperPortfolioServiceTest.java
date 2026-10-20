package com.sree.swingengine.paper;

import com.sree.swingengine.backtest.BacktestTrade;
import com.sree.swingengine.entity.Stock;
import com.sree.swingengine.repository.StockRepository;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.context.annotation.Import;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.dao.DataIntegrityViolationException;
import java.math.BigDecimal;
import java.time.LocalDate;
import static com.sree.swingengine.paper.PaperTestFixtures.*;
import static org.assertj.core.api.Assertions.*;

@DataJpaTest @Import({PaperPortfolioService.class,PaperPortfolioSizer.class})
class PaperPortfolioServiceTest {
    @Autowired PaperPortfolioService service;@Autowired PaperPortfolioRepository portfolios;@Autowired PaperPositionRepository positions;
    @Autowired PaperPortfolioLedgerRepository ledger;@Autowired PaperJournalRepository journals;@Autowired PaperSignalRepository signals;
    @Autowired PaperTradeRepository trades;@Autowired StockRepository stocks;@Autowired EntityManager manager;
    @Autowired PlatformTransactionManager txManager;
    final LocalDate day=LocalDate.of(2026,9,28);
    PaperPortfolioPolicy policy(int maxPositions){return new PaperPortfolioPolicy(n("100000"),n("0.5"),n("10"),maxPositions,n("100"),null);}

    record Setup(PaperJournal journal,PaperPortfolio portfolio,PaperSignal signal,PaperTrade trade) {}
    Setup setup(String symbol,int maxPositions){
        var journal=journals.saveAndFlush(PaperJournal.open(StrategyVersion.BASELINE_V1,day));var portfolio=service.openOrGet(journal,policy(maxPositions));
        var stock=stocks.saveAndFlush(Stock.builder().symbol(symbol).companyName(symbol).active(true).nifty500(true).build());
        var signal=PaperSignal.freeze(journal,StrategyVersion.BASELINE_V1,analysis(day,com.sree.swingengine.analysis.planning.TradePlan.EntryMethod.RECOVERY_HIGH_STOP),
                "[]","{}",null,day.minusDays(1).atTime(18,0).atZone(java.time.ZoneId.of("Asia/Kolkata")).toInstant(),true);
        // The fixture's plan symbol is TEST; use the same persisted symbol so stock identity and frozen signal agree.
        signal=signals.saveAndFlush(signal);var trade=trades.saveAndFlush(PaperTrade.pending(signal,n("5"),n("5"),n("10"),3,20));
        return new Setup(journal,portfolio,signal,trade);
    }
    BacktestTrade fill(Setup x){return new BacktestTrade(PaperTestFixtures.plan(day,com.sree.swingengine.analysis.planning.TradePlan.EntryMethod.RECOVERY_HIGH_STOP),
            day.plusDays(1),n("100"),n("100"),null,null,null,BacktestTrade.ExitReason.DATA_END,0,null,null,null,n("10"),null,"filled");}
    BacktestTrade stop(Setup x){return new BacktestTrade(PaperTestFixtures.plan(day,com.sree.swingengine.analysis.planning.TradePlan.EntryMethod.RECOVERY_HIGH_STOP),
            day.plusDays(1),n("100"),n("100"),day.plusDays(2),n("90"),n("89.9"),BacktestTrade.ExitReason.STOP,2,n("-10"),n("0.2"),n("-10.2"),n("10"),n("-1.02"),"stop");}

    @Test void fillUsesSharedRiskCashExposureAndLedgerThenExitBooksPortfolioPnl(){
        var x=setup("TEST",10);var result=fill(x);
        var decision=service.recordFill(x.signal(),x.trade(),result,true);assertThat(decision.accepted()).isTrue();assertThat(decision.position().getQuantity()).isEqualByComparingTo("48");
        assertThat(x.portfolio().getCash()).isEqualByComparingTo("95195.2");assertThat(x.portfolio().getEquity()).isEqualByComparingTo("99995.2");
        service.recordFill(x.signal(),x.trade(),result,true);assertThat(ledger.countByPortfolio(x.portfolio())).isEqualTo(1);
        service.recordExit(x.signal(),stop(x));service.recordExit(x.signal(),stop(x));assertThat(decision.position().getState()).isEqualTo(PaperPosition.State.CLOSED);
        assertThat(x.portfolio().getRealizedPnl()).isNegative();assertThat(ledger.countByPortfolio(x.portfolio())).isEqualTo(2);
        manager.flush();manager.clear();
        var restored=portfolios.findByJournal(journals.findById(x.journal().getId()).orElseThrow()).orElseThrow();
        var restoredPosition=positions.findBySignal(signals.findById(x.signal().getId()).orElseThrow()).orElseThrow();
        assertThat(restored.getCash()).isEqualByComparingTo(x.portfolio().getCash());assertThat(restoredPosition.getQuantity()).isEqualByComparingTo("48");
        assertThat(ledger.countByPortfolio(restored)).isEqualTo(2);
    }

    @Test void maximumOpenPositionsRejectsNextEntryWithoutSpendingCash(){
        var first=setup("TEST",1);service.recordFill(first.signal(),first.trade(),fill(first),true);
        var secondSignal=PaperSignal.freeze(first.journal(),StrategyVersion.BASELINE_V1,analysis(day.plusDays(1),com.sree.swingengine.analysis.planning.TradePlan.EntryMethod.RECOVERY_HIGH_STOP),
                "[]","{}",null,day.atTime(18,0).atZone(java.time.ZoneId.of("Asia/Kolkata")).toInstant(),true);
        var second=signals.saveAndFlush(secondSignal);var secondTrade=trades.saveAndFlush(PaperTrade.pending(second,n("5"),n("5"),n("10"),3,20));
        var before=first.portfolio().getCash();var result=new BacktestTrade(PaperTestFixtures.plan(day.plusDays(1),com.sree.swingengine.analysis.planning.TradePlan.EntryMethod.RECOVERY_HIGH_STOP),
                day.plusDays(2),n("100"),n("100"),null,null,null,BacktestTrade.ExitReason.DATA_END,0,null,null,null,n("10"),null,"filled");
        var rejected=service.recordFill(second,secondTrade,result,true);
        assertThat(rejected.accepted()).isFalse();assertThat(rejected.reason()).isEqualTo("MAX_CONCURRENT_POSITIONS");
        assertThat(first.portfolio().getCash()).isEqualByComparingTo(before);
        assertThat(ledger.countByPortfolio(first.portfolio())).isEqualTo(2);
        assertThat(ledger.findByIdempotencyKey("REJECTION:"+second.getId())).isPresent();
    }

    @Test @Transactional(propagation=Propagation.NOT_SUPPORTED)
    void ledgerInsertFailureRollsBackTheWholeFillTransaction(){
        var tx=new TransactionTemplate(txManager);var x=tx.execute(status->{var setup=setup("TEST",10);setup.signal().getJournal().getId();return setup;});
        var duplicateKey="ENTRY:"+x.signal().getId();
        tx.executeWithoutResult(status->ledger.saveAndFlush(PaperPortfolioLedgerEntry.event(x.portfolio(),x.signal(),
                PaperPortfolioLedgerEntry.Type.MARK,day.plusDays(1),duplicateKey,BigDecimal.ZERO,null,BigDecimal.ZERO,BigDecimal.ZERO,"collision fixture")));
        assertThatThrownBy(()->tx.execute(status->{service.recordFill(x.signal(),x.trade(),fill(x),true);return null;}))
                .isInstanceOf(RuntimeException.class);
        var restored=tx.execute(status->{var journal=journals.findById(x.journal().getId()).orElseThrow();
            var portfolio=portfolios.findByJournal(journal).orElseThrow();return new Object[]{portfolio,positions.findBySignal(signals.findById(x.signal().getId()).orElseThrow())};});
        assertThat(((PaperPortfolio)restored[0]).getCash()).isEqualByComparingTo("100000");
        assertThat((java.util.Optional<?>)restored[1]).isEmpty();assertThat(ledger.countByPortfolio((PaperPortfolio)restored[0])).isEqualTo(1);
        tx.executeWithoutResult(status->{var portfolio=(PaperPortfolio)restored[0];ledger.findAll().stream()
                .filter(e->e.getPortfolio().getId().equals(portfolio.getId())).forEach(ledger::delete);
            trades.deleteById(x.trade().getId());signals.deleteById(x.signal().getId());portfolios.deleteById(portfolio.getId());
            journals.deleteById(x.journal().getId());stocks.findBySymbol("TEST").ifPresent(stocks::delete);});
    }

    @Test void missingCurrentSessionMarkFailsClosedForOpenPositions(){
        var x=setup("TEST",10);service.recordFill(x.signal(),x.trade(),fill(x),true);
        assertThatThrownBy(()->service.markToMarket(x.journal(),day.plusDays(1))).isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("Missing current-session price");
    }

    @Test void preexistingFilledTradeCannotBeBackfilledIntoNewPortfolio(){
        var x=setup("TEST",10);var before=x.portfolio().getCash();
        assertThatThrownBy(()->service.recordFill(x.signal(),x.trade(),fill(x),false))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("backfill is prohibited");
        assertThat(x.portfolio().getCash()).isEqualByComparingTo(before);assertThat(positions.findBySignal(x.signal())).isEmpty();
        assertThat(ledger.countByPortfolio(x.portfolio())).isZero();
    }
}
