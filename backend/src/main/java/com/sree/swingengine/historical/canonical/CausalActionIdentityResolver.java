package com.sree.swingengine.historical.canonical;
import com.sree.swingengine.historical.entity.*;
import java.time.LocalDate;
import java.util.*;
public final class CausalActionIdentityResolver {
 private CausalActionIdentityResolver(){}
 public record Resolution(UUID securityId,IdentityResolutionReason reason,boolean sufficientPriceEvidence){}
 public static Resolution resolve(CanonicalCorporateAction action,List<CorporateActionObservation> observations,
 List<HistoricalDailyPrice> prices,List<SymbolHistory> symbols,List<IdentifierHistory> identifiers){
 if(action.getExDate()==null)return new Resolution(null,IdentityResolutionReason.NO_EX_DATE,false);
 var anchor=action.getExDate();var known=action.getFirstObservedSession();
 var nearby=prices.stream().filter(p->p.getSourceArtifact().getSourceType()==com.sree.swingengine.historical.model.SourceType.NSE_CM_BHAVCOPY&&p.getSymbol().equals(action.getSymbol())&&!p.getTradeDate().isAfter(known)
 &&!p.getTradeDate().isBefore(anchor.minusDays(31))&&!p.getTradeDate().isAfter(anchor.plusDays(31))
 &&!p.getSourceArtifact().getTradeDate().isAfter(known)).toList();
 if(nearby.isEmpty())return new Resolution(null,IdentityResolutionReason.NO_PRICE_EVIDENCE,false);
 Set<String> series=new HashSet<>();observations.forEach(o->series.add(o.getSeries()));
 var exact=nearby.stream().filter(p->series.contains(p.getSeries())).toList();
 var candidates=exact.isEmpty()?nearby:exact;
 Set<UUID> ids=new HashSet<>();Set<String> isins=new HashSet<>();
 candidates.forEach(p->{ids.add(p.getSecurity().getSecurityId());if(p.getIsin()!=null&&!p.getIsin().isBlank())isins.add(p.getIsin());});
 if(ids.size()!=1)return new Resolution(null,IdentityResolutionReason.MULTIPLE_IDENTITIES,true);
 if(isins.size()!=1)return new Resolution(null,IdentityResolutionReason.ISIN_CHANGED_OR_UNKNOWN,true);
 UUID id=ids.iterator().next();String isin=isins.iterator().next();
 // History observations are evidence only from their observed session onward; never extend future evidence backwards.
 var knownSymbols=symbols.stream().filter(s->s.getSourceArtifact().getSourceType()==com.sree.swingengine.historical.model.SourceType.NSE_CM_BHAVCOPY&&!s.getObservedOn().isAfter(known)&&!s.getSourceArtifact().getTradeDate().isAfter(known)).toList();
 var knownIds=identifiers.stream().filter(i->i.getSourceArtifact().getSourceType()==com.sree.swingengine.historical.model.SourceType.NSE_CM_BHAVCOPY&&!i.getObservedOn().isAfter(known)&&!i.getSourceArtifact().getTradeDate().isAfter(known)).toList();
 if(knownSymbols.stream().anyMatch(s->s.getSymbol().equals(action.getSymbol())&& !s.getSecurity().getSecurityId().equals(id)
 &&!s.getObservedOn().isBefore(anchor.minusDays(31))))return new Resolution(null,IdentityResolutionReason.MULTIPLE_IDENTITIES,true);
 if(knownIds.stream().anyMatch(i->i.getIdentifierValue().equals(isin)&&!i.getSecurity().getSecurityId().equals(id)
 &&!i.getObservedOn().isBefore(anchor.minusDays(31))))return new Resolution(null,IdentityResolutionReason.MULTIPLE_IDENTITIES,true);
 if(knownIds.stream().anyMatch(i->i.getSecurity().getSecurityId().equals(id)&&!i.getIdentifierValue().equals(isin)
 &&!i.getObservedOn().isBefore(anchor.minusDays(31))))return new Resolution(null,IdentityResolutionReason.ISIN_CHANGED_OR_UNKNOWN,true);
 return new Resolution(id,null,true);
 }
}
