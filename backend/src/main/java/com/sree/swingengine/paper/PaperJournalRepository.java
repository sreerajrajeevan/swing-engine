package com.sree.swingengine.paper;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.Optional;
public interface PaperJournalRepository extends JpaRepository<PaperJournal,Long>{Optional<PaperJournal> findByStrategyVersion(StrategyVersion version);}
