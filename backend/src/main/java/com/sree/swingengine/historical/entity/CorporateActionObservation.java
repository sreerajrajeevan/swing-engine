package com.sree.swingengine.historical.entity;
import jakarta.persistence.*;
import lombok.*;
import java.time.LocalDate;
import java.util.UUID;
import com.sree.swingengine.historical.model.*;
@org.hibernate.annotations.Immutable
@Entity @Table(name="historical_corporate_action_observation", uniqueConstraints=@UniqueConstraint(columnNames={"source_artifact_id","source_row_number"}))
@Getter @Builder @NoArgsConstructor @AllArgsConstructor
public class CorporateActionObservation {
    @Id @GeneratedValue(strategy=GenerationType.UUID) private UUID id;
    @ManyToOne(optional=false) private SourceArtifact sourceArtifact;
    @Column(nullable=false) private String actionKey;
    private String crossSeriesKey;
    private LocalDate archiveSessionDate;
    private String sourceEntry;
    private String series;
    private String symbol;
    private String securityName;
    private LocalDate recordDate;
    private LocalDate bookClosureStartDate;
    private LocalDate bookClosureEndDate;
    private LocalDate exDate;
    private LocalDate noDeliveryStartDate;
    private LocalDate noDeliveryEndDate;
    @Column(columnDefinition="text", nullable=false) private String purposeRaw;
    @Enumerated(EnumType.STRING) private ActionClassification classification;
    private long sourceRowNumber;
}
