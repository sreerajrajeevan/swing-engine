package com.sree.swingengine.historical.repository;

import com.sree.swingengine.historical.entity.SourceArtifact;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;
import java.util.UUID;

public interface SourceArtifactRepository extends JpaRepository<SourceArtifact, UUID> {
    Optional<SourceArtifact> findBySha256(String sha256);
    boolean existsBySha256(String sha256);
}
