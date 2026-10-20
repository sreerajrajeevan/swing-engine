package com.sree.swingengine.paper;

import com.sree.swingengine.analysis.planning.TradePlan;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.dao.DataIntegrityViolationException;
import java.time.*;
import static com.sree.swingengine.paper.PaperTestFixtures.*;
import static org.assertj.core.api.Assertions.*;

@DataJpaTest
class PaperSignalPersistenceTest {
    @Autowired PaperJournalRepository journals;@Autowired PaperSignalRepository signals;
    @Test void databaseRejectsDuplicateStrategySymbolDateAndSetup(){
        var date=LocalDate.of(2026,9,25);var journal=journals.saveAndFlush(PaperJournal.open(StrategyVersion.BASELINE_V1,date));
        signals.saveAndFlush(PaperSignal.freeze(journal,StrategyVersion.BASELINE_V1,analysis(date,TradePlan.EntryMethod.RESISTANCE_RETEST_LIMIT),
                "[]","{}",null,Instant.EPOCH,true));
        assertThatThrownBy(()->signals.saveAndFlush(PaperSignal.freeze(journal,StrategyVersion.BASELINE_V1,
                analysis(date,TradePlan.EntryMethod.RESISTANCE_RETEST_LIMIT),"[]","{}",null,Instant.EPOCH,true)))
                .isInstanceOf(DataIntegrityViolationException.class);
    }
}
