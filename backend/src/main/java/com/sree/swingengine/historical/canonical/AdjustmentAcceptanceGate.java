package com.sree.swingengine.historical.canonical;
import com.sree.swingengine.historical.entity.*;
import java.util.*;
public final class AdjustmentAcceptanceGate {
 private AdjustmentAcceptanceGate(){}
 public record Result(boolean passed,List<String> failures){public void requirePassed(){if(!passed)throw new IllegalStateException("Phase 3B blocked: "+failures);}}
 public static Result evaluate(List<CanonicalCorporateAction> actions,long rawCount){
 List<String> failures=new ArrayList<>();Set<UUID> evidence=new HashSet<>();
 for(var a:actions){a.getObservations().forEach(o->evidence.add(o.getId()));
 boolean mechanical=MechanicalPurposeParser.mechanical(a.getActionType());
 if(mechanical){boolean exact=!MechanicalPurposeParser.parse(a.getPurposeRawRepresentative()).isEmpty();
 if(a.isSufficientPriceEvidence()&&a.getSecurityId()==null)failures.add(a.getSymbol()+": identity unresolved with price evidence");
 if(a.getAdjustmentEligibility()==AdjustmentEligibility.MECHANICAL_ADJUSTABLE&&(!exact||a.getSecurityId()==null||a.getCanonicalStatus()!=CanonicalStatus.CONFIRMED))failures.add(a.getSymbol()+": unsafe mechanical eligibility");
 if((!exact||a.getSecurityId()==null||a.getCanonicalStatus()!=CanonicalStatus.CONFIRMED)&&a.getAdjustmentEligibility()!=AdjustmentEligibility.QUARANTINE)failures.add(a.getSymbol()+": missing quarantine");
 }
 }
 if(evidence.size()!=rawCount)failures.add("Raw observations not fully linked: "+evidence.size()+"/"+rawCount);
 if(rawCount==0)failures.add("No real evidence validated");
 return new Result(failures.isEmpty(),List.copyOf(failures));
 }
}
