package com.sree.swingengine.historical.entity;
import jakarta.persistence.*;
import lombok.*;
import java.time.LocalDate;
import java.util.UUID;
import com.sree.swingengine.historical.model.*;
@Entity @Table(name="historical_instrument_classification_observation", uniqueConstraints=@UniqueConstraint(columnNames={"source_artifact_id","source_row_number","source_entry"}))
@Getter @Builder @NoArgsConstructor @AllArgsConstructor
public class InstrumentClassificationObservation {
    @Id @GeneratedValue(strategy=GenerationType.UUID) private UUID id;
    @ManyToOne(optional=false) private SourceArtifact sourceArtifact;
    private String symbol;
    private String series;
    private LocalDate observedOn;
    @Enumerated(EnumType.STRING) private ObservedInstrumentClassification classification;
    @Column(columnDefinition="text") private String rawRow;
    private long sourceRowNumber;
    private String sourceEntry;
}
