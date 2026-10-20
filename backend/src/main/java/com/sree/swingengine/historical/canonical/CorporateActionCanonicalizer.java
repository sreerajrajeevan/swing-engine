package com.sree.swingengine.historical.canonical;
import com.sree.swingengine.historical.entity.*;
import com.sree.swingengine.historical.repository.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.util.*;
import java.time.LocalDate;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.regex.*;
@Service
public class CorporateActionCanonicalizer {
 private final CorporateActionObservationRepository raw;
 private final CanonicalCorporateActionRepository canonical;
 private final HistoricalDailyPriceRepository prices;
 private final SymbolHistoryRepository symbols;
 private final IdentifierHistoryRepository identifiers;
 public CorporateActionCanonicalizer(CorporateActionObservationRepository raw,CanonicalCorporateActionRepository canonical,HistoricalDailyPriceRepository prices,SymbolHistoryRepository symbols,IdentifierHistoryRepository identifiers){this.symbols=symbols;this.identifiers=identifiers;this.raw=raw;this.canonical=canonical;this.prices=prices;}
 @Transactional public Statistics canonicalize(){
 List<CorporateActionObservation> rows=raw.findAll();
 Map<String,List<CorporateActionObservation>> groups=new TreeMap<>();
 for(var row:rows)groups.computeIfAbsent(key(row),k->new ArrayList<>()).add(row);
 // Identity evidence is evaluated only within 31 days of the event and never after first observation.
 List<HistoricalDailyPrice> history=prices.findBySourceArtifactSourceType(com.sree.swingengine.historical.model.SourceType.NSE_CM_BHAVCOPY);
 long cross=0,repeats=0,confirmed=0,ambiguous=0,unresolved=0,ratios=0,unparsed=0,quarantine=0;
 for(var entry:groups.entrySet()){
 var evidence=entry.getValue();evidence.sort(Comparator.comparing(CorporateActionCanonicalizer::session).thenComparing(r->r.getId().toString()));
 var representative=evidence.getFirst();var first=session(representative);var last=session(evidence.getLast());
 var action=canonical.findByCanonicalKey(entry.getKey()).orElseGet(CanonicalCorporateAction::new);
 action.setCanonicalKey(entry.getKey());action.setSymbol(representative.getSymbol());action.setExDate(representative.getExDate());action.setRecordDate(representative.getRecordDate());
 action.setFirstObservedSession(first);action.setLastObservedSession(last);action.setPurposeRawRepresentative(representative.getPurposeRaw());action.setSourceObservationCount(evidence.size());
 action.setObservations(new HashSet<>(evidence));
 CanonicalActionType type=CanonicalActionType.classify(representative.getPurposeRaw());
 action.setOldFaceValue(null);action.setNewFaceValue(null);action.setBonusNewShares(null);action.setBonusExistingShares(null);
 var components=MechanicalPurposeParser.parse(representative.getPurposeRaw());
 action.setComponents(new ArrayList<>(components));
 boolean parsed=!components.isEmpty();
 if(parsed){type=components.size()>1?CanonicalActionType.COMBINED_MECHANICAL:components.getFirst().getComponentType();
 for(var component:components){if(component.getComponentType()==CanonicalActionType.BONUS){action.setBonusNewShares(component.getOperandA());action.setBonusExistingShares(component.getOperandB());}
 else {action.setOldFaceValue(component.getOperandA());action.setNewFaceValue(component.getOperandB());}}}
 action.setActionType(type);
 var resolution=CausalActionIdentityResolver.resolve(action,evidence,history,symbols.findAll(),identifiers.findAll());
 action.setSecurityId(resolution.securityId());action.setResolutionReason(resolution.reason());action.setSufficientPriceEvidence(resolution.sufficientPriceEvidence());
 if(type==CanonicalActionType.UNKNOWN)action.setResolutionReason(IdentityResolutionReason.AMBIGUOUS_PURPOSE);
 boolean mechanical=MechanicalPurposeParser.mechanical(type);
 CanonicalStatus status=type==CanonicalActionType.UNKNOWN||action.getExDate()==null||mechanical&&!parsed?CanonicalStatus.AMBIGUOUS:
 action.getSecurityId()==null?CanonicalStatus.UNRESOLVED_IDENTITY:
 Set.of(CanonicalActionType.RIGHTS,CanonicalActionType.MERGER,CanonicalActionType.DEMERGER,CanonicalActionType.CAPITAL_REDUCTION,CanonicalActionType.NAME_OR_SYMBOL_CHANGE,CanonicalActionType.OTHER).contains(type)?CanonicalStatus.UNSUPPORTED:CanonicalStatus.CONFIRMED;
 action.setCanonicalStatus(status);
 action.setAdjustmentEligibility(status!=CanonicalStatus.CONFIRMED?AdjustmentEligibility.QUARANTINE:
 mechanical?AdjustmentEligibility.MECHANICAL_ADJUSTABLE:type==CanonicalActionType.DIVIDEND?AdjustmentEligibility.NON_PRICE_ADJUSTING_V1:AdjustmentEligibility.QUARANTINE);
 canonical.save(action);
 cross+=Math.max(0,evidence.stream().map(CorporateActionObservation::getSeries).distinct().count()-1);
 repeats+=Math.max(0,evidence.stream().map(CorporateActionCanonicalizer::session).distinct().count()-1);
 if(status==CanonicalStatus.CONFIRMED)confirmed++;if(status==CanonicalStatus.AMBIGUOUS)ambiguous++;if(status==CanonicalStatus.UNRESOLVED_IDENTITY)unresolved++;
 if(parsed)ratios++;if(mechanical&&!parsed)unparsed++;if(action.getAdjustmentEligibility()==AdjustmentEligibility.QUARANTINE)quarantine++;
 }
 return new Statistics(rows.size(),groups.size(),cross,repeats,confirmed,ambiguous,unresolved,ratios,unparsed,quarantine);
 }
 private static LocalDate session(CorporateActionObservation row){return row.getSourceArtifact().getTradeDate();}
 private static String normalize(String raw){return raw.trim().replaceAll("\\s+"," ").toUpperCase(Locale.ROOT);}
 private static String key(CorporateActionObservation r){
 String text=String.join("\u001f",r.getSymbol(),String.valueOf(r.getExDate()),String.valueOf(r.getRecordDate()),
 String.valueOf(r.getBookClosureStartDate()),String.valueOf(r.getBookClosureEndDate()),String.valueOf(r.getNoDeliveryStartDate()),String.valueOf(r.getNoDeliveryEndDate()),normalize(r.getPurposeRaw()));
 // Undated evidence cannot identify a repeat across archives safely.
 if(r.getExDate()==null&&r.getRecordDate()==null&&r.getBookClosureStartDate()==null&&r.getNoDeliveryStartDate()==null)text+="|"+r.getId();
 try{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));}catch(Exception e){throw new IllegalStateException(e);}
 }
 public record Statistics(long rawObservations,long canonicalActions,long crossSeriesCollapses,long repeatedDayCollapses,long confirmedActions,long ambiguousActions,long unresolvedIdentities,long parsedRatios,long unparsedMechanicalActions,long quarantineRequiredActions){}
}
