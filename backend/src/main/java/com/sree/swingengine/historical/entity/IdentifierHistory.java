package com.sree.swingengine.historical.entity;

import jakarta.persistence.*;

import java.time.LocalDate;
import java.util.Objects;
import java.util.UUID;

@Entity
@Table(name = "historical_identifier_history", uniqueConstraints = @UniqueConstraint(
        name = "uk_historical_identifier_observation",
        columnNames = {"security_id", "identifier_type", "identifier_value", "observed_on"}))
public class IdentifierHistory {
    public static final String ISIN = "ISIN";

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "security_id", nullable = false, updatable = false)
    private SecurityIdentity security;

    @Column(name = "identifier_type", nullable = false, length = 32, updatable = false)
    private String identifierType;

    @Column(name = "identifier_value", nullable = false, length = 64, updatable = false)
    private String identifierValue;

    @Column(name = "observed_on", nullable = false, updatable = false)
    private LocalDate observedOn;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "source_artifact_id", nullable = false, updatable = false)
    private SourceArtifact sourceArtifact;

    protected IdentifierHistory() {}

    private IdentifierHistory(SecurityIdentity security, String value, LocalDate observedOn,
                              SourceArtifact sourceArtifact) {
        this.security = Objects.requireNonNull(security, "security");
        this.identifierType = ISIN;
        this.identifierValue = Objects.requireNonNull(value, "value");
        this.observedOn = Objects.requireNonNull(observedOn, "observedOn");
        this.sourceArtifact = Objects.requireNonNull(sourceArtifact, "sourceArtifact");
    }

    public static IdentifierHistory isinObserved(SecurityIdentity security, String value, LocalDate observedOn,
                                                 SourceArtifact sourceArtifact) {
        return new IdentifierHistory(security, value, observedOn, sourceArtifact);
    }

    public UUID getId() { return id; }
    public SecurityIdentity getSecurity() { return security; }
    public String getIdentifierType() { return identifierType; }
    public String getIdentifierValue() { return identifierValue; }
    public LocalDate getObservedOn() { return observedOn; }
    public SourceArtifact getSourceArtifact() { return sourceArtifact; }
}
