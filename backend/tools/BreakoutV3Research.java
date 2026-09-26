import com.sree.swingengine.analysis.*;
import com.sree.swingengine.analysis.momentum.MomentumAnalyzer;
import com.sree.swingengine.analysis.overall.OverallScoreCalculator;
import com.sree.swingengine.analysis.planning.TradePlanner;
import com.sree.swingengine.analysis.risk.RiskAnalyzer;
import com.sree.swingengine.analysis.strategy.StrategyAnalyzer;
import com.sree.swingengine.analysis.trend.TrendAnalyzer;
import com.sree.swingengine.analysis.volume.VolumeAnalyzer;
import com.sree.swingengine.backtest.*;
import com.sree.swingengine.backtest.redesign.*;
import com.sree.swingengine.entity.*;

import java.io.*;
import java.math.*;
import java.nio.file.*;
import java.sql.*;
import java.time.LocalDate;
import java.util.*;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/** Read-only V3 experiment. Only DEVELOPMENT and a separately claimed one-shot FORWARD-2 exist. */
class BreakoutV3Research {
    record StockRun(BacktestEngine.History history,List<BacktestTrade> baseline,FrozenBreakoutV3.Run v3) {}
    record Mechanics(int completed,int failedHoldFirst3,int definitelyNeverHalfR,
                     int entryDayStops,int entryDayStopAndHalfR,int entryDayStopAndTarget) {}

    @SuppressWarnings({"unchecked","rawtypes"})
    static <T> T map(ResultSet r,Class<T> type)throws Exception{
        T row=type.getConstructor().newInstance();
        for(var f:type.getDeclaredFields()){
            if(f.getName().equals("stock"))continue;
            String column=f.getName().replaceAll("([a-z])([A-Z])","$1_$2").toLowerCase();
            var annotation=f.getAnnotation(jakarta.persistence.Column.class);
            if(annotation!=null&&!annotation.name().isEmpty())column=annotation.name();
            Object value;try{value=r.getObject(column);}catch(SQLException e){column=f.getName().toLowerCase(Locale.ROOT);value=r.getObject(column);}
            if(value==null)continue;if(f.getType()==LocalDate.class)value=r.getObject(column,LocalDate.class);
            if(f.getType().isEnum())value=Enum.valueOf((Class)f.getType(),value.toString());
            f.setAccessible(true);f.set(row,value);
        }return row;
    }

    public static void main(String[] args)throws Exception{
        if(args.length!=2)throw new IllegalArgumentException("Properties path and development|forward2 required; no date overrides");
        var reportRoot=Path.of("build/reports/breakout-v3");Files.createDirectories(reportRoot);
        TrainV2Protocol.Window window;Path output;
        if(args[1].equals("development")){
            window=BreakoutV3Protocol.authorizeDevelopment();output=reportRoot.resolve("development");
        }else if(args[1].equals("forward2")){
            window=BreakoutV3Protocol.authorizeForward2(FrozenBreakoutV3.SPEC,
                    reportRoot.resolve("development/report.txt"),
                    Path.of("docs/experiments/breakout-v3/forward-2-run.claim"));
            output=reportRoot.resolve("forward-2");
        }else throw new IllegalArgumentException("Only development|forward2 allowed; FORWARD-1 and external partitions are inaccessible");
        Files.createDirectories(output);
        var runs=run(args[0],window);write(output,window,runs,args[1].equals("forward2"));
    }

    static List<StockRun> run(String propertiesPath,TrainV2Protocol.Window window)throws Exception{
        var properties=new Properties();try(var reader=Files.newBufferedReader(Path.of(propertiesPath))){properties.load(reader);}
        var pipeline=new AnalysisService(null,null,new TrendAnalyzer(),new MomentumAnalyzer(),new VolumeAnalyzer(),new RiskAnalyzer(),
                new OverallScoreCalculator(),new StrategyAnalyzer(),new TradePlanner());
        var engine=new BacktestEngine(new HistoricalContextBuilder(),pipeline,new TradeSimulator(),null,null);
        var out=new ArrayList<StockRun>();
        try(var db=DriverManager.getConnection(properties.getProperty("spring.datasource.url"),properties.getProperty("spring.datasource.username"),properties.getProperty("spring.datasource.password"))){
            db.setReadOnly(true);db.setAutoCommit(false);db.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ);
            try(var q=db.createStatement();var stockRows=q.executeQuery("select * from stocks order by symbol")){
                while(stockRows.next()){
                    var stock=map(stockRows,Stock.class);var prices=new ArrayList<DailyPrice>();var indicators=new ArrayList<DailyIndicator>();
                    try(var p=db.prepareStatement("select * from daily_price where stock_id=? and trading_date<=? order by trading_date")){
                        p.setLong(1,stock.getId());p.setObject(2,window.end());try(var r=p.executeQuery()){while(r.next())prices.add(map(r,DailyPrice.class));}}
                    try(var p=db.prepareStatement("select * from daily_indicator where stock_id=? and trading_date<=? order by trading_date")){
                        p.setLong(1,stock.getId());p.setObject(2,window.end());try(var r=p.executeQuery()){while(r.next())indicators.add(map(r,DailyIndicator.class));}}
                    var history=new BacktestEngine.History(stock,prices,indicators);BreakoutV3Protocol.requireBoundedHistory(window,history);
                    var baselineResult=engine.run(List.of(history),window.sessions(),window.config());
                    var baseline=baselineResult.trades().stream().filter(t->t.plan().getSetup().name().equals("BREAKOUT")).toList();
                    out.add(new StockRun(history,baseline,FrozenBreakoutV3.run(history,window.sessions(),window.config(),baseline)));
                }
            }db.rollback();
        }
        return List.copyOf(out);
    }

    static void write(Path output,TrainV2Protocol.Window window,List<StockRun> runs,boolean forward)throws Exception{
        var baseline=runs.stream().flatMap(r->r.baseline().stream()).toList();
        var candidate=runs.stream().flatMap(r->r.v3().trades().stream()).toList();
        var bm=mechanics(baseline,runs,window.sessions());var cm=mechanics(candidate,runs,window.sessions());
        int signals=runs.stream().mapToInt(r->r.v3().signals().size()).sum();
        int confirmations=runs.stream().mapToInt(r->r.v3().confirmations()).sum();
        int confirmationRejected=runs.stream().mapToInt(r->r.v3().confirmationRejected()).sum();
        int entryRejected=runs.stream().mapToInt(r->r.v3().entryRejected()).sum();
        int expired=runs.stream().mapToInt(r->r.v3().foldEndExpired()).sum();
        var b=BacktestMetrics.calculate(baseline);var c=BacktestMetrics.calculate(candidate);
        var failures=forward?gateFailures(baseline,candidate,bm,cm):List.<String>of();
        var verdict=!forward?"DEVELOPMENT_ONLY":failures.isEmpty()?"PROMISING_FOR_NEXT_STAGE"
                :positiveEconomics(c)?"INCONCLUSIVE":"REJECTED";
        try(var w=Files.newBufferedWriter(output.resolve("report.txt"))){
            line(w,"SPEC",FrozenBreakoutV3.SPEC);line(w,"WINDOW",window.start()+".."+window.end());line(w,"SESSIONS",window.sessions().size());
            line(w,"STOCKS",runs.size());line(w,"BASELINE",metricLine(b,baseline));
            line(w,"BASELINE_MECHANICS",mechanicLine(bm));
            line(w,"V3_FLOW","signals="+signals+" confirmations="+confirmations+" confirmation_rejected="+confirmationRejected
                    +" entry_rejected="+entryRejected+" fold_end_expired="+expired);
            line(w,"V3",metricLine(c,candidate));line(w,"V3_MECHANICS",mechanicLine(cm));
            line(w,"VERDICT",verdict);line(w,"GATE_FAILURES",failures.toString());
            line(w,"LOCKS","FORWARD_1=NOT_QUERIED EXTERNAL_VALIDATION=NOT_QUERIED HOLDOUT=NOT_QUERIED");
        }
        writeTrades(output.resolve("baseline-trades.csv"),baseline,runs,window.sessions());
        writeTrades(output.resolve("v3-trades.csv"),candidate,runs,window.sessions());
        System.out.println(args(window,signals,confirmations,confirmationRejected,entryRejected,expired,b,c,bm,cm,verdict,failures));
        if(forward)Files.writeString(Path.of("docs/experiments/breakout-v3/forward-2-decision.txt"),
                FrozenBreakoutV3.SPEC+"\nCLASSIFICATION="+verdict+"\nFAILURES="+failures+"\n",StandardOpenOption.CREATE_NEW);
    }

    static String args(TrainV2Protocol.Window w,int signals,int confirmations,int cr,int er,int expired,
                       BacktestMetrics b,BacktestMetrics c,Mechanics bm,Mechanics cm,String verdict,List<String> failures){
        return "V3 "+w.start()+".."+w.end()+" signals="+signals+" confirmations="+confirmations+" confirmationRejected="+cr
                +" entryRejected="+er+" expired="+expired+"\nBASELINE "+b+"\nBASELINE_MECHANICS "+mechanicLine(bm)
                +"\nCANDIDATE "+c+"\nCANDIDATE_MECHANICS "+mechanicLine(cm)+"\nVERDICT="+verdict+" "+failures;
    }

    static String metricLine(BacktestMetrics m,List<BacktestTrade> trades){
        long signalSymbols=trades.stream().map(t->t.plan().getSymbol()).distinct().count();
        long completedSymbols=trades.stream().filter(BacktestTrade::completed).map(t->t.plan().getSymbol()).distinct().count();
        return m+" distinct_signal_symbols="+signalSymbols+" distinct_completed_symbols="+completedSymbols;
    }
    static String mechanicLine(Mechanics m){
        return m+" failed_hold_rate="+rate(m.failedHoldFirst3(),m.completed())
                +" definitely_never_half_r_rate="+rate(m.definitelyNeverHalfR(),m.completed());
    }
    static BigDecimal rate(int n,int d){return d==0?null:BigDecimal.valueOf(n).divide(BigDecimal.valueOf(d),MathContext.DECIMAL128);}
    static void line(BufferedWriter w,String key,Object value)throws IOException{w.write(key+"="+value);w.newLine();}

    static Mechanics mechanics(List<BacktestTrade> trades,List<StockRun> runs,List<LocalDate> sessions){
        var histories=runs.stream().collect(Collectors.toMap(r->r.history().stock().getSymbol(),StockRun::history));
        int completed=0,failed=0,never=0,entryStops=0,entryStopHalf=0,entryStopTarget=0;
        for(var t:trades){if(!t.completed())continue;completed++;var h=histories.get(t.plan().getSymbol());
            var byDate=h.prices().stream().collect(Collectors.toMap(DailyPrice::getTradingDate,p->p,(a,b)->a));
            int entryIndex=sessions.indexOf(t.entryDate());var first3=new ArrayList<DailyPrice>();
            for(int k=entryIndex;k>=0&&k<sessions.size()&&k<entryIndex+3;k++){var p=byDate.get(sessions.get(k));if(p!=null)first3.add(p);}
            BigDecimal foundResistance=t.plan().getCalculationBreakdown().get("Frozen structural resistance");
            if(foundResistance==null)foundResistance=t.plan().getCalculationBreakdown().get("Prior 20-session resistance");
            final BigDecimal resistance=foundResistance;
            if(resistance!=null&&first3.stream().anyMatch(p->p.getClose().compareTo(resistance)<0))failed++;
            var holding=byDate.values().stream().filter(p->!p.getTradingDate().isBefore(t.entryDate())&&!p.getTradingDate().isAfter(t.exitDate())).toList();
            var half=t.rawEntryPrice().add(t.initialRiskPerShare().multiply(new BigDecimal("0.5")));
            if(holding.stream().noneMatch(p->p.getHigh().compareTo(half)>=0))never++;
            if(t.entryDate().equals(t.exitDate())&&t.exitReason()==BacktestTrade.ExitReason.STOP){entryStops++;
                var p=byDate.get(t.entryDate());if(p.getHigh().compareTo(half)>=0)entryStopHalf++;
                if(p.getHigh().compareTo(t.plan().getTarget1())>=0)entryStopTarget++;}
        }
        return new Mechanics(completed,failed,never,entryStops,entryStopHalf,entryStopTarget);
    }

    static List<String> gateFailures(List<BacktestTrade> baseline,List<BacktestTrade> candidate,Mechanics bm,Mechanics cm){
        var b=BacktestMetrics.calculate(baseline);var c=BacktestMetrics.calculate(candidate);var failures=new ArrayList<String>();
        var closed=candidate.stream().filter(BacktestTrade::completed).toList();
        if(c.completedTrades()<20)failures.add("fewer than 20 completed trades");
        if(closed.stream().map(t->t.plan().getSymbol()).distinct().count()<15)failures.add("fewer than 15 completed symbols");
        if(c.completedTrades()<.20*b.completedTrades())failures.add("retains less than 20% of Baseline completed trades");
        if(c.expectancyR()==null||b.expectancyR()==null||c.expectancyR().signum()<=0||c.expectancyR().compareTo(b.expectancyR())<=0)failures.add("expectancy gate");
        if(c.profitFactor()==null||b.profitFactor()==null||c.profitFactor().compareTo(new BigDecimal("1.10"))<0||c.profitFactor().compareTo(b.profitFactor())<=0)failures.add("profit factor gate");
        if(c.averageLosingR()==null||b.averageLosingR()==null||c.averageLosingR().abs().compareTo(b.averageLosingR().abs().multiply(new BigDecimal("1.10")))>0)failures.add("average loss gate");
        if(rate(cm.failedHoldFirst3(),cm.completed())==null||rate(bm.failedHoldFirst3(),bm.completed())==null
                ||rate(cm.failedHoldFirst3(),cm.completed()).compareTo(rate(bm.failedHoldFirst3(),bm.completed()))>=0)failures.add("resistance-hold failure gate");
        if(rate(cm.definitelyNeverHalfR(),cm.completed())==null||rate(bm.definitelyNeverHalfR(),bm.completed())==null
                ||rate(cm.definitelyNeverHalfR(),cm.completed()).compareTo(rate(bm.definitelyNeverHalfR(),bm.completed()))>=0)failures.add("+0.5R follow-through gate");
        var positive=new TreeMap<String,BigDecimal>();var net=new TreeMap<String,BigDecimal>();
        for(var t:closed){net.merge(t.plan().getSymbol(),t.realizedR(),BigDecimal::add);if(t.realizedR().signum()>0)positive.merge(t.plan().getSymbol(),t.realizedR(),BigDecimal::add);}
        var positiveSum=positive.values().stream().reduce(BigDecimal.ZERO,BigDecimal::add);
        if(positiveSum.signum()==0||positive.values().stream().anyMatch(v->v.compareTo(positiveSum.multiply(new BigDecimal(".35")))>0))failures.add("winner concentration gate");
        var topTwo=net.entrySet().stream().sorted(Map.Entry.<String,BigDecimal>comparingByValue().reversed().thenComparing(Map.Entry.comparingByKey()))
                .limit(2).map(Map.Entry::getKey).toList();
        var remainder=BacktestMetrics.calculate(closed.stream().filter(t->!topTwo.contains(t.plan().getSymbol())).toList());
        if(remainder.expectancyR()==null||remainder.expectancyR().signum()<=0)failures.add("top-two exclusion gate");
        return List.copyOf(failures);
    }
    static boolean positiveEconomics(BacktestMetrics c){return c.expectancyR()!=null&&c.expectancyR().signum()>0
            &&c.profitFactor()!=null&&c.profitFactor().compareTo(BigDecimal.ONE)>0;}

    static void writeTrades(Path path,List<BacktestTrade> trades,List<StockRun> runs,List<LocalDate> sessions)throws Exception{
        try(var w=Files.newBufferedWriter(path)){w.write("symbol,signal_date,entry_date,exit_date,exit_reason,completed,raw_entry,stop,target1,risk,realized_r,holding_sessions\n");
            for(var t:trades){w.write(Stream.of(t.plan().getSymbol(),t.plan().getEvaluationDate(),t.entryDate(),t.exitDate(),t.exitReason(),t.completed(),
                    t.rawEntryPrice(),t.plan().getStopLoss(),t.plan().getTarget1(),t.initialRiskPerShare(),t.realizedR(),t.holdingSessions())
                    .map(x->x==null?"":x.toString()).collect(Collectors.joining(",")));w.newLine();}}
    }
}
