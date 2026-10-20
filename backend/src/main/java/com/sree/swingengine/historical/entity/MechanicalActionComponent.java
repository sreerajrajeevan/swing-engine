package com.sree.swingengine.historical.entity;
import com.sree.swingengine.historical.canonical.*;
import jakarta.persistence.*;
import lombok.*;
import java.math.BigDecimal;
@Embeddable @Getter @NoArgsConstructor @AllArgsConstructor
public class MechanicalActionComponent {
 @Enumerated(EnumType.STRING) private CanonicalActionType componentType;
 @Column(precision=38,scale=12) private BigDecimal operandA;
 @Column(precision=38,scale=12) private BigDecimal operandB;
 public ExactRatio exactPriceFactor(){return componentType==CanonicalActionType.BONUS?ExactRatio.of(operandB,operandA.add(operandB)):ExactRatio.of(operandB,operandA);}
 public BigDecimal componentPriceFactor(){return exactPriceFactor().decimal();}
 public BigDecimal componentShareMultiplier(){return exactPriceFactor().reciprocal().decimal();}
}
