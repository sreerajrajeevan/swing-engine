package com.sree.swingengine.historical.repository;
import com.sree.swingengine.historical.entity.InstrumentClassificationObservation;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.UUID;
public interface InstrumentClassificationObservationRepository extends JpaRepository<InstrumentClassificationObservation,UUID> {
}
