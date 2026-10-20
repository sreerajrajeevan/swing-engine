import com.sree.swingengine.historical.entity.*;
import com.sree.swingengine.historical.model.*;
import com.sree.swingengine.historical.repository.*;
import com.sree.swingengine.historical.importer.*;
import com.sree.swingengine.historical.canonical.*;
import com.sree.swingengine.historical.adjustment.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import java.nio.file.*;
import java.time.*;
import java.math.*;
import java.lang.reflect.*;
import java.util.zip.*;

/** Official-file replay using existing services and isolated in-memory repositories; no DB writes. */
public class RelativeStrengthOfficialEvidence {
 static final List<SourceArtifact> sources=new ArrayList<>();
 static final List<CorporateActionObservation> observations=new ArrayList<>();
 static final List<HistoricalDailyPrice> prices=new ArrayList<>();
 static final List<CanonicalCorporateAction> actions=new ArrayList<>();
 static void id(Object o,String field,String key)throws Exception {Field f=o.getClass().getDeclaredField(field);f.setAccessible(true);f.set(o,UUID.nameUUIDFromBytes(key.getBytes(java.nio.charset.StandardCharsets.UTF_8)));}
 @SuppressWarnings("unchecked") static <T>T repository(Class<T> type,java.util.function.BiFunction<String,Object[],Object> handler){
  return (T)Proxy.newProxyInstance(type.getClassLoader(),new Class<?>[]{type},(p,m,a)->handler.apply(m.getName(),a));
 }
 static Object unsupported(String name){throw new IllegalArgumentException("Unexpected repository operation: "+name);}
 public static void main(String[] args)throws Exception {
  Path root=Path.of(args[0]);UUID knownSecurity=UUID.fromString(args[1]);String expectedIsin=args[2];
  var security=SecurityIdentity.unknown(Instant.EPOCH);
  Field sf=SecurityIdentity.class.getDeclaredField("securityId");sf.setAccessible(true);sf.set(security,knownSecurity);
  var parser=new CmBhavcopyParser();
  for(String name:List.of("cm31JUL2017bhav.csv.zip","cm01AUG2017bhav.csv.zip")){
   Path csv=Files.createTempFile("official-jay-",".csv");
   try(ZipFile z=new ZipFile(root.resolve(name).toFile())){var e=z.entries().nextElement();try(var in=z.getInputStream(e)){Files.copy(in,csv,StandardCopyOption.REPLACE_EXISTING);}}
   try{
    var parsed=parser.parse(parser.probe(csv));
    var source=SourceArtifact.create(name,parsed.tradeDate(),parsed.sha256(),Instant.EPOCH,"OLD_CM_BHAVCOPY",SourceType.NSE_CM_BHAVCOPY);id(source,"id",parsed.sha256());
    var rows=parsed.rows().stream().filter(r->r.symbol().equals("JAYAGROGN")&&r.series().equals("EQ")).toList();
    if(rows.size()!=1)throw new IllegalArgumentException("Nonunique official JAYAGROGN price");var r=rows.getFirst();
    if(!r.isin().equals(expectedIsin))throw new IllegalArgumentException("Official ISIN differs; no inferred identity merge");
    prices.add(new HistoricalDailyPrice(security,source,r.sourceRowNumber(),r.tradeDate(),r.symbol(),r.series(),r.isin(),new BigDecimal(r.open()),new BigDecimal(r.high()),new BigDecimal(r.low()),new BigDecimal(r.close()),new BigDecimal(r.last()),new BigDecimal(r.prevClose()),Long.parseLong(r.tradedQuantity()),new BigDecimal(r.tradedValue()),Long.parseLong(r.totalTrades()),r.rawValues()));
   }finally{Files.deleteIfExists(csv);}
  }
  var sourceRepo=repository(SourceArtifactRepository.class,(n,a)->switch(n){
   case "existsBySha256"->sources.stream().anyMatch(s->s.getSha256().equals(a[0]));
   case "save"->{var s=(SourceArtifact)a[0];try{id(s,"id",s.getSha256());}catch(Exception e){throw new RuntimeException(e);}sources.add(s);yield s;}
   default->unsupported(n);});
  var rawRepo=repository(CorporateActionObservationRepository.class,(n,a)->switch(n){
   case "findAll"->observations;
   case "existsByActionKey"->observations.stream().anyMatch(r->r.getActionKey().equals(a[0]));
   case "save"->{var r=(CorporateActionObservation)a[0];try{id(r,"id",r.getSourceArtifact().getSha256()+":"+r.getSourceEntry()+":"+r.getSourceRowNumber());}catch(Exception e){throw new RuntimeException(e);}observations.add(r);yield r;}
   default->unsupported(n);});
  var priceRepo=repository(HistoricalDailyPriceRepository.class,(n,a)->switch(n){
   case "findByTradeDateAndSeries"->prices.stream().filter(p->p.getTradeDate().equals(a[0])&&p.getSeries().equals(a[1])).toList();
   case "findBySourceArtifactSourceType"->prices;
   default->unsupported(n);});
  var instruments=new ArrayList<InstrumentClassificationObservation>();
  var instrumentRepo=repository(InstrumentClassificationObservationRepository.class,(n,a)->switch(n){case "findAll"->instruments;case "save"->{instruments.add((InstrumentClassificationObservation)a[0]);yield a[0];}default->unsupported(n);});
  var quarantineRepo=repository(HistoricalImportQuarantineRepository.class,(n,a)->{throw new IllegalArgumentException("Official parser quarantined evidence");});
  var importer=new PrZipImportService(sourceRepo,rawRepo,instrumentRepo,priceRepo,quarantineRepo);
  var imports=new ArrayList<PrZipImportService.Report>();
  for(String n:List.of("PR310717.zip","PR010817.zip")){
   var report=importer.importZip(root.resolve(n));if(!report.errors().isEmpty())throw new IllegalArgumentException(report.errors().toString());imports.add(report);
  }
  observations.removeIf(r->!r.getSymbol().equals("JAYAGROGN"));
  if(observations.size()!=4)throw new IllegalArgumentException("Expected EQ/BE observations on both dates");
  var canonicalRepo=repository(CanonicalCorporateActionRepository.class,(n,a)->switch(n){
   case "findByCanonicalKey"->actions.stream().filter(x->x.getCanonicalKey().equals(a[0])).findFirst();
   case "save"->{var x=(CanonicalCorporateAction)a[0];if(x.getActionId()==null)try{id(x,"actionId",x.getCanonicalKey());}catch(Exception e){throw new RuntimeException(e);}if(!actions.contains(x))actions.add(x);yield x;}
   default->unsupported(n);});
  var symbolRepo=repository(SymbolHistoryRepository.class,(n,a)->n.equals("findAll")?List.of():unsupported(n));
  var identifierRepo=repository(IdentifierHistoryRepository.class,(n,a)->n.equals("findAll")?List.of():unsupported(n));
  var canonicalizer=new CorporateActionCanonicalizer(rawRepo,canonicalRepo,priceRepo,symbolRepo,identifierRepo);
  var stats=canonicalizer.canonicalize();if(actions.size()!=1)throw new IllegalArgumentException("Canonical event not unique");var action=actions.getFirst();
  if(!knownSecurity.equals(action.getSecurityId())||action.getCanonicalStatus()!=CanonicalStatus.CONFIRMED)throw new IllegalArgumentException("Official action unresolved");
  var pre=LocalDate.of(2017,7,31);var ex=LocalDate.of(2017,8,1);
  if(AnalyticalSplitSeries.factor(action,pre).isPresent())throw new IllegalArgumentException("Pre-ex factor leakage");
  var f=AnalyticalSplitSeries.factor(action,ex).orElseThrow();
  var raw=prices.stream().map(p->new AnalyticalSplitSeries.Price(knownSecurity,p.getTradeDate(),p.getOpen(),p.getHigh(),p.getLow(),p.getClose(),p.getPrevClose())).toList();
  var before=AnalyticalSplitSeries.construct(raw,actions,pre,AnalyticalSplitSeries.Mode.ANALYTICAL_ADJUSTED);
  if(before.size()!=1||before.getFirst().close().compareTo(raw.getFirst().close())!=0)throw new IllegalArgumentException("Pre-ex history changed");
  var adjusted=AnalyticalSplitSeries.construct(raw,actions,ex,AnalyticalSplitSeries.Mode.ANALYTICAL_ADJUSTED);
  if(adjusted.getLast().close().compareTo(raw.getLast().close())!=0)throw new IllegalArgumentException("Ex-day row adjusted");
  var savedId=action.getActionId();if(!canonicalizer.canonicalize().equals(stats)||!savedId.equals(actions.getFirst().getActionId()))throw new IllegalArgumentException("Nonidempotent canonicalization");
  Map<String,Object> out=new LinkedHashMap<>();out.put("isolated_replay_no_database_mutation",true);out.put("imports",imports.stream().map(r->Map.of("files",r.files(),"skipped",r.skipped(),"bcObservations",r.bcObservations(),"uniqueActions",r.uniqueActions(),"duplicateObservations",r.duplicateObservations(),"etfObservations",r.etfObservations(),"smeObservations",r.smeObservations(),"archiveSessionDate",r.archiveSessionDate().toString(),"formatVersion",r.formatVersion(),"errors",r.errors())).toList());out.put("canonical_statistics",stats);out.put("security_id",knownSecurity.toString());out.put("action_id",action.getActionId().toString());out.put("type",action.getActionType().name());out.put("status",action.getCanonicalStatus().name());out.put("eligibility",action.getAdjustmentEligibility().name());out.put("purposeRaw",action.getPurposeRawRepresentative());out.put("ex_date",ex.toString());out.put("record_date",action.getRecordDate().toString());out.put("first_observed_session",action.getFirstObservedSession().toString());out.put("last_observed_session",action.getLastObservedSession().toString());out.put("numerator",f.exactPriceFactor().numerator().toString());out.put("denominator",f.exactPriceFactor().denominator().toString());out.put("share_multiplier",f.shareMultiplier().toPlainString());out.put("raw_pre_close",raw.getFirst().close().toPlainString());out.put("adjusted_pre_close",adjusted.getFirst().close().toPlainString());out.put("ex_open",raw.getLast().open().toPlainString());out.put("ex_high",raw.getLast().high().toPlainString());out.put("ex_low",raw.getLast().low().toPlainString());out.put("ex_close",raw.getLast().close().toPlainString());out.put("ex_prev_close",raw.getLast().prevClose().toPlainString());out.put("raw_open_discontinuity",raw.getLast().open().divide(raw.getFirst().close(),MathContext.DECIMAL128).subtract(BigDecimal.ONE).toPlainString());out.put("adjusted_open_discontinuity",raw.getLast().open().divide(adjusted.getFirst().close(),MathContext.DECIMAL128).subtract(BigDecimal.ONE).toPlainString());out.put("causality_and_rerun_checks",true);
  Files.writeString(root.getParent().resolve("official-canonical-validation.json"),new ObjectMapper().writerWithDefaultPrettyPrinter().writeValueAsString(out)+"\n");System.out.println("Official canonicalization and pre/ex discontinuity checks passed");
 }
}
