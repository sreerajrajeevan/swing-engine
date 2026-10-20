package com.sree.swingengine.historical.entity;

import com.sree.swingengine.historical.model.SourceType;
import jakarta.persistence.*;
import org.hibernate.annotations.Immutable;

import java.time.Instant;
import java.time.LocalDate;
import java.util.Objects;
import java.util.UUID;

@Entity
@Immutable
@Table(name = "historical_source_artifact", uniqueConstraints =
        @UniqueConstraint(name = "uk_historical_source_sha256", columnNames = "sha256"))
public class SourceArtifact {
    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "source_filename", nullable = false, length = 512, updatable = false)
    private String sourceFilename;

    @Column(name = "trade_date", nullable = false, updatable = false)
    private LocalDate tradeDate;

    @Column(nullable = false, length = 64, updatable = false)
    private String sha256;

    @Column(name = "imported_at", nullable = false, updatable = false)
    private Instant importedAt;

    @Column(name = "format_version", nullable = false, length = 64, updatable = false)
    private String formatVersion;

    @Enumerated(EnumType.STRING)
    @Column(name = "source_type", nullable = false, length = 64, updatable = false)
    private SourceType sourceType;

    protected SourceArtifact() {}

    private SourceArtifact(String sourceFilename, LocalDate tradeDate, String sha256,
                           Instant importedAt, String formatVersion, SourceType sourceType) {
        this.sourceFilename = requireText(sourceFilename, "sourceFilename");
        this.tradeDate = Objects.requireNonNull(tradeDate, "tradeDate");
        this.sha256 = requireText(sha256, "sha256");
        this.importedAt = Objects.requireNonNull(importedAt, "importedAt");
        this.formatVersion = requireText(formatVersion, "formatVersion");
        this.sourceType = Objects.requireNonNull(sourceType, "sourceType");
    }

    public static SourceArtifact create(String sourceFilename, LocalDate tradeDate, String sha256,
                                        Instant importedAt, String formatVersion, SourceType sourceType) {
        return new SourceArtifact(sourceFilename, tradeDate, sha256, importedAt, formatVersion, sourceType);
    }

    private static String requireText(String value, String name) {
        if (value == null || value.isBlank()) throw new IllegalArgumentException(name + " is required");
        return value;
    }

    public UUID getId() { return id; }
    public String getSourceFilename() { return sourceFilename; }
    public LocalDate getTradeDate() { return tradeDate; }
    public String getSha256() { return sha256; }
    public Instant getImportedAt() { return importedAt; }
    public String getFormatVersion() { return formatVersion; }
    public SourceType getSourceType() { return sourceType; }
}
