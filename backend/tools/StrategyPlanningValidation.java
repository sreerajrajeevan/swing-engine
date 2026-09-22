import com.sree.swingengine.analysis.common.AnalysisContext;
import com.sree.swingengine.analysis.strategy.*;
import com.sree.swingengine.analysis.trend.TrendAnalyzer;
import com.sree.swingengine.analysis.momentum.MomentumAnalyzer;
import com.sree.swingengine.analysis.risk.RiskAnalyzer;
import com.sree.swingengine.entity.*;
import java.sql.*;
import java.nio.file.*;
import java.time.LocalDate;
import java.util.*;

/** Opt-in stored-data audit: read-only JDBC, no Spring startup or market refresh. */
class StrategyPlanningValidation {
    @SuppressWarnings({"unchecked", "rawtypes"})
    static <T> T map(ResultSet r, Class<T> type) throws Exception {
        T row = type.getConstructor().newInstance();
        for (var f : type.getDeclaredFields()) {
            String column = f.getName().replaceAll("([a-z])([A-Z])", "$1_$2").toLowerCase();
            if (f.getName().equals("stock")) continue;
            Object value;
            try { value = r.getObject(column); } catch (SQLException e) { continue; }
            if (value == null) continue;
            if (f.getType() == LocalDate.class) value = r.getObject(column, LocalDate.class);
            if (f.getType().isEnum()) value = Enum.valueOf((Class)f.getType(), value.toString());
            f.setAccessible(true); f.set(row, value);
        }
        return row;
    }
    public static void main(String[] args) throws Exception {
        var p = new Properties();
        try (var r = Files.newBufferedReader(Path.of(args[0]))) { p.load(r); }
        var cp = new Properties();
        cp.setProperty("user", p.getProperty("spring.datasource.username"));
        cp.setProperty("password", p.getProperty("spring.datasource.password"));
        cp.setProperty("connectTimeout", "5");
        try (var db = DriverManager.getConnection(p.getProperty("spring.datasource.url"), cp)) {
            db.setReadOnly(true); db.setAutoCommit(false);
            LocalDate date;
            try (var q = db.prepareStatement("select max(trading_date) from daily_price where trading_date <= ?")) {
                q.setObject(1, LocalDate.parse(args[1]));
                try(var r=q.executeQuery()) { r.next(); date=r.getObject(1,LocalDate.class); }
            }
            var evaluation = LocalDate.parse(args[1]);
            System.out.println("Evaluation cutoff: " + evaluation + "; latest stored session: " + date);
            var counts = new TreeMap<String,Integer>();
            var reasons = new TreeMap<String,Integer>();
            var setups = new ArrayList<String>();
            var planCounts = new TreeMap<String,Integer>();
            int failures=0;
            try (var q=db.createStatement(); var stocks=q.executeQuery("select * from stocks order by symbol")) {
                while(stocks.next()) {
                    var stock=map(stocks,Stock.class);
                    try {
                        var prices=new ArrayList<DailyPrice>(); var indicators=new ArrayList<DailyIndicator>();
                        try(var pq=db.prepareStatement("select * from daily_price where stock_id=? and trading_date<=? order by trading_date")) {
                            pq.setLong(1,stock.getId()); pq.setObject(2,date);
                            try(var rows=pq.executeQuery()) { while(rows.next()) prices.add(map(rows,DailyPrice.class)); }
                        }
                        try(var iq=db.prepareStatement("select * from daily_indicator where stock_id=? and trading_date<=? order by trading_date")) {
                            iq.setLong(1,stock.getId()); iq.setObject(2,date);
                            try(var rows=iq.executeQuery()) { while(rows.next()) indicators.add(map(rows,DailyIndicator.class)); }
                        }
                        var c=AnalysisContext.builder().stock(stock).priceHistory(prices).indicatorHistory(indicators)
                            .currentPrice(prices.isEmpty()?null:prices.getLast()).currentIndicator(indicators.isEmpty()?null:indicators.getLast()).build();
                        var factory = new com.sree.swingengine.analysis.AnalysisContextFactory(null, null) {
                            @Override public AnalysisContext build(Stock stock, LocalDate asOf) { return c; }
                            @Override public LocalDate latestSession(LocalDate asOf) { return date; }
                        };
                        var service = new com.sree.swingengine.analysis.AnalysisService(null, factory,
                            new TrendAnalyzer(), new MomentumAnalyzer(), new com.sree.swingengine.analysis.volume.VolumeAnalyzer(),
                            new RiskAnalyzer(), new com.sree.swingengine.analysis.overall.OverallScoreCalculator(),
                            new StrategyAnalyzer(), new com.sree.swingengine.analysis.planning.TradePlanner());
                        var analysis = service.analyze(stock, evaluation);
                        var s = analysis.getStrategy();
                        String key=s.getStatus()==StrategyAnalysisResult.Status.DETECTED?s.getSetup().name():s.getStatus().name();
                        counts.merge(key,1,Integer::sum);
                        if(s.getStatus()==StrategyAnalysisResult.Status.DETECTED)
                            setups.add(stock.getSymbol()+" "+s.getSetup()+" score="+s.getScore()+" "+s.getScoreBreakdown()+" "+s.getReasons());
                        else reasons.merge(String.join("; ",s.getReasons()),1,Integer::sum);
                        var plan = analysis.getTradePlan();
                        planCounts.merge(plan.getStatus().name(),1,Integer::sum);
                        if(s.getStatus()==StrategyAnalysisResult.Status.DETECTED) System.out.println(stock.getSymbol()+" "+plan);
                    } catch(Exception e) { failures++; System.out.println(stock.getSymbol()+" failure: "+e.getClass().getSimpleName()+" "+e.getMessage()); }
                }
            }
            System.out.println("STRATEGY "+counts+" failures="+failures);
            System.out.println("REASONS "+reasons);
            setups.forEach(System.out::println);
            System.out.println("PLANS "+planCounts);
            db.rollback();
        }
    }
}
