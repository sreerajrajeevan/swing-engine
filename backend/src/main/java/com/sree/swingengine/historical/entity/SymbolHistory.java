package com.sree.swingengine.historical.entity;

import jakarta.persistence.*;

import java.time.LocalDate;
import java.util.Objects;
import java.util.UUID;

@Entity
@Table(name = "historical_symbol_history", uniqueConstraints = @UniqueConstraint(
        name = "uk_historical_symbol_observation", columnNames = {"security_id", "symbol", "observed_on"}))
public class SymbolHistory {
    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "security_id", nullable = false, updatable = false)
    private SecurityIdentity security;

    @Column(nullable = false, length = 64, updatable = false)
    private String symbol;

    @Column(name = "observed_on", nullable = false, updatable = false)
    private LocalDate observedOn;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "source_artifact_id", nullable = false, updatable = false)
    private SourceArtifact sourceArtifact;

    protected SymbolHistory() {}

    private SymbolHistory(SecurityIdentity security, String symbol, LocalDate observedOn,
                          SourceArtifact sourceArtifact) {
        this.security = Objects.requireNonNull(security, "security");
        this.symbol = Objects.requireNonNull(symbol, "symbol");
        this.observedOn = Objects.requireNonNull(observedOn, "observedOn");
        this.sourceArtifact = Objects.requireNonNull(sourceArtifact, "sourceArtifact");
    }

    public static SymbolHistory observed(SecurityIdentity security, String symbol, LocalDate observedOn,
                                         SourceArtifact sourceArtifact) {
        return new SymbolHistory(security, symbol, observedOn, sourceArtifact);
    }

    public UUID getId() { return id; }
    public SecurityIdentity getSecurity() { return security; }
    public String getSymbol() { return symbol; }
    public LocalDate getObservedOn() { return observedOn; }
    public SourceArtifact getSourceArtifact() { return sourceArtifact; }
}
