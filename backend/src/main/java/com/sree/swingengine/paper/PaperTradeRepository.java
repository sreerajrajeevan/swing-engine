package com.sree.swingengine.paper;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.Optional;
public interface PaperTradeRepository extends JpaRepository<PaperTrade,Long>{Optional<PaperTrade> findBySignal(PaperSignal signal);}
