import com.sree.swingengine.SwingEngineApplication;
import com.sree.swingengine.market.client.angel.AngelOneClient;
import com.sree.swingengine.market.client.angel.dto.AngelHistoricalCandleResponse;
import com.sree.swingengine.market.integrity.HistoricalPriceBackfillService;
import com.sree.swingengine.market.integrity.HistoricalIndicatorRebuildService;
import com.sree.swingengine.repository.StockRepository;
import com.sree.swingengine.entity.Stock;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import javax.sql.DataSource;
import java.nio.file.*;
import java.sql.*;
import java.time.*;
import java.util.*;
import java.security.MessageDigest;

/** Explicit 2023 staging/import. No strategy analysis, paper service, or protected-period rebuild. */
class Historical2023Extension {
 static final LocalDate FROM=LocalDate.of(2023,1,2), TO=LocalDate.of(2023,12,29), END=LocalDate.of(2025,3,27);
 static final Path ROOT=Path.of("build/reports/historical-2023"), CACHE=ROOT.resolve("provider");
 public static void main(String[] args)throws Exception {
  if(args.length!=1||!List.of("probe","collect","import","rebuild","fingerprint").contains(args[0]))throw new IllegalArgumentException("probe|collect|import|rebuild|fingerprint required");
  Files.createDirectories(CACHE);
  try(var c=new SpringApplicationBuilder(SwingEngineApplication.class).web(WebApplicationType.NONE).run(
    "--application.mode=NONE","--paper.trading.enabled=false","--paper.trading.schedule-enabled=false",
    "--spring.jpa.hibernate.ddl-auto=validate","--spring.jpa.show-sql=false",
    "--logging.level.org.hibernate.SQL=WARN","--logging.level.org.hibernate.orm.jdbc.bind=WARN")) {
   var mapper=c.getBean(ObjectMapper.class);var universe=c.getBean(StockRepository.class).findAll().stream().sorted(Comparator.comparing(Stock::getSymbol)).toList();
   var client=c.getBean(AngelOneClient.class);
   try(var db=c.getBean(DataSource.class).getConnection()) {
    String before=fingerprint(db);Files.writeString(ROOT.resolve(args[0]+"-protected-before.txt"),before);
    switch(args[0]) {
     case "fingerprint" -> System.out.println(before);
     case "probe" -> {
      for(var symbol:List.of("RELIANCE","TCS","SBIN","HDFCBANK","PFOCUS","ABDL")) {
       var s=universe.stream().filter(x->x.getSymbol().equals(symbol)).findFirst().orElseThrow();
       for(int year:symbol.equals("RELIANCE")||symbol.equals("SBIN")?new int[]{2022,2023}:new int[]{2023}) {
        var response=fetch(client,mapper,s,year);print("PROBE",s,response);Thread.sleep(1000);
       }
      }
     }
     case "collect" -> {
      exportSeams(db);
      mapper.writeValue(ROOT.resolve("universe.json").toFile(),universe.stream().map(Stock::getSymbol).toList());
      int n=0,failures=0;
      for(var s:universe) {
       try{var r=fetch(client,mapper,s,2023);print("COLLECT "+(++n)+"/"+universe.size(),s,r);}
       catch(Exception e){failures++;System.out.println("COLLECT_FAILED "+s.getSymbol()+" "+e.getClass().getSimpleName());}
       Thread.sleep(1000);
      }
      System.out.println("COLLECT_SUMMARY requested="+universe.size()+" failures="+failures);
     }
     case "import" -> {
      var accepted=new HashMap<String,String>();
      for(String line:Files.readAllLines(ROOT.resolve("official-approved-symbols.tsv"))) {
       var parts=line.split("\t");if(parts.length!=2)throw new IllegalStateException("Invalid approval manifest");accepted.put(parts[0],parts[1]);
      }
      var service=c.getBean(HistoricalPriceBackfillService.class);int added=0,existing=0,failed=0,done=0;
      for(var s:universe) {
       if(!accepted.containsKey(s.getSymbol()))continue;
       Path file=ROOT.resolve("verified").resolve(s.getSymbol()+"-2023.json");
       if(!sha(file).equals(accepted.get(s.getSymbol())))throw new IllegalStateException("Archived response changed: "+s.getSymbol());
       try {
        var r=service.importResponse(s,FROM,TO,mapper.readValue(file.toFile(),AngelHistoricalCandleResponse.class));
        added+=r.rowsAdded();existing+=r.existingRows();done++;
        System.out.println("IMPORT "+r);
       }catch(Exception e){failed++;System.out.println("IMPORT_FAILED "+s.getSymbol()+" "+e.getMessage());}
      }
      System.out.println("IMPORT_SUMMARY symbols="+done+" added="+added+" existing="+existing+" failed="+failed);
      if(failed>0)throw new IllegalStateException("Import failures require review");
     }
     case "rebuild" -> {
      var service=c.getBean(HistoricalIndicatorRebuildService.class);
      var first=service.rebuild(FROM,TO,END);System.out.println("REBUILD_SUMMARY "+first);
      var second=service.rebuild(FROM,TO,END);System.out.println("REBUILD_IDEMPOTENCY "+second);
      if(first.failed()!=0||second.failed()!=0||second.rowsInserted()!=0||second.rowsUpdated()!=0)throw new IllegalStateException("Rebuild not clean/idempotent");
     }
    }
    String after=fingerprint(db);Files.writeString(ROOT.resolve(args[0]+"-protected-after.txt"),after);
    if(!before.equals(after))throw new IllegalStateException("Protected data changed");
    System.out.println("PROTECTED_UNCHANGED=true");
   }
  }
 }
 static AngelHistoricalCandleResponse fetch(AngelOneClient client,ObjectMapper mapper,Stock s,int year)throws Exception {
  var path=CACHE.resolve(s.getSymbol()+"-"+year+".json");
  if(Files.exists(path))return mapper.readValue(path.toFile(),AngelHistoricalCandleResponse.class);
  var response=client.downloadHistoricalCandles(s.getSymbolToken(),LocalDate.of(year,1,1),LocalDate.of(year,12,31));
  if(response==null||!response.isStatus())throw new IllegalStateException("Provider request failed");
  mapper.writeValue(path.toFile(),response);return response;
 }
 static void print(String phase,Stock s,AngelHistoricalCandleResponse r){
  var rows=r.getData();System.out.println(phase+" "+s.getSymbol()+" rows="+(rows==null?0:rows.size())+" first="+(rows==null||rows.isEmpty()?"NONE":rows.getFirst().getFirst())+" last="+(rows==null||rows.isEmpty()?"NONE":rows.getLast().getFirst()));
 }
 static String sha(Path p)throws Exception{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(p)));}
 static String fingerprint(Connection db)throws Exception {
  var out=new StringBuilder();
  for(String table:List.of("paper_journal","paper_signal","paper_trade","daily_price","daily_indicator")){
   String filter=table.startsWith("daily_")?" where trading_date >= date '2025-03-28'":"";
   try(var q=db.createStatement();var r=q.executeQuery("select count(*),md5(coalesce(string_agg(h,',' order by h),'')) from (select md5(row_to_json(t)::text) h from "+table+" t"+filter+") x")) {
    r.next();out.append(table+"|"+r.getLong(1)+"|"+r.getString(2)+"\n");
   }
  }return out.toString();
 }
 static void exportSeams(Connection db)throws Exception {
  try(var w=Files.newBufferedWriter(ROOT.resolve("stored-seams.csv"));var q=db.createStatement();var r=q.executeQuery(
    "select s.symbol,p.trading_date,p.open,p.high,p.low,p.close,p.volume from daily_price p join stocks s on s.id=p.stock_id where p.trading_date between date '2023-01-01' and date '2024-01-02' order by s.symbol,p.trading_date")){
   w.write("symbol,date,open,high,low,close,volume\n");while(r.next()){for(int i=1;i<=7;i++){if(i>1)w.write(",");w.write(r.getString(i));}w.newLine();}
  }
 }
}
