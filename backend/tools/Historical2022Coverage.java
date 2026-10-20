import com.sree.swingengine.backtest.HistoricalContextBuilder;
import com.sree.swingengine.analysis.risk.RiskAnalyzer;
import com.sree.swingengine.analysis.risk.RiskStrength;
import com.sree.swingengine.market.indicator.IndicatorHistoryCalculator;
import com.sree.swingengine.market.calendar.NseTradingCalendar;
import com.sree.swingengine.entity.*;
import java.sql.*;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import java.math.*;
import java.lang.reflect.Field;

/** Price/indicator/quality audit only. No strategy, trade, or protected outcome query. */
class Historical2022Coverage {
 static final LocalDate END=LocalDate.of(2023,12,29), START=LocalDate.of(2023,1,2), CALSTART=LocalDate.of(2022,1,3);
 static final Path ROOT=Path.of("build/reports/historical-2022");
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


 static List<DailyIndicator> calculate(IndicatorHistoryCalculator calc,Stock stock,List<DailyPrice> source) throws Exception {
  if(source.size()<28)return List.of();
  var stdout=System.out;
  try(var quiet=new java.io.PrintStream(java.io.OutputStream.nullOutputStream())){System.setOut(quiet);return calc.calculate(stock,source);}
  finally{System.setOut(stdout);}
 }
 static boolean equal(Object a,Object b,Field f) {
  if(a instanceof BigDecimal n)a=n.setScale(f.getAnnotation(jakarta.persistence.Column.class).scale(),RoundingMode.HALF_UP);
  if(b instanceof BigDecimal n)b=n.setScale(f.getAnnotation(jakarta.persistence.Column.class).scale(),RoundingMode.HALF_UP);
  return a==null?b==null:b!=null&&(a instanceof BigDecimal n?n.compareTo((BigDecimal)b)==0:a.equals(b));
 }
 public static void main(String[] args)throws Exception {
  var prop=new Properties();try(var r=Files.newBufferedReader(Path.of("src/main/resources/application.properties"))){prop.load(r);}
  var calendar=NseTradingCalendar.loadDefault();var sessions=calendar.tradingSessionsBetween(START,END);
  var allSessions=calendar.tradingSessionsBetween(CALSTART,END);
  var calculator=new IndicatorHistoryCalculator();var ctx=new HistoricalContextBuilder();var risk=new RiskAnalyzer();
  var fields=Arrays.stream(DailyIndicator.class.getDeclaredFields()).filter(f->f.getAnnotation(jakarta.persistence.Column.class)!=null&&!f.getName().equals("tradingDate")).toList();
  for(var f:fields)f.setAccessible(true);
  long comparisons=0,mismatches=0,prefixChecks=0,prefixErrors=0,warm=0,usable=0,clean=0,quarantine=0,historyUnavailable=0;
  int symbols=0,warmSymbols=0,usableSymbols=0,cleanSymbols=0,full2022=0,earlyWarm=0,duplicates=0,invalid=0,missingIndicators=0,noncanonical=0;
  var missing=new ArrayList<String>();var symbolRows=new ArrayList<String>();var dayRows=new TreeMap<LocalDate,long[]>();var reasons=new TreeMap<String,Long>();
  LocalDate firstPrice=null,firstIndicator=null;var firstUsable=new TreeMap<String,LocalDate>();
  for(var date:sessions)dayRows.put(date,new long[4]);
  try(var db=DriverManager.getConnection(prop.getProperty("spring.datasource.url"),prop.getProperty("spring.datasource.username"),prop.getProperty("spring.datasource.password"))){
   db.setReadOnly(true);db.setAutoCommit(false);db.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ);
   try(var q=db.createStatement();var r=q.executeQuery("select * from stocks order by symbol")){
    while(r.next()){
     Stock stock=map(r,Stock.class);symbols++;var prices=new ArrayList<DailyPrice>();var indicators=new ArrayList<DailyIndicator>();
     try(var p=db.prepareStatement("select * from daily_price where stock_id=? and trading_date<=? order by trading_date")){p.setLong(1,stock.getId());p.setObject(2,END);try(var x=p.executeQuery()){while(x.next())prices.add(map(x,DailyPrice.class));}}
     try(var p=db.prepareStatement("select * from daily_indicator where stock_id=? and trading_date<=? order by trading_date")){p.setLong(1,stock.getId());p.setObject(2,END);try(var x=p.executeQuery()){while(x.next())indicators.add(map(x,DailyIndicator.class));}}
     var by=new HashMap<LocalDate,DailyIndicator>();for(var i:indicators)if(by.put(i.getTradingDate(),i)!=null)duplicates++;
     var dates=new TreeSet<LocalDate>();for(var p:prices){if(!dates.add(p.getTradingDate()))duplicates++;if(firstPrice==null||p.getTradingDate().isBefore(firstPrice))firstPrice=p.getTradingDate();
      if(p.getTradingDate().compareTo(CALSTART)>=0&&!calendar.isTradingSession(p.getTradingDate()))noncanonical++;
      if(p.getOpen().signum()<=0||p.getLow().signum()<=0||p.getHigh().compareTo(p.getOpen().max(p.getClose()))<0||p.getLow().compareTo(p.getOpen().min(p.getClose()))>0||p.getVolume()<0)invalid++;
     }
     var gaps=new TreeSet<LocalDate>();if(!dates.isEmpty())for(var d:allSessions)if(!d.isBefore(dates.first())&&!d.isAfter(dates.last())&&!dates.contains(d)){gaps.add(d);missing.add(stock.getSymbol()+","+d);}
     long n2022=prices.stream().filter(p->p.getTradingDate().getYear()==2022).count();if(n2022==248)full2022++;
     var expected=calculate(calculator,stock,prices);
     for(var e:expected){var actual=by.get(e.getTradingDate());if(actual==null){missingIndicators++;continue;}
      if(e.getEma200()!=null&&(firstIndicator==null||e.getTradingDate().isBefore(firstIndicator)))firstIndicator=e.getTradingDate();
      for(var f:fields){comparisons++;if(!equal(f.get(actual),f.get(e),f))mismatches++;}
     }
     for(int n:new int[]{250,prices.size()/2,prices.size()-1})if(n>=200&&n<=prices.size()){
      var prefix=calculate(calculator,stock,prices.subList(0,n));
      for(var f:fields){prefixChecks++;if(!equal(f.get(prefix.getLast()),f.get(expected.get(n-1)),f))prefixErrors++;}
     }
     long sw=0,su=0,sc=0,sq=0;int count=0;
     for(var d:sessions){while(count<prices.size()&&!prices.get(count).getTradingDate().isAfter(d))count++;
      if(count<250||!dates.contains(d))continue;
      sw++;warm++;dayRows.get(d)[0]++;
      if(d.equals(START))earlyWarm++;
      try{
       var context=ctx.build(stock,prices,indicators,d,250);var rr=risk.analyze(context);
       if(rr.getStrength()==RiskStrength.UNAVAILABLE){sq++;quarantine++;dayRows.get(d)[3]++;reasons.merge(rr.getReasons().getFirst(),1L,Long::sum);}
       else {su++;usable++;dayRows.get(d)[1]++;firstUsable.putIfAbsent(stock.getSymbol(),d);
        if(gaps.headSet(d,true).isEmpty()){sc++;clean++;dayRows.get(d)[2]++;}
       }
      }catch(IllegalArgumentException ex){historyUnavailable++;}
     }
     if(symbols%50==0)System.out.println("COVERAGE_PROGRESS symbols="+symbols+" mismatches="+mismatches+" warm="+warm);
     if(sw>0)warmSymbols++;if(su>0)usableSymbols++;if(sc>0)cleanSymbols++;
     symbolRows.add(stock.getSymbol()+","+(dates.isEmpty()?"":dates.first())+","+n2022+","+sw+","+su+","+sc+","+sq+","+gaps.size());
    }
   }db.rollback();
  }
  var lines=List.of("WINDOW="+START+".."+END,"SESSIONS="+sessions.size(),"SYMBOLS="+symbols,"EARLIEST_STORED="+firstPrice,"EARLIEST_EMA200="+firstIndicator,
   "FULL_2022_SYMBOLS="+full2022,"WARM_AT_START="+earlyWarm,"WARM_SYMBOLS="+warmSymbols,"RISK_AVAILABLE_SYMBOLS="+usableSymbols,"CLEAN_RISK_AVAILABLE_SYMBOLS="+cleanSymbols,
   "WARM_EVALUATIONS="+warm,"RISK_AVAILABLE_EVALUATIONS="+usable,"CLEAN_RISK_AVAILABLE_EVALUATIONS="+clean,"RISK_UNAVAILABLE_EVALUATIONS="+quarantine,"HISTORY_UNAVAILABLE_AFTER_WARMUP="+historyUnavailable,
   "INTERNAL_GAPS="+missing.size(),"DUPLICATES="+duplicates,"INVALID_OHLCV="+invalid,"NONCANONICAL="+noncanonical,"MISSING_INDICATORS="+missingIndicators,
   "INDICATOR_FIELD_COMPARISONS="+comparisons,"INDICATOR_MISMATCHES="+mismatches,"PREFIX_CHECKS="+prefixChecks,"PREFIX_ERRORS="+prefixErrors);
  Files.write(ROOT.resolve("coverage-report.txt"),lines);lines.forEach(System.out::println);
  Files.write(ROOT.resolve("internal-gaps.csv"),missing);
  symbolRows.addFirst("symbol,first_price,rows2022,warm_evaluations,risk_available,clean_risk_available,risk_unavailable,gaps");Files.write(ROOT.resolve("symbol-coverage.csv"),symbolRows);
  var days=new ArrayList<String>();days.add("date,warm,risk_available,clean_risk_available,risk_unavailable");for(var e:dayRows.entrySet())days.add(e.getKey()+","+e.getValue()[0]+","+e.getValue()[1]+","+e.getValue()[2]+","+e.getValue()[3]);Files.write(ROOT.resolve("daily-coverage.csv"),days);
  Files.write(ROOT.resolve("risk-reasons.txt"),reasons.entrySet().stream().map(Object::toString).toList());
  if(mismatches>0||prefixErrors>0||duplicates>0||missingIndicators>0)throw new IllegalStateException("Causal indicator or uniqueness audit failed");
 }
}
