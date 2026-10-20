package com.sree.swingengine.historical.entity;
import com.sree.swingengine.historical.canonical.*;
import jakarta.persistence.*;
import lombok.*;
import java.util.*;
import java.time.LocalDate;
import java.math.BigDecimal;
@Entity @Table(name="historical_canonical_corporate_action")
@Getter @Setter @Builder @NoArgsConstructor @AllArgsConstructor
public class CanonicalCorporateAction {
 @Id @GeneratedValue(strategy=GenerationType.UUID) private UUID actionId;
 @Column(nullable=false,unique=true,length=64) private String canonicalKey;
 private UUID securityId;
 @Enumerated(EnumType.STRING) private IdentityResolutionReason resolutionReason;
 private boolean sufficientPriceEvidence;
 private String symbol;
 @Enumerated(EnumType.STRING) private CanonicalActionType actionType;
 private LocalDate exDate;
 private LocalDate recordDate;
 private LocalDate firstObservedSession;
 private LocalDate lastObservedSession;
 @Column(columnDefinition="text") private String purposeRawRepresentative;
 @Enumerated(EnumType.STRING) private CanonicalStatus canonicalStatus;
 private long sourceObservationCount;
 @Column(precision=38,scale=12) private BigDecimal oldFaceValue;
 @Column(precision=38,scale=12) private BigDecimal newFaceValue;
 @Column(precision=38,scale=12) private BigDecimal bonusNewShares;
 @Column(precision=38,scale=12) private BigDecimal bonusExistingShares;
 @Enumerated(EnumType.STRING) private AdjustmentEligibility adjustmentEligibility;
 @ManyToMany @JoinTable(name="historical_canonical_action_evidence",joinColumns=@JoinColumn(name="action_id"),
 inverseJoinColumns=@JoinColumn(name="observation_id"),uniqueConstraints=@UniqueConstraint(columnNames="observation_id"))
 @Builder.Default private Set<CorporateActionObservation> observations=new HashSet<>();
 @ElementCollection @CollectionTable(name="historical_canonical_action_component",joinColumns=@JoinColumn(name="action_id"))
 @OrderColumn(name="component_index") @Builder.Default private List<MechanicalActionComponent> components=new ArrayList<>();
 public boolean availableAt(LocalDate session){return firstObservedSession!=null&&!session.isBefore(firstObservedSession);}
 public boolean effectEligibleAt(LocalDate session){return availableAt(session)&&exDate!=null&&!session.isBefore(exDate)
 &&canonicalStatus==CanonicalStatus.CONFIRMED&&adjustmentEligibility==AdjustmentEligibility.MECHANICAL_ADJUSTABLE;}
}
