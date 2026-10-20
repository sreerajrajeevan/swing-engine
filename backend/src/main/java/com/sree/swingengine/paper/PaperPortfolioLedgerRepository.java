package com.sree.swingengine.paper;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.Optional;
public interface PaperPortfolioLedgerRepository extends JpaRepository<PaperPortfolioLedgerEntry,Long> {
    Optional<PaperPortfolioLedgerEntry> findByIdempotencyKey(String key);
    boolean existsByIdempotencyKey(String key);
    long countByPortfolio(PaperPortfolio portfolio);
}
