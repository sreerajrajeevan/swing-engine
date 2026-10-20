package com.sree.swingengine.historical.entity;

import jakarta.persistence.*;

import java.time.LocalDate;
import java.util.Objects;
import java.util.UUID;

@Entity
@Table(name = "historical_import_quarantine", uniqueConstraints = @UniqueConstraint(
        name = "uk_historical_quarantine_source_row", columnNames = {"source_artifact_id", "source_row_number"}))
public class HistoricalImportQuarantine {
    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "source_artifact_id", nullable = false, updatable = false)
    private SourceArtifact sourceArtifact;

    @Column(name = "source_row_number", nullable = false, updatable = false)
    private long sourceRowNumber;

    @Column(name = "trade_date", updatable = false)
    private LocalDate tradeDate;

    @Column(name = "issue_code", nullable = false, length = 128, updatable = false)
    private String issueCode;

    @Lob
    @Column(name = "raw_row", nullable = false, updatable = false)
    private String rawRow;

    protected HistoricalImportQuarantine() {}

    public HistoricalImportQuarantine(SourceArtifact sourceArtifact, long sourceRowNumber, LocalDate tradeDate,
                                      String issueCode, String rawRow) {
        this.sourceArtifact = Objects.requireNonNull(sourceArtifact, "sourceArtifact");
        this.sourceRowNumber = sourceRowNumber;
        this.tradeDate = tradeDate;
        this.issueCode = Objects.requireNonNull(issueCode, "issueCode");
        this.rawRow = Objects.requireNonNull(rawRow, "rawRow");
    }

    public UUID getId() { return id; }
    public SourceArtifact getSourceArtifact() { return sourceArtifact; }
    public long getSourceRowNumber() { return sourceRowNumber; }
    public LocalDate getTradeDate() { return tradeDate; }
    public String getIssueCode() { return issueCode; }
    public String getRawRow() { return rawRow; }
}
