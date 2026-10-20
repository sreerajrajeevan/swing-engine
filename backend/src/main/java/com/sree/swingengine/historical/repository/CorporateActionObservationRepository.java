package com.sree.swingengine.historical.repository;
import com.sree.swingengine.historical.entity.CorporateActionObservation;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.UUID;
public interface CorporateActionObservationRepository extends JpaRepository<CorporateActionObservation,UUID> {
    boolean existsByActionKey(String actionKey);
}
