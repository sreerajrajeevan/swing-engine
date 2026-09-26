import com.sree.swingengine.analysis.*;
import com.sree.swingengine.analysis.trend.TrendAnalyzer;
import com.sree.swingengine.analysis.momentum.MomentumAnalyzer;
import com.sree.swingengine.analysis.volume.VolumeAnalyzer;
import com.sree.swingengine.analysis.risk.RiskAnalyzer;
import com.sree.swingengine.analysis.overall.OverallScoreCalculator;
import com.sree.swingengine.analysis.strategy.StrategyAnalyzer;
import com.sree.swingengine.analysis.planning.TradePlanner;
import com.sree.swingengine.backtest.*;
import com.sree.swingengine.entity.*;
import java.math.BigDecimal;
import java.math.RoundingMode;
import com.sree.swingengine.market.indicator.calculator.*;
import java.sql.*;
import java.nio.file.*;
import java.time.LocalDate;
import java.util.*;

/** Bounded read-only stored-data replay. Never starts Spring or refreshes prices. */
class HistoricalDataAudit {
    @SuppressWarnings({"unchecked", "rawtypes"})
    static <T> T map(ResultSet r, Class<T> type) throws Exception {
        T row = type.getConstructor().newInstance();
        for (var f : type.getDeclaredFields()) {
            String column = f.getName().replaceAll("([a-z])([A-Z])", "$1_$2").toLowerCase();
            if (f.getName().equals("stock")) continue;
            var annotation = f.getAnnotation(jakarta.persistence.Column.class);
            if (annotation != null && !annotation.name().isEmpty()) column = annotation.name();
            Object value;
            try { value = r.getObject(column); }
            catch (SQLException e) {
                // Hibernate's naming of a terminal capital (stochasticK) can be stochastick.
                column = f.getName().toLowerCase(java.util.Locale.ROOT);
                try { value = r.getObject(column); }
                catch (SQLException absent) { throw new IllegalStateException("Unmapped persisted field: " + f.getName(), absent); }
            }
            if (value == null) continue;
            if (f.getType() == LocalDate.class) value = r.getObject(column, LocalDate.class);
            if (f.getType().isEnum()) value = Enum.valueOf((Class)f.getType(), value.toString());
            f.setAccessible(true); f.set(row, value);
        }
        return row;
    }
    static void query(Connection db, String label, String sql) throws Exception {
        try(var q=db.createStatement()) { q.setQueryTimeout(120); try(var r=q.executeQuery(sql)) {
            while(r.next()) { var values=new ArrayList<String>(); for(int i=1;i<=r.getMetaData().getColumnCount();i++)
                values.add(r.getMetaData().getColumnLabel(i)+"="+r.getString(i));
                System.out.println(label+" "+String.join(" ",values)); }
        }}
    }
    public static void main(String[] args) throws Exception {
        var props=new Properties(); try(var r=Files.newBufferedReader(Path.of(args[0]))) {props.load(r);}
        try(var db=DriverManager.getConnection(props.getProperty("spring.datasource.url"),props.getProperty("spring.datasource.username"),props.getProperty("spring.datasource.password"))) {
            db.setReadOnly(true); db.setAutoCommit(false); db.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ);
            query(db,"COVERAGE","select count(*) stocks, count(*) filter(where not active) inactive from stocks");
            for(var table:List.of("daily_price","daily_indicator")) {
                query(db,table,"select count(*) rows,min(trading_date),max(trading_date),count(distinct stock_id) symbols,count(distinct trading_date) sessions from "+table);
                query(db,table+"_DUPLICATES","select count(*) groups,coalesce(sum(n-1),0) extra_rows from (select count(*) n from "+table+" group by stock_id,trading_date having count(*)>1) x");
            }
            query(db,"PRICE_QUALITY","select count(*) filter(where open<=0 or high<=0 or low<=0 or close<=0) nonpositive,count(*) filter(where high<greatest(open,close) or low>least(open,close) or high<low) invalid_ohlc,count(*) filter(where volume=0) zero_volume,count(*) filter(where volume<0) negative_volume,count(*) filter(where open is null or high is null or low is null or close is null or volume is null or trading_date is null) null_values from daily_price");
            query(db,"HISTORY_LENGTH","select min(n),percentile_disc(0.5) within group(order by n) median,max(n),count(*) filter(where n<250) below250 from (select stock_id,count(*) n from daily_price group by stock_id) x");
            query(db,"SHORT_OR_STALE","select s.symbol,count(p.id) n,min(p.trading_date),max(p.trading_date) from stocks s left join daily_price p on p.stock_id=s.id group by s.id having count(p.id)<250 or max(p.trading_date)<(select max(trading_date) from daily_price) order by n,s.symbol");
            query(db,"MONTHLY_COVERAGE","select date_trunc('month',trading_date)::date month_start,count(*) bars,count(distinct stock_id) symbols,count(distinct trading_date) sessions from daily_price group by 1 order by 1");
            query(db,"WEEKEND","select trading_date,count(*) bars from daily_price where extract(isodow from trading_date)>5 group by 1 order by 1");
            query(db,"LONG_HOLES","select count(*) gaps_over_7_days,max(trading_date-prev) maximum_days from (select trading_date,lag(trading_date) over(partition by stock_id order by trading_date) prev from daily_price) x where trading_date-prev>7");
            query(db,"INDICATOR_ORPHANS","select count(*) from daily_indicator i left join daily_price p using(stock_id,trading_date) where p.id is null");
            query(db,"PRICE_WITHOUT_INDICATOR","select count(*) from daily_price p left join daily_indicator i using(stock_id,trading_date) where i.id is null");
            query(db,"INVALID_EXAMPLE","select s.symbol,p.trading_date,p.open,p.high,p.low,p.close from daily_price p join stocks s on s.id=p.stock_id where high<greatest(open,close) or low>least(open,close) or high<low");
            query(db,"MISSING_INTERNAL_SESSIONS","select count(*) from (select stock_id,min(trading_date) lo,max(trading_date) hi from daily_price group by stock_id) h cross join (select distinct trading_date from daily_price) c left join daily_price p on p.stock_id=h.stock_id and p.trading_date=c.trading_date where c.trading_date between h.lo and h.hi and p.id is null");
            query(db,"HOLE_EXAMPLES","select s.symbol,x.prev,x.trading_date,x.trading_date-x.prev days from (select stock_id,trading_date,lag(trading_date) over(partition by stock_id order by trading_date) prev from daily_price) x join stocks s on s.id=x.stock_id where x.trading_date-x.prev>7 order by days desc limit 12");
            query(db,"ADJUSTMENT_SAMPLE","select s.symbol,p.trading_date,p.open,p.close from daily_price p join stocks s on s.id=p.stock_id where s.symbol='HDFCBANK' and p.trading_date between '2025-08-25' and '2025-08-28' order by trading_date");
            query(db,"AUTHORITATIVE_REPAIR_CANDIDATES","select s.symbol,p.trading_date,p.open,p.high,p.low,p.close,p.volume from daily_price p join stocks s on s.id=p.stock_id where (s.symbol='HEG' and p.trading_date='2026-08-05') or (s.symbol='NUVAMA' and p.trading_date='2025-10-16') order by s.symbol,p.trading_date");
            query(db,"FLAT_BARS","select s.symbol,count(*) flat_bars,min(p.trading_date),max(p.trading_date) from daily_price p join stocks s on s.id=p.stock_id where high=low group by s.symbol order by s.symbol");
            if (args.length == 1) auditIndicators(db);
            db.rollback();
        }
    }
    static Map<String,List<?>> recompute(List<DailyPrice> p) {
        var c=p.stream().map(DailyPrice::getClose).toList(); var out=new TreeMap<String,List<?>>();
        var ema=new EmaCalculator(); var tr=new TrueRangeCalculator();
        var atr=new AtrCalculator(tr,new WilderSmoothingCalculator());
        out.put("ema20",ema.calculate(c,20));out.put("ema50",ema.calculate(c,50));out.put("ema200",ema.calculate(c,200));
        var rsi=new RsiCalculator().calculate(c,14);out.put("rsi14",rsi);
        var macd=new MacdCalculator(ema).calculate(c);out.put("macd",macd.getMacd());out.put("macdSignal",macd.getSignal());out.put("macdHistogram",macd.getHistogram());
        var adx=new AdxCalculator(tr).calculate(p,14);out.put("adx",adx.getAdx());out.put("plusDi",adx.getPlusDi());out.put("minusDi",adx.getMinusDi());
        out.put("atr14",atr.calculate(p,14));
        var bb=new BollingerBandsCalculator(new RollingStatisticsCalculator()).calculate(c,20);out.put("bbUpper",bb.getUpperBand());out.put("bbMiddle",bb.getMiddleBand());out.put("bbLower",bb.getLowerBand());
        var stoch=new StochasticRsiCalculator(new RollingStatisticsCalculator()).calculate(rsi,14,14,3,3);out.put("stochasticK",stoch.getK());out.put("stochasticD",stoch.getD());
        // Suppress the existing calculator's verbose diagnostics in this single-threaded audit only.
        var stdout=System.out;
        try(var quiet=new java.io.PrintStream(java.io.OutputStream.nullOutputStream())) {
            System.setOut(quiet);var st=new SupertrendCalculator(atr).calculate(p,14,BigDecimal.valueOf(3));
            out.put("supertrend",st.getSupertrend());out.put("supertrendDirection",st.getDirection());
        } finally {System.setOut(stdout);}
        out.put("obv",new ObvCalculator().calculate(p));out.put("mfi",new MfiCalculator().calculate(p,14));
        var volume=new VolumeSmaCalculator().calculate(p,20);out.put("volumeSma20",volume);out.put("relativeVolume",new RelativeVolumeCalculator().calculate(p,volume));
        return out;
    }
    static void auditIndicators(Connection db) throws Exception {
        var counts=new TreeMap<String,Long>(); var mismatches=new TreeMap<String,Long>(); var examples=new ArrayList<String>();
        int events=0,eventSymbols=0,oldEvents=0,prefixChecks=0,prefixErrors=0;var eventExamples=new ArrayList<String>();
        try(var q=db.createStatement();var stocks=q.executeQuery("select * from stocks order by symbol")) {
            while(stocks.next()) {
                var stock=map(stocks,Stock.class);var p=new ArrayList<DailyPrice>();var indicators=new HashMap<LocalDate,DailyIndicator>();
                try(var a=db.prepareStatement("select * from daily_price where stock_id=? order by trading_date")) {
                    a.setLong(1,stock.getId());try(var r=a.executeQuery()){while(r.next())p.add(map(r,DailyPrice.class));}}
                try(var a=db.prepareStatement("select * from daily_indicator where stock_id=? order by trading_date")) {
                    a.setLong(1,stock.getId());try(var r=a.executeQuery()){while(r.next()){var i=map(r,DailyIndicator.class);indicators.put(i.getTradingDate(),i);}}}
                boolean event=false;
                for(int k=1;k<p.size();k++) {
                    var prev=p.get(k-1).getClose();var bar=p.get(k);
                    var gap=bar.getOpen().subtract(prev).divide(prev,8,RoundingMode.HALF_UP);
                    var change=bar.getClose().subtract(prev).divide(prev,8,RoundingMode.HALF_UP);
                    if(bar.getOpen().subtract(prev).abs().compareTo(prev.multiply(new BigDecimal(".10")))>=0 || bar.getClose().subtract(prev).abs().compareTo(prev.multiply(new BigDecimal(".20")))>=0) {
                        events++;event=true;if(k<p.size()-21)oldEvents++;
                        eventExamples.add(stock.getSymbol()+","+bar.getTradingDate()+","+prev+","+bar.getOpen()+","+bar.getClose()+","+gap+","+change);
                    }
                }
                if(event)eventSymbols++;
                if(p.size()<28)continue;
                var calc=recompute(p);
                for(int k=0;k<p.size();k++) {
                    var row=indicators.get(p.get(k).getTradingDate());if(row==null)continue;
                    for(var entry:calc.entrySet()) {
                        var f=DailyIndicator.class.getDeclaredField(entry.getKey());f.setAccessible(true);var actual=f.get(row);var expected=entry.getValue().get(k);
                        counts.merge(entry.getKey(),1L,Long::sum);
                        if(expected instanceof BigDecimal b)expected=b.setScale(f.getAnnotation(jakarta.persistence.Column.class).scale(),RoundingMode.HALF_UP);
                        boolean equal=actual==null?expected==null:expected!=null && (actual instanceof BigDecimal b? b.compareTo((BigDecimal)expected)==0:actual.toString().equals(expected.toString()));
                        if(!equal){mismatches.merge(entry.getKey(),1L,Long::sum);if(examples.size()<15)examples.add(stock.getSymbol()+" "+p.get(k).getTradingDate()+" "+entry.getKey()+" stored="+actual+" causal="+expected);}
                    }
                }
                // Three fixed prefix endpoints per symbol, independent of performance.
                for(int n:new int[]{Math.min(250,p.size()),p.size()/2,p.size()-1}) {
                    if(n<28)continue;var prefix=recompute(p.subList(0,n));
                    for(var key:calc.keySet()){prefixChecks++;if(!Objects.equals(prefix.get(key).get(n-1),calc.get(key).get(n-1)))prefixErrors++;}
                }
            }
        }
        System.out.println("INDICATOR_COMPARISONS "+counts);System.out.println("INDICATOR_MISMATCHES "+mismatches);System.out.println("INDICATOR_EXAMPLES "+examples);
        System.out.println("PREFIX_CHECKS "+prefixChecks+" ERRORS "+prefixErrors);
        System.out.println("DISCONTINUITIES events="+events+" symbols="+eventSymbols+" older_than_20="+oldEvents);
        var reportDir=Path.of("build/reports/historical-validation");Files.createDirectories(reportDir);
        Files.write(reportDir.resolve("discontinuities.csv"),eventExamples);
        System.out.println("DISCONTINUITY_EXAMPLES "+eventExamples.stream().limit(20).toList());
        if(!mismatches.isEmpty() || prefixErrors>0)throw new IllegalStateException("Indicator provenance requires investigation before validation");
    }

}
