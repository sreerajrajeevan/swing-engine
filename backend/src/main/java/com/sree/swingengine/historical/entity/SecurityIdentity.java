package com.sree.swingengine.historical.entity;

import com.sree.swingengine.historical.model.InstrumentClassification;
import jakarta.persistence.*;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

@Entity
@Table(name = "historical_security_identity")
public class SecurityIdentity {
    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(name = "security_id")
    private UUID securityId;

    @Enumerated(EnumType.STRING)
    @Column(name = "instrument_classification", nullable = false, length = 64)
    private InstrumentClassification instrumentClassification;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    protected SecurityIdentity() {}

    private SecurityIdentity(Instant createdAt) {
        this.instrumentClassification = InstrumentClassification.UNKNOWN;
        this.createdAt = Objects.requireNonNull(createdAt, "createdAt");
    }

    public static SecurityIdentity unknown(Instant createdAt) { return new SecurityIdentity(createdAt); }

    public UUID getSecurityId() { return securityId; }
    public InstrumentClassification getInstrumentClassification() { return instrumentClassification; }
    public Instant getCreatedAt() { return createdAt; }
}
