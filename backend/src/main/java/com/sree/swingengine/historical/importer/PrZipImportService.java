package com.sree.swingengine.historical.importer;

import com.sree.swingengine.historical.entity.*;
import com.sree.swingengine.historical.model.*;
import com.sree.swingengine.historical.repository.*;
import org.apache.commons.csv.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.MessageDigest;
import java.time.*;
import java.time.format.*;
import java.util.*;
import java.util.zip.*;

@Service
public class PrZipImportService {
 public static final String FORMAT_VERSION="NSE_PR_ZIP_V2";
 private static final Set<String> ETF_HEADERS=Set.of("MARKET","SERIES","SYMBOL","SECURITY","PREVIOUS CLOSE PRICE","OPEN PRICE","HIGH PRICE","LOW PRICE","CLOSE PRICE","NET TRADED VALUE","NET TRADED QTY","TRADES","52 WEEK HIGH","52 WEEK LOW","UNDERLYING");
 private static final Set<String> SME_HEADERS=Set.of("MARKET","SERIES","SYMBOL","SECURITY","PREV_CL_PR","OPEN_PRICE","HIGH_PRICE","LOW_PRICE","CLOSE_PRICE","NET_TRDVAL","NET_TRDQTY","CORP_IND","HI_52_WK","LO_52_WK");
 private final HistoricalImportQuarantineRepository quarantines;
 private final SourceArtifactRepository sources;
 private final CorporateActionObservationRepository actions;
 private final InstrumentClassificationObservationRepository instruments;
 private final HistoricalDailyPriceRepository prices;
 public PrZipImportService(SourceArtifactRepository sources, CorporateActionObservationRepository actions,
 InstrumentClassificationObservationRepository instruments, HistoricalDailyPriceRepository prices, HistoricalImportQuarantineRepository quarantines) {
 this.quarantines=quarantines;
 this.sources=sources;this.actions=actions;this.instruments=instruments;this.prices=prices;
 }
 public static LocalDate session(Path path) {
 String n=path.getFileName().toString();
 if(!n.matches("(?i)PR[0-9]{6}\\.zip")) throw new IllegalArgumentException("Expected PRDDMMYY.zip");
 return LocalDate.parse(n.substring(2,8),new DateTimeFormatterBuilder().appendPattern("ddMM")
 .appendValueReduced(java.time.temporal.ChronoField.YEAR,2,2,2000).toFormatter());
 }
 @Transactional
 public Report importZip(Path path) throws Exception {
 LocalDate date=session(path);
 String hash=HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(path)));
 if(sources.existsBySha256(hash)) return new Report(0,1,0,0,0,0,0,List.of(),List.of(),List.of(),List.of(),date,FORMAT_VERSION,List.of(),0);
 List<RawEntry> entries=new ArrayList<>();
 try(ZipFile zip=new ZipFile(path.toFile())) {
 Enumeration<? extends ZipEntry> all=zip.entries();Set<String> names=new HashSet<>();
 while(all.hasMoreElements()) {
 ZipEntry e=all.nextElement();String name=e.getName();
 if(!name.matches("(?i)(bc|etf|sme)(?:[0-9]{6}|[0-9]{8})\\.csv")) continue;
 if(!names.add(name.toLowerCase(Locale.ROOT))) throw new IllegalArgumentException("Duplicate ZIP entry "+name);
 String digits=name.replaceAll("(?i)^(bc|etf|sme)|\\.csv$","");
 LocalDate memberDate=digits.length()==6?session(Path.of("PR"+digits+".zip")):
 LocalDate.parse(digits,DateTimeFormatter.ofPattern("ddMMuuuu").withResolverStyle(ResolverStyle.STRICT));
 if(!memberDate.equals(date)) throw new IllegalArgumentException("ZIP entry session mismatch: "+name);
 try(InputStream in=zip.getInputStream(e)) {
 byte[] bytes=in.readNBytes(10_000_001);if(bytes.length>10_000_000)throw new IllegalArgumentException("Oversize entry");
 String text=new String(bytes,StandardCharsets.UTF_8);
 // Verified legacy PR files contain literal backslash-r/backslash-n separators.
 if(!text.contains("\n") && text.contains("\\r\\n")) text=text.replace("\\r\\n","\n");
 entries.add(new RawEntry(name,text));
 }
 }
 }
 if(entries.isEmpty()) throw new IllegalArgumentException("No supported PR CSV entries");
 SourceArtifact source=sources.save(SourceArtifact.create(path.getFileName().toString(),date,hash,Instant.now(),FORMAT_VERSION,SourceType.PR_ZIP));
 long bc=0,unique=0,duplicates=0,etf=0,sme=0; List<String> errors=new ArrayList<>(),matched=new ArrayList<>(),missing=new ArrayList<>(),unexpected=new ArrayList<>();
 Set<String> etfSymbols=new HashSet<>(),keys=new HashSet<>();
 Map<String,Set<String>> crossSeries=new HashMap<>();
 actions.findAll().forEach(a->crossSeries.computeIfAbsent(a.getCrossSeriesKey(),k->new HashSet<>()).add(a.getSeries()));
 long probableCrossSeriesDuplicates=0; List<String> schemas=new ArrayList<>();
 Map<String,HistoricalDailyPrice> daily=new HashMap<>();
 prices.findByTradeDateAndSeries(date,"EQ").forEach(p->daily.put(p.getSymbol(),p));
 long entryIndex=0;
 for(RawEntry entry:entries) {
 entryIndex++;
 boolean isBc=entry.name().toLowerCase(Locale.ROOT).startsWith("bc");
 try(CSVParser csv=CSVFormat.DEFAULT.builder().setHeader().setSkipHeaderRecord(true).setIgnoreEmptyLines(true).build().parse(new StringReader(entry.text()))) {
 Set<String> required=isBc?Set.of("SERIES","SYMBOL","SECURITY","RECORD_DT","BC_STRT_DT","BC_END_DT","EX_DT","ND_STRT_DT","ND_END_DT","PURPOSE"):(entry.name().toLowerCase(Locale.ROOT).startsWith("etf")?ETF_HEADERS:SME_HEADERS);
 if(!csv.getHeaderMap().keySet().equals(required))throw new IllegalArgumentException("Unknown schema in "+entry.name()+": "+csv.getHeaderNames());
 schemas.add(entry.name()+": "+(isBc?"BC_V1":entry.name().toLowerCase(Locale.ROOT).startsWith("etf")?"ETF_V1":"SME_V1"));
 for(CSVRecord r:csv) {
 try {
 String symbol=r.get("SYMBOL").trim(),series=r.get("SERIES").trim();
 if(symbol.isEmpty()||series.isEmpty())throw new IllegalArgumentException("Missing symbol/series");
 if(isBc) {
 String purpose=r.get("PURPOSE"); LocalDate ex=day(r.get("EX_DT")),record=day(r.get("RECORD_DT"));
 String identity=String.join("\u001f",symbol,series,String.valueOf(ex),String.valueOf(record),
 String.valueOf(day(r.get("BC_STRT_DT"))),String.valueOf(day(r.get("BC_END_DT"))),
 String.valueOf(day(r.get("ND_STRT_DT"))),String.valueOf(day(r.get("ND_END_DT"))),purpose.trim().replaceAll("\\s+"," ").toUpperCase(Locale.ROOT));
 String key=HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(identity.getBytes(StandardCharsets.UTF_8)));
 String crossKey=HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(identity.replaceFirst(java.util.regex.Pattern.quote(symbol+"\u001f"+series+"\u001f"),java.util.regex.Matcher.quoteReplacement(symbol+"\u001f")).getBytes(StandardCharsets.UTF_8)));
 Set<String> priorSeries=crossSeries.computeIfAbsent(crossKey,k->new HashSet<>());
 if(priorSeries.stream().anyMatch(previous->!previous.equals(series))) probableCrossSeriesDuplicates++;
 priorSeries.add(series);
 boolean duplicate=!keys.add(key)||actions.existsByActionKey(key);
 actions.save(CorporateActionObservation.builder().sourceArtifact(source).sourceRowNumber(r.getRecordNumber())
 .crossSeriesKey(crossKey).sourceEntry(entry.name()).archiveSessionDate(date).actionKey(key).symbol(symbol).series(series).securityName(r.get("SECURITY"))
 .recordDate(record).exDate(ex).bookClosureStartDate(day(r.get("BC_STRT_DT")))
 .bookClosureEndDate(day(r.get("BC_END_DT"))).noDeliveryStartDate(day(r.get("ND_STRT_DT")))
 .noDeliveryEndDate(day(r.get("ND_END_DT"))).purposeRaw(purpose).classification(ActionClassification.classify(purpose)).build());
 bc++;if(duplicate)duplicates++;else unique++;
 } else {
 boolean isEtf=entry.name().toLowerCase(Locale.ROOT).startsWith("etf");
 instruments.save(InstrumentClassificationObservation.builder().sourceArtifact(source).sourceRowNumber(r.getRecordNumber())
 .sourceEntry(entry.name()).symbol(symbol).series(series).observedOn(date).classification(isEtf?ObservedInstrumentClassification.ETF:ObservedInstrumentClassification.SME)
 .rawRow(r.toString()).build());
 if(isEtf){etf++;etfSymbols.add(symbol);HistoricalDailyPrice p=daily.get(symbol);
 if(p==null)missing.add(symbol);else matched.add(symbol+" ISIN="+p.getIsin());}else sme++;
 }
 }catch(RuntimeException error){errors.add(entry.name()+" row "+r.getRecordNumber()+": "+error.getMessage());
 quarantines.save(new HistoricalImportQuarantine(source,entryIndex*1000000+r.getRecordNumber(),date,"INVALID_PR_ROW",entry.name()+": "+r.toString()));}
 }
 }
 }
 // Only previously explicit ETF evidence is a meaningful unexpected-set comparator.
 instruments.findAll().stream().filter(o->o.getClassification()==ObservedInstrumentClassification.ETF&&o.getObservedOn().equals(date))
 .map(InstrumentClassificationObservation::getSymbol).distinct().filter(s->daily.containsKey(s)&&!etfSymbols.contains(s)).forEach(unexpected::add);
 return new Report(1,0,bc,unique,duplicates,etf,sme,List.copyOf(matched),List.copyOf(missing),List.copyOf(unexpected),List.copyOf(errors),date,FORMAT_VERSION,List.copyOf(schemas),probableCrossSeriesDuplicates);
 }
 private static LocalDate day(String value){
 if(value.isBlank())return null;String text=value.trim();
 if(text.matches("[0-9]{2}/[0-9]{2}/[0-9]{4}"))return LocalDate.parse(text,DateTimeFormatter.ofPattern("dd/MM/uuuu").withResolverStyle(ResolverStyle.STRICT));
 if(text.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}"))return LocalDate.parse(text,DateTimeFormatter.ISO_LOCAL_DATE);
 throw new IllegalArgumentException("Unknown nonblank BC date format: "+value);
 }
 record RawEntry(String name,String text){}
 public record Report(long files,long skipped,long bcObservations,long uniqueActions,long duplicateObservations,long etfObservations,long smeObservations,
 List<String> matched,List<String> missing,List<String> unexpected,List<String> errors, LocalDate archiveSessionDate,String formatVersion,List<String> schemas,long probableCrossSeriesDuplicates){}
}
