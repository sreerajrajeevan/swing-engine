package com.sree.swingengine.paper;
import com.sree.swingengine.analysis.strategy.StrategyAnalysisResult.Setup;
import org.springframework.data.jpa.repository.JpaRepository;
import java.time.LocalDate;
import java.util.*;
public interface PaperSignalRepository extends JpaRepository<PaperSignal,Long>{
    Optional<PaperSignal> findByStrategyVersionAndSymbolAndEvaluationDateAndSetupType(StrategyVersion version,String symbol,LocalDate date,Setup setup);
    List<PaperSignal> findByStatusIn(Collection<PaperSignalStatus> statuses);
    long countByStatusIn(Collection<PaperSignalStatus> statuses);
}
