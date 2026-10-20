package com.sree.swingengine.historical.repository;

import com.sree.swingengine.historical.entity.HistoricalImportQuarantine;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.UUID;

public interface HistoricalImportQuarantineRepository extends JpaRepository<HistoricalImportQuarantine, UUID> {}
