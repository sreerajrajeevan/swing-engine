package com.sree.swingengine.paper;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.List;
import java.util.Optional;
public interface PaperPositionRepository extends JpaRepository<PaperPosition,Long> {
    Optional<PaperPosition> findBySignal(PaperSignal signal);
    List<PaperPosition> findByPortfolioAndStateOrderById(PaperPortfolio portfolio,PaperPosition.State state);
    long countByPortfolioAndState(PaperPortfolio portfolio,PaperPosition.State state);
}
