package com.sree.swingengine.paper;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.*;
import org.springframework.data.repository.query.Param;
import java.util.Optional;
public interface PaperPortfolioRepository extends JpaRepository<PaperPortfolio,Long> {
    Optional<PaperPortfolio> findByJournal(PaperJournal journal);
    @Lock(LockModeType.PESSIMISTIC_WRITE) @Query("select p from PaperPortfolio p where p.journal=:journal")
    Optional<PaperPortfolio> findByJournalForUpdate(@Param("journal") PaperJournal journal);
}
