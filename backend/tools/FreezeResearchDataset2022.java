import com.fasterxml.jackson.databind.ObjectMapper;
import com.sree.swingengine.analysis.risk.RiskAnalyzer;
import com.sree.swingengine.analysis.risk.RiskStrength;
import com.sree.swingengine.backtest.HistoricalContextBuilder;
import com.sree.swingengine.backtest.data.FrozenResearchDataset;
import com.sree.swingengine.entity.*;
import com.sree.swingengine.market.calendar.NseTradingCalendar;
import java.io.*;
import java.lang.reflect.Field;
import java.nio.file.*;
import java.sql.*;
import java.time.LocalDate;
import java.util.*;

/** Data-only content-addressed freeze. This class has no strategy or simulator dependency. */
class FreezeResearchDataset2022 {
 static final String VERSION="NSE-RESEARCH-2022PREFIX-V1";
 static final LocalDate HISTORY_START=LocalDate.of(2022,1,3), CONFIRMATION_START=LocalDate.of(2023,1,3), CONFIRMATION_END=LocalDate.of(2023,12,29);
 static final Path ROOT=Path.of("research-data").resolve(VERSION), REPORT=Path.of("build/reports/historical-2022");

 public static void main(String[] args)throws Exception{
  if(args.length!=0)throw new IllegalArgumentException("No boundary override permitted");
  var calendar=NseTradingCalendar.loadDefault();var confirmation=calendar.tradingSessionsBetween(CONFIRMATION_START,CONFIRMATION_END);
  if(confirmation.size()!=245||!confirmation.getFirst().equals(CONFIRMATION_START)||!confirmation.getLast().equals(CONFIRMATION_END))throw new IllegalStateException("Confirmation partition drift");
  var approved=new TreeSet<String>();for(var line:Files.readAllLines(REPORT.resolve("official-approved-symbols.tsv")))if(!line.isBlank())approved.add(line.split("\t")[0]);
  if(approved.size()!=302)throw new IllegalStateException("Approved universe drift");
  Files.createDirectories(ROOT.getParent());var stage=Files.createTempDirectory(ROOT.getParent(),".freeze-2022-");
  var mapper=FrozenResearchDataset.mapper();var fields=Arrays.stream(DailyIndicator.class.getDeclaredFields()).filter(f->f.getAnnotation(jakarta.persistence.Column.class)!=null&&!f.getName().equals("tradingDate")).toList();for(var f:fields)f.setAccessible(true);
  var counts=new TreeMap<String,Long>();var properties=new Properties();try(var reader=Files.newBufferedReader(Path.of("src/main/resources/application.properties"))){properties.load(reader);}
  try(var db=DriverManager.getConnection(properties.getProperty("spring.datasource.url"),properties.getProperty("spring.datasource.username"),properties.getProperty("spring.datasource.password"));
      var histories=FreezeResearchDataset.zipped(stage.resolve("confirmation-history.jsonl.gz"));
      var eligibility=FreezeResearchDataset.zipped(stage.resolve("confirmation-eligibility.csv.gz"))){
   db.setReadOnly(true);db.setAutoCommit(false);db.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ);
   String before=FreezeResearchDataset.fingerprint(db);Files.writeString(stage.resolve("database-fingerprint.txt"),before);
   eligibility.write("symbol,date,official_2022,warm,risk_available,gap_free,eligible\n");
   var contexts=new HistoricalContextBuilder();var risk=new RiskAnalyzer();
   try(var statement=db.createStatement();var stocks=statement.executeQuery("select * from stocks order by symbol")){
    while(stocks.next()){
     Stock stock=FreezeResearchDataset.map(stocks,Stock.class);counts.merge("symbols",1L,Long::sum);
     var prices=new ArrayList<DailyPrice>();var indicators=new ArrayList<DailyIndicator>();
     try(var query=db.prepareStatement("select * from daily_price where stock_id=? and trading_date<=? order by trading_date")){query.setLong(1,stock.getId());query.setObject(2,CONFIRMATION_END);try(var rows=query.executeQuery()){while(rows.next())prices.add(FreezeResearchDataset.map(rows,DailyPrice.class));}}
     try(var query=db.prepareStatement("select * from daily_indicator where stock_id=? and trading_date<=? order by trading_date")){query.setLong(1,stock.getId());query.setObject(2,CONFIRMATION_END);try(var rows=query.executeQuery()){while(rows.next())indicators.add(FreezeResearchDataset.map(rows,DailyIndicator.class));}}
     var priceDates=new TreeSet<LocalDate>();for(var row:prices)if(!priceDates.add(row.getTradingDate()))throw new IllegalStateException("Duplicate price "+stock.getSymbol());
     var indicatorDates=new TreeSet<LocalDate>();var byIndicator=new HashMap<LocalDate,DailyIndicator>();for(var row:indicators){if(!indicatorDates.add(row.getTradingDate()))throw new IllegalStateException("Duplicate indicator "+stock.getSymbol());byIndicator.put(row.getTradingDate(),row);}
     if(!priceDates.equals(indicatorDates))throw new IllegalStateException("Unaligned price/indicator history "+stock.getSymbol());
     if(prices.size()>=28){var expected=FreezeResearchDataset.calc(stock,prices);for(var row:expected){var actual=byIndicator.get(row.getTradingDate());if(actual==null)throw new IllegalStateException("Missing indicator "+stock.getSymbol());for(var field:fields){counts.merge("indicator_field_checks",1L,Long::sum);if(!FreezeResearchDataset.equal(field.get(actual),field.get(row),field))throw new IllegalStateException("Indicator mismatch "+stock.getSymbol()+" "+row.getTradingDate()+" "+field.getName());}}}
     var gaps=new TreeSet<LocalDate>();if(!priceDates.isEmpty())for(var date:calendar.tradingSessionsBetween(HISTORY_START,CONFIRMATION_END))if(!date.isBefore(priceDates.first())&&!date.isAfter(priceDates.last())&&!priceDates.contains(date))gaps.add(date);
     boolean official=approved.contains(stock.getSymbol()),anyWarm=false,anyEligible=false;int position=0;
     for(var date:confirmation){
      while(position<prices.size()&&!prices.get(position).getTradingDate().isAfter(date))position++;
      boolean warm=official&&position>=250&&priceDates.contains(date),available=false,gapFree=gaps.headSet(date,true).isEmpty(),eligible=false;
      if(warm){anyWarm=true;counts.merge("warm_evaluations",1L,Long::sum);try{var context=contexts.build(stock,prices,indicators,date,250);available=risk.analyze(context).getStrength()!=RiskStrength.UNAVAILABLE;eligible=available&&gapFree&&Boolean.TRUE.equals(stock.getActive())&&context.getCurrentPrice().getVolume()>0;}catch(IllegalArgumentException ignored){}}
      if(available)counts.merge("risk_available_evaluations",1L,Long::sum);
      if(eligible){anyEligible=true;counts.merge("eligible_evaluations",1L,Long::sum);}
      eligibility.write(stock.getSymbol()+","+date+","+official+","+warm+","+available+","+gapFree+","+eligible+"\n");
     }
     if(official)counts.merge("official_symbols",1L,Long::sum);if(official&&prices.stream().filter(p->p.getTradingDate().getYear()==2022).count()==248)counts.merge("full_2022_symbols",1L,Long::sum);
     if(anyWarm)counts.merge("warm_symbols",1L,Long::sum);if(anyEligible)counts.merge("eligible_symbols",1L,Long::sum);
     FreezeResearchDataset.write(histories,stock,prices,indicators);
    }
   }
   db.rollback();String after=FreezeResearchDataset.fingerprint(db);db.rollback();if(!before.equals(after))throw new IllegalStateException("Database changed during freeze");
  }
  var runtime=new TreeMap<String,String>();
  for(var dir:List.of("src/main/java/com/sree/swingengine/market/indicator","src/main/java/com/sree/swingengine/market/corporate","src/main/java/com/sree/swingengine/analysis","src/main/java/com/sree/swingengine/entity"))
   try(var walk=Files.walk(Path.of(dir))){for(var source:walk.filter(Files::isRegularFile).sorted().toList())copySource(stage,source,runtime);}
  for(var name:List.of("src/main/java/com/sree/swingengine/backtest/HistoricalContextBuilder.java","src/main/java/com/sree/swingengine/market/calendar/NseTradingCalendar.java","src/main/java/com/sree/swingengine/market/enums/TrendDirection.java","src/main/resources/market-data/nse-equity-sessions-2022-2026.csv","src/main/resources/market-data/verified-corporate-actions.csv","src/main/resources/market-data/discontinuity-classifications-2022.csv","src/main/resources/market-data/discontinuity-classifications-2023.csv","src/main/java/com/sree/swingengine/backtest/redesign/BreakoutV4Concept.java","docs/experiments/breakout-v5/protocol.md","docs/experiments/breakout-v5/continuation-sample-limited.freeze.json","tools/FreezeResearchDataset2022.java"))copySource(stage,Path.of(name),runtime);
  for(var name:List.of("coverage-report.txt","daily-coverage.csv","symbol-coverage.csv","internal-gaps.csv","risk-reasons.txt","official-source-manifest.json","official-approved-symbols.tsv","official-verification.json","official-summary.json","discontinuity-classifications-2022.csv"))Files.copy(REPORT.resolve(name),stage.resolve(name));
  mapper.writerWithDefaultPrettyPrinter().writeValue(stage.resolve("counts.json").toFile(),counts);
  var payloads=new TreeMap<String,String>();try(var walk=Files.walk(stage)){for(var file:walk.filter(Files::isRegularFile).sorted().toList())payloads.put(stage.relativize(file).toString(),FrozenResearchDataset.sha256(file));}
  var manifest=new TreeMap<String,Object>();manifest.put("dataset_id",VERSION);manifest.put("history_start",HISTORY_START.toString());manifest.put("confirmation_start",CONFIRMATION_START.toString());manifest.put("confirmation_end",CONFIRMATION_END.toString());manifest.put("confirmation_sessions",confirmation.size());
  manifest.put("universe","All 501 stock records are preserved. Eligibility requires membership in the exact-symbol official 2022 admission manifest, at least 250 causal bars, aligned indicators, current active flag, positive volume, Risk available and no internal canonical gap. This is not a point-in-time constituent reconstruction.");
  manifest.put("price_provenance","Verbatim NSE official raw OHLCV for 302 admitted 2022 exact-symbol histories, seam-verified to admitted official 2023 histories. August 8 uses the official classic NSE bhavcopy because the full-report URL served an Excel container. Other/unapproved stored histories are retained but ineligible.");
  manifest.put("indicator_provenance","Current IndicatorHistoryCalculator, archived and hashed; all stored rows through 2023-12-29 matched causal full-prefix recomputation at persisted column scales.");
  manifest.put("risk_policy","Unchanged RiskAnalyzer. Forty detected 2022 discontinuities remain UNVERIFIED and quarantined; no adjustment or corporate-action inference. Existing exact-date verified actions remain catalogued.");
  manifest.put("hypothesis","BREAKOUT-V5-CONTINUATION-SAMPLE-LIMITED-V1 is hash-frozen but was not run on this partition. V5 gates remain unchanged.");
  manifest.put("sealed","No Baseline, CONTINUATION or other strategy outcomes were computed. DEV-B, NEW FORWARD and NEW HISTORICAL HOLDOUT remain outside this snapshot and locked.");
  manifest.put("counts",counts);manifest.put("runtime_sources",runtime);manifest.put("snapshot_files",payloads);
  mapper.writerWithDefaultPrettyPrinter().writeValue(stage.resolve("manifest.json").toFile(),manifest);
  String hash=FrozenResearchDataset.sha256(stage.resolve("manifest.json"));verify(stage,hash,Path.of("."));
  if(Files.exists(ROOT)){String old=FrozenResearchDataset.sha256(ROOT.resolve("manifest.json"));if(!old.equals(hash))throw new IllegalStateException("Frozen version differs; refused overwrite: "+stage);verify(ROOT,old,Path.of("."));deleteStage(stage);System.out.println("RERUN_IDENTICAL=true");}
  else Files.move(stage,ROOT);
  System.out.println("DATASET="+VERSION+" MANIFEST_SHA256="+hash);System.out.println("COUNTS="+counts);
 }
 static void verify(Path root,String pin,Path repository)throws Exception{
  if(!pin.matches("[0-9a-f]{64}")||!FrozenResearchDataset.sha256(root.resolve("manifest.json")).equals(pin))throw new IllegalStateException("Manifest pin mismatch");
  var manifest=FrozenResearchDataset.mapper().readTree(root.resolve("manifest.json").toFile());if(!VERSION.equals(manifest.path("dataset_id").asText())||!CONFIRMATION_START.toString().equals(manifest.path("confirmation_start").asText())||!CONFIRMATION_END.toString().equals(manifest.path("confirmation_end").asText()))throw new IllegalStateException("Version/boundary mismatch");
  for(var iterator=manifest.path("snapshot_files").fields();iterator.hasNext();){var item=iterator.next();if(!FrozenResearchDataset.sha256(inside(root,item.getKey())).equals(item.getValue().asText()))throw new IllegalStateException("Payload drift: "+item.getKey());}
  for(var iterator=manifest.path("runtime_sources").fields();iterator.hasNext();){var item=iterator.next();if(!FrozenResearchDataset.sha256(inside(repository,item.getKey())).equals(item.getValue().asText()))throw new IllegalStateException("Source drift: "+item.getKey());}
 }
 static Path inside(Path root,String child)throws Exception{var base=root.toRealPath();var result=base.resolve(child).normalize();if(!result.startsWith(base)||!result.toRealPath().startsWith(base))throw new IOException("Path escape");return result;}
 static void copySource(Path stage,Path source,Map<String,String> runtime)throws Exception{var target=stage.resolve("sources").resolve(source);Files.createDirectories(target.getParent());Files.copy(source,target);runtime.put(source.toString(),FrozenResearchDataset.sha256(source));}
 static void deleteStage(Path stage)throws Exception{try(var walk=Files.walk(stage)){for(var file:walk.sorted(Comparator.reverseOrder()).toList())Files.delete(file);}}
}
