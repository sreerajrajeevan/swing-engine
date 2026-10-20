package com.sree.swingengine.historical.repository;

import com.sree.swingengine.historical.entity.SymbolHistory;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.UUID;

public interface SymbolHistoryRepository extends JpaRepository<SymbolHistory, UUID> {}
