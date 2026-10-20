import com.sree.swingengine.backtest.data.FrozenResearchDataset;
import com.sree.swingengine.market.indicator.IndicatorHistoryCalculator;
import com.sree.swingengine.entity.*;
import java.sql.*;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import java.math.*;
import java.lang.reflect.Field;
import java.io.*;
import java.util.zip.GZIPOutputStream;

/** Read-only provenance audit and content-addressed export. Never starts Spring or a strategy. */
class FreezeResearchDataset {
 static final Path ROOT=Path.of("research-data/NSE-RESEARCH-2023PREFIX-V1");
 static final LocalDate DEV=LocalDate.of(2025,3,27), FORWARD=LocalDate.of(2025,5,16), HOLDOUT=LocalDate.of(2025,6,30);
    @SuppressWarnings({"unchecked", "rawtypes"})
    static <T> T map(ResultSet r, Class<T> type) throws Exception {
        T row = type.getConstructor().newInstance();
        for (var f : type.getDeclaredFields()) {
            if (f.getName().equals("stock")) continue;
            String column = f.getName().replaceAll("([a-z])([A-Z])", "$1_$2").toLowerCase();
            var annotation = f.getAnnotation(jakarta.persistence.Column.class);
            if (annotation != null && !annotation.name().isEmpty()) column = annotation.name();
            Object value;
            try { value = r.getObject(column); }
            catch (SQLException e) { column = f.getName().toLowerCase(Locale.ROOT); value = r.getObject(column); }
            if (value == null) continue;
            if (f.getType() == LocalDate.class) value = r.getObject(column, LocalDate.class);
            if (f.getType().isEnum()) value = Enum.valueOf((Class) f.getType(), value.toString());
            f.setAccessible(true);
            f.set(row, value);
        }
        return row;
    }



 static BufferedWriter zipped(Path p)throws Exception{return new BufferedWriter(new OutputStreamWriter(new GZIPOutputStream(Files.newOutputStream(p)),java.nio.charset.StandardCharsets.UTF_8));}
 static List<DailyIndicator> calc(Stock stock,List<DailyPrice> prices)throws Exception{
  if(prices.isEmpty())return List.of();var out=System.out;
  try(var quiet=new PrintStream(OutputStream.nullOutputStream())){System.setOut(quiet);return new IndicatorHistoryCalculator().calculate(stock,prices);}finally{System.setOut(out);}
 }
 static Object scaled(Object a,Field f){return a instanceof BigDecimal n?n.setScale(f.getAnnotation(jakarta.persistence.Column.class).scale(),RoundingMode.HALF_UP):a;}
 static boolean equal(Object a,Object b,Field f){return Objects.equals(scaled(a,f),scaled(b,f));}
 static void normalize(List<DailyIndicator> rows,List<Field> fields)throws Exception{for(var row:rows)for(var f:fields)f.set(row,scaled(f.get(row),f));}
 static void write(BufferedWriter w,Stock s,List<DailyPrice> prices,List<DailyIndicator> indicators)throws Exception{
  w.write(FrozenResearchDataset.mapper().writeValueAsString(new FrozenResearchDataset.HistoryRow(s,prices,indicators)));w.newLine();
 }
 static String fingerprint(Connection db)throws Exception{
  var out=new StringBuilder();
  for(var table:List.of("daily_price","daily_indicator","stocks","paper_journal","paper_signal","paper_trade")){
   try(var q=db.createStatement();var r=q.executeQuery("select count(*),md5(coalesce(string_agg(h,',' order by h),'')) from (select md5(row_to_json(t)::text) h from "+table+" t) x")){r.next();out.append(table+"|"+r.getLong(1)+"|"+r.getString(2)+"\n");}
  }return out.toString();
 }
 public static void main(String[] args)throws Exception{
  if(args.length!=0)throw new IllegalArgumentException("No date/unlock overrides permitted");
  Files.createDirectories(ROOT.getParent());var stage=Files.createTempDirectory(ROOT.getParent(),".freeze-");
  var mapper=FrozenResearchDataset.mapper();var fields=Arrays.stream(DailyIndicator.class.getDeclaredFields()).filter(f->f.getAnnotation(jakarta.persistence.Column.class)!=null&&!f.getName().equals("tradingDate")).toList();for(var f:fields)f.setAccessible(true);
  var imported=new HashSet<String>();for(var line:Files.readAllLines(Path.of("docs/historical-2023/official-approved-symbols.tsv")))imported.add(line.split("\t")[0]);
  var p=new Properties();try(var r=Files.newBufferedReader(Path.of("src/main/resources/application.properties"))){p.load(r);}
  var count=new TreeMap<String,Long>();var perSymbol=new TreeMap<String,Long>();var fieldCount=new TreeMap<String,Long>();
  try(var db=DriverManager.getConnection(p.getProperty("spring.datasource.url"),p.getProperty("spring.datasource.username"),p.getProperty("spring.datasource.password"));
      var dev=zipped(stage.resolve("development.jsonl.gz"));var forward=zipped(stage.resolve("sealed-forward.jsonl.gz"));var holdout=zipped(stage.resolve("sealed-holdout.jsonl.gz"));var drift=zipped(stage.resolve("protected-indicator-provenance.csv.gz"));var eligibility=zipped(stage.resolve("development-eligibility.csv.gz"))){
   db.setReadOnly(true);db.setAutoCommit(false);db.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ);
   String before=fingerprint(db);Files.writeString(stage.resolve("database-fingerprint.txt"),before);
   eligibility.write("symbol,date,warm,risk_available,gap_free,eligible\n");
   drift.write("symbol,stock_id,indicator_id,date,partition,changed_fields,matches_pre2023_seed\n");
   try(var q=db.createStatement();var stocks=q.executeQuery("select * from stocks order by symbol")){
    while(stocks.next()){
     var stock=map(stocks,Stock.class);count.merge("symbols",1L,Long::sum);var prices=new ArrayList<DailyPrice>();var stored=new ArrayList<DailyIndicator>();
     try(var a=db.prepareStatement("select * from daily_price where stock_id=? order by trading_date")){a.setLong(1,stock.getId());try(var r=a.executeQuery()){while(r.next())prices.add(map(r,DailyPrice.class));}}
     try(var a=db.prepareStatement("select * from daily_indicator where stock_id=? order by trading_date")){a.setLong(1,stock.getId());try(var r=a.executeQuery()){while(r.next())stored.add(map(r,DailyIndicator.class));}}
     var by=new HashMap<LocalDate,DailyIndicator>();for(var i:stored)if(by.put(i.getTradingDate(),i)!=null)throw new IllegalStateException("Duplicate indicator date");
     var canonical=calc(stock,prices);var old=imported.contains(stock.getSymbol())?calc(stock,prices.stream().filter(x->x.getTradingDate().getYear()!=2023).toList()):canonical;
     var oldBy=new HashMap<LocalDate,DailyIndicator>();for(var i:old)oldBy.put(i.getTradingDate(),i);
     var currentBy=new HashMap<LocalDate,DailyIndicator>();for(var i:canonical)currentBy.put(i.getTradingDate(),i);
     for(var e:canonical){
      var actual=by.get(e.getTradingDate());if(actual==null)throw new IllegalStateException("Missing indicator row");
      var changed=new ArrayList<String>();boolean oldMatch=true;var prior=oldBy.get(e.getTradingDate());
      for(var f:fields){if(!equal(f.get(actual),f.get(e),f))changed.add(f.getName());if(prior==null||!equal(f.get(actual),f.get(prior),f))oldMatch=false;}
      if(!e.getTradingDate().isAfter(DEV)){count.merge("development_prefix_rows",1L,Long::sum);if(!changed.isEmpty())throw new IllegalStateException("DEVELOPMENT not reproducible: "+stock.getSymbol()+" "+e.getTradingDate());}
      else {
       var partition=!e.getTradingDate().isAfter(FORWARD)?"NEW_FORWARD":!e.getTradingDate().isAfter(HOLDOUT)?"NEW_HISTORICAL_HOLDOUT":"LATER_PROTECTED";
       count.merge(partition+"_audited",1L,Long::sum);
       if(!changed.isEmpty()){
        count.merge(partition+"_different",1L,Long::sum);count.merge(oldMatch?"different_matching_old_seed":"different_unexplained",1L,Long::sum);perSymbol.merge(stock.getSymbol(),1L,Long::sum);
        for(var f:changed)fieldCount.merge(f,1L,Long::sum);
        drift.write(stock.getSymbol()+","+stock.getId()+","+actual.getId()+","+e.getTradingDate()+","+partition+","+String.join("|",changed)+","+oldMatch+"\n");
       }
      }
     }
     // Each frozen partition is recomputed using ONLY its own causal prefix. Full-history results are audit evidence only.
     for(var end:List.of(DEV,FORWARD,HOLDOUT)){
      var prefix=prices.stream().filter(x->!x.getTradingDate().isAfter(end)).toList();var expected=prefix.size()<28?List.<DailyIndicator>of():calc(stock,prefix);
      if(!prefix.isEmpty()&&prefix.size()<28)count.merge("short_prefix_partition_unavailable",1L,Long::sum);
      for(var e:expected){var full=currentBy.get(e.getTradingDate());for(var f:fields){count.merge("causal_prefix_field_checks",1L,Long::sum);if(!equal(f.get(e),f.get(full),f))throw new IllegalStateException("Future-data leakage");}}
      normalize(expected,fields);
      if(end.equals(DEV)){
       var actual=stored.stream().filter(x->!x.getTradingDate().isAfter(DEV)).toList();
       var calendar=com.sree.swingengine.market.calendar.NseTradingCalendar.loadDefault();
       var dates=new TreeSet<LocalDate>();for(var bar:prefix)dates.add(bar.getTradingDate());
       LocalDate firstGap=null;
       if(!dates.isEmpty())for(var d:calendar.tradingSessionsBetween(LocalDate.of(2023,1,2),DEV))
        if(!d.isBefore(dates.first())&&!d.isAfter(dates.last())&&!dates.contains(d)){firstGap=d;break;}
       var contexts=new com.sree.swingengine.backtest.HistoricalContextBuilder();var risk=new com.sree.swingengine.analysis.risk.RiskAnalyzer();
       boolean anyWarm=false,anyRisk=false,anyClean=false;int n=0;
       for(var d:calendar.tradingSessionsBetween(FrozenResearchDataset.START,DEV)){
        while(n<prefix.size()&&!prefix.get(n).getTradingDate().isAfter(d))n++;
        boolean warm=n>=250&&dates.contains(d), available=false, clean=firstGap==null||d.isBefore(firstGap), eligible=false;
        if(warm){anyWarm=true;count.merge("warm_evaluations",1L,Long::sum);
         try{var context=contexts.build(stock,prefix,actual,d,250);available=risk.analyze(context).getStrength()!=com.sree.swingengine.analysis.risk.RiskStrength.UNAVAILABLE;
          eligible=available&&clean&&Boolean.TRUE.equals(stock.getActive())&&context.getCurrentPrice().getVolume()>0;
         }catch(IllegalArgumentException missing){}
        }
        if(available){anyRisk=true;count.merge("risk_available_evaluations",1L,Long::sum);if(clean)count.merge("gap_free_risk_available_evaluations",1L,Long::sum);}
        if(eligible){anyClean=true;count.merge("eligible_evaluations",1L,Long::sum);}
        eligibility.write(stock.getSymbol()+","+d+","+warm+","+available+","+clean+","+eligible+"\n");
       }
       if(anyWarm)count.merge("warm_symbols",1L,Long::sum);if(anyRisk)count.merge("risk_available_symbols",1L,Long::sum);if(anyClean)count.merge("eligible_symbols",1L,Long::sum);
       FrozenResearchDataset.requireDevelopment(new FrozenResearchDataset.HistoryRow(stock,prefix,actual));write(dev,stock,prefix,actual);
      }else{
       var start=end.equals(FORWARD)?DEV:FORWARD;
       var segmentPrices=prefix.stream().filter(x->x.getTradingDate().isAfter(start)).toList();
       var segmentIndicators=expected.stream().filter(x->x.getTradingDate().isAfter(start)).toList();
       write(end.equals(FORWARD)?forward:holdout,stock,segmentPrices,segmentIndicators);
      }
     }
     if(count.get("symbols")%100==0)System.out.println("PROVENANCE_PROGRESS symbols="+count.get("symbols"));
    }
   }
   db.rollback();String after=fingerprint(db);db.rollback();if(!before.equals(after))throw new IllegalStateException("Database changed during read-only freeze");
  }
  var runtime=new TreeMap<String,String>();
  for(var dir:List.of("src/main/java/com/sree/swingengine/market/indicator","src/main/java/com/sree/swingengine/market/corporate","src/main/java/com/sree/swingengine/analysis","src/main/java/com/sree/swingengine/entity","src/main/java/com/sree/swingengine/backtest/data"))
   try(var walk=Files.walk(Path.of(dir))){for(var f:walk.filter(Files::isRegularFile).sorted().toList())copySource(stage,f,runtime);}
  for(var name:List.of("src/main/java/com/sree/swingengine/backtest/HistoricalContextBuilder.java","src/main/java/com/sree/swingengine/market/calendar/NseTradingCalendar.java","src/main/java/com/sree/swingengine/market/enums/TrendDirection.java","src/main/resources/market-data/nse-equity-sessions-2023-2026.csv","src/main/resources/market-data/verified-corporate-actions.csv","src/main/resources/market-data/discontinuity-classifications-2023.csv","src/main/resources/market-data/discontinuity-classifications-2024-2026.csv"))copySource(stage,Path.of(name),runtime);
  for(var name:List.of("coverage-report.txt","daily-coverage.csv","symbol-coverage.csv","official-source-manifest.json","official-approved-symbols.tsv","official-verification.json","summary.md"))Files.copy(Path.of("docs/historical-2023").resolve(name),stage.resolve(name));
  mapper.writerWithDefaultPrettyPrinter().writeValue(stage.resolve("provenance-counts.json").toFile(),count);
  mapper.writerWithDefaultPrettyPrinter().writeValue(stage.resolve("affected-symbols.json").toFile(),perSymbol);
  mapper.writerWithDefaultPrettyPrinter().writeValue(stage.resolve("affected-fields.json").toFile(),fieldCount);
  var files=new TreeMap<String,String>();try(var walk=Files.walk(stage)){for(var f:walk.filter(Files::isRegularFile).sorted().toList())files.put(stage.relativize(f).toString(),FrozenResearchDataset.sha256(f));}
  var manifest=new TreeMap<String,Object>();manifest.put("dataset_id",FrozenResearchDataset.VERSION);manifest.put("development_start","2024-01-04");manifest.put("development_end","2025-03-27");manifest.put("sessions",307);manifest.put("warm_evaluations",count.get("warm_evaluations"));manifest.put("risk_available_evaluations",count.get("risk_available_evaluations"));manifest.put("gap_free_risk_available_evaluations",count.get("gap_free_risk_available_evaluations"));
  manifest.put("universe","All 501 current stock records frozen, including inactive/short/quarantined symbols; no outcome-based survivorship filtering. Per-session eligibility: >=250 causal prices, aligned complete indicators, active stock, positive session volume, existing Risk availability, no internal canonical gap since 2023-01-02. Current membership is not a historical constituent reconstruction.");
  manifest.put("risk_rules","Unchanged RiskAnalyzer: full-prefix opening gap >=10% or close change >=20% unavailable unless exact-date verified corporate action; 20 post-action sessions, positive post-action ATR; no inferred adjustment. Diagnostic market-move labels do not override RiskAnalyzer.");
  manifest.put("price_provenance","Verbatim official NSE 2023 bars for approved 323 symbols; inherited earlier/2024+ stored histories with recorded source limitations; original provider version metadata unavailable. Exact consumed price bytes are frozen regardless of later corrections.");
  manifest.put("indicator_policy","22 fields, existing calculator source archived and hashed; HALF_UP at entity column scale. Development matches stored rows. Isolated sealed forward/holdout indicators recomputed from same frozen prefix; operational DB untouched. Prefixes shorter than 28 sessions have no recomputed research indicator rows and are unavailable; never pad from future bars. No automatic forward or holdout loader/unlock.");
  manifest.put("protected_partitions",Map.of("NEW_FORWARD","2025-03-28..2025-05-16 SEALED FOR STRATEGY","NEW_HISTORICAL_HOLDOUT","2025-05-19..2025-06-30 SEALED"));
  manifest.put("counts",count);manifest.put("runtime_sources",runtime);manifest.put("snapshot_files",files);
  mapper.writerWithDefaultPrettyPrinter().writeValue(stage.resolve("manifest.json").toFile(),manifest);
  String hash=FrozenResearchDataset.sha256(stage.resolve("manifest.json"));
  if(Files.exists(ROOT)){
   var oldHash=FrozenResearchDataset.sha256(ROOT.resolve("manifest.json"));if(!oldHash.equals(hash))throw new IllegalStateException("Frozen version differs; refused overwrite. Staged audit retained at "+stage);
   FrozenResearchDataset.verify(ROOT,oldHash,Path.of("."));try(var walk=Files.walk(stage)){for(var f:walk.sorted(Comparator.reverseOrder()).toList())Files.delete(f);}System.out.println("RERUN_IDENTICAL=true");
  }else{Files.move(stage,ROOT);FrozenResearchDataset.verify(ROOT,hash,Path.of("."));}
  System.out.println("DATASET="+FrozenResearchDataset.VERSION+" MANIFEST_SHA256="+hash);System.out.println("COUNTS="+count);
 }
 static void copySource(Path stage,Path source,Map<String,String> runtime)throws Exception{var out=stage.resolve("sources").resolve(source);Files.createDirectories(out.getParent());Files.copy(source,out);runtime.put(source.toString(),FrozenResearchDataset.sha256(source));}
}
