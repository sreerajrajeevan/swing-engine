import com.sree.swingengine.analysis.*;
import com.sree.swingengine.analysis.momentum.MomentumAnalyzer;
import com.sree.swingengine.analysis.overall.OverallScoreCalculator;
import com.sree.swingengine.analysis.planning.TradePlanner;
import com.sree.swingengine.analysis.risk.RiskAnalyzer;
import com.sree.swingengine.analysis.strategy.StrategyAnalyzer;
import com.sree.swingengine.analysis.trend.TrendAnalyzer;
import com.sree.swingengine.analysis.volume.VolumeAnalyzer;
import com.sree.swingengine.backtest.*;
import com.sree.swingengine.backtest.diagnostics.*;
import com.sree.swingengine.entity.*;

import java.io.BufferedWriter;
import java.lang.reflect.RecordComponent;
import java.math.BigDecimal;
import java.nio.file.*;
import java.sql.*;
import java.time.LocalDate;
import java.util.*;
import java.util.function.Function;

import com.sree.swingengine.backtest.validation.*;

import com.sree.swingengine.backtest.redesign.*;

/** Staged TRAIN-only research. Each SQL query is capped at its authorized fold. */
class TrainV2Research {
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

    record Row(BacktestTrade trade,StructuralFeatures.Signal signal,StructuralFeatures.Excursion outcome) {}
    public static void main(String[] args)throws Exception {
        if(args.length!=2)throw new IllegalArgumentException("Properties path and development|forward required; no date overrides");
        if(args[1].equals("development")) {
            var window=TrainV2Protocol.authorize(TrainV2Protocol.Fold.DEVELOPMENT,null,null);
            write(window,run(args[0],window),"baseline");
            System.out.println("FORWARD_1=LOCKED FORWARD_2=LOCKED EXTERNAL_VALIDATION=LOCKED HOLDOUT=LOCKED");
        } else if(args[1].equals("forward")) {
            var specification=Files.readString(Path.of("docs/experiments/train-v2/frozen-spec.txt")).strip();
            var window=TrainV2Protocol.authorize(TrainV2Protocol.Fold.FORWARD_1,specification,null);
            TrainV2Protocol.claimForwardRun(Path.of("docs/experiments/train-v2/forward-run.claim"));
            var rows=run(args[0],window);var candidate=selected(rows);
            write(window,rows,"baseline");write(window,candidate,"v2");
            var evidence=TrainV2Protocol.evaluateForward1(specification,breakouts(rows),breakouts(candidate));
            Files.writeString(Path.of("docs/experiments/train-v2/forward-1-decision.txt"),
                    specification+"\nPASSED="+evidence.passed()+"\nFAILURES="+evidence.failures()+"\n",StandardOpenOption.CREATE_NEW);
            if(!evidence.passed()) {
                System.out.println("FORWARD_1=FAILED "+evidence.failures()+" FORWARD_2=LOCKED V2=REJECTED");
                return;
            }
            window=TrainV2Protocol.authorize(TrainV2Protocol.Fold.FORWARD_2,specification,evidence);
            TrainV2Protocol.claimForwardRun(Path.of("docs/experiments/train-v2/forward-2-run.claim"));
            rows=run(args[0],window);candidate=selected(rows);
            write(window,rows,"baseline");write(window,candidate,"v2");
            var failures=TrainV2Protocol.gateFailures(breakouts(rows),breakouts(candidate));
            var classification=failures.isEmpty()?"ROBUST_ENOUGH_FOR_NEXT_STAGE":"REJECTED";
            Files.writeString(Path.of("docs/experiments/train-v2/forward-2-decision.txt"),
                    specification+"\nCLASSIFICATION="+classification+"\nFAILURES="+failures+"\n",StandardOpenOption.CREATE_NEW);
            System.out.println("V2="+classification+" "+failures);
        } else throw new IllegalArgumentException("Only development|forward allowed; no external partitions");
    }
    static List<Row> selected(List<Row> rows) {
        return rows.stream().filter(r->FrozenBreakoutV2.accepts(r.trade.plan().getSetup(),r.signal)).toList();
    }
    static List<BacktestTrade> breakouts(List<Row> rows) {
        return rows.stream().map(Row::trade).filter(t->t.plan().getSetup().name().equals("BREAKOUT")).toList();
    }

    static List<Row> run(String propertiesPath,TrainV2Protocol.Window window)throws Exception {
        var properties=new Properties();try(var reader=Files.newBufferedReader(Path.of(propertiesPath))){properties.load(reader);}
        var pipeline=new AnalysisService(null,null,new TrendAnalyzer(),new MomentumAnalyzer(),new VolumeAnalyzer(),new RiskAnalyzer(),
                new OverallScoreCalculator(),new StrategyAnalyzer(),new TradePlanner());
        var engine=new BacktestEngine(new HistoricalContextBuilder(),pipeline,new TradeSimulator(),null,null);
        var extractor=new DiagnosticFeatureExtractor();var out=new ArrayList<Row>();int stocks=0;
        try(var db=DriverManager.getConnection(properties.getProperty("spring.datasource.url"),properties.getProperty("spring.datasource.username"),properties.getProperty("spring.datasource.password"))){
            db.setReadOnly(true);db.setAutoCommit(false);db.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ);
            try(var q=db.createStatement();var stockRows=q.executeQuery("select * from stocks order by symbol")){
                while(stockRows.next()){
                    stocks++;var stock=map(stockRows,Stock.class);var prices=new ArrayList<DailyPrice>();var indicators=new ArrayList<DailyIndicator>();
                    try(var p=db.prepareStatement("select * from daily_price where stock_id=? and trading_date<=? order by trading_date")){
                        p.setLong(1,stock.getId());p.setObject(2,window.end());try(var r=p.executeQuery()){while(r.next())prices.add(map(r,DailyPrice.class));}}
                    try(var p=db.prepareStatement("select * from daily_indicator where stock_id=? and trading_date<=? order by trading_date")){
                        p.setLong(1,stock.getId());p.setObject(2,window.end());try(var r=p.executeQuery()){while(r.next())indicators.add(map(r,DailyIndicator.class));}}
                    var history=new BacktestEngine.History(stock,prices,indicators);
                    TrainV2Protocol.requireBoundedHistory(window,history);
                    var result=engine.run(List.of(history),window.sessions(),window.config());
                    var evaluations=new HashMap<LocalDate,BacktestResult.Evaluation>();for(var e:result.evaluations())evaluations.put(e.date(),e);
                    for(var trade:result.trades()){
                        var signal=StructuralFeatures.extract(trade.plan(),history);
                        StructuralFeatures.Excursion outcome=null;
                        if(trade.completed())outcome=StructuralFeatures.excursion(trade,extractor.extract(trade,evaluations.get(trade.plan().getEvaluationDate()),history,window.sessions()),history);
                        out.add(new Row(trade,signal,outcome));
                    }
                }
            }db.rollback();
        }
        System.out.println(window.fold()+" dates="+window.start()+".."+window.end()+" sessions="+window.sessions().size()+" stocks="+stocks);
        return List.copyOf(out);
    }
    static void write(TrainV2Protocol.Window window,List<Row> rows,String name)throws Exception {
        var dir=Path.of("build/reports/train-v2",window.fold().name().toLowerCase(Locale.ROOT));Files.createDirectories(dir);
        try(var w=Files.newBufferedWriter(dir.resolve(name+"-signals.csv"))){
            var keys=rows.isEmpty()?List.<String>of():new ArrayList<>(rows.getFirst().signal.values().keySet());
            w.write("symbol,setup,signal_date,filled,completed,exit_reason,realized_r,holding,lower_mfe_r,upper_mfe_r,lower_mae_r,not_confirmed_half,definitely_never_half,"+String.join(",",keys)+"\n");
            for(var row:rows){var t=row.trade;var o=row.outcome;
                var fields=new ArrayList<Object>(Arrays.asList(t.plan().getSymbol(),t.plan().getSetup(),t.plan().getEvaluationDate(),t.filled(),t.completed(),t.exitReason(),t.realizedR(),t.holdingSessions(),
                        o==null?null:o.lowerMfeR(),o==null?null:o.upperMfeR(),o==null?null:o.lowerMaeR(),o==null?null:o.notConfirmedHalfR(),o==null?null:o.definitelyNeverHalfR()));
                for(var key:keys)fields.add(row.signal.values().get(key));
                w.write(fields.stream().map(v->v==null?"":v.toString()).collect(java.util.stream.Collectors.joining(",")));w.newLine();
            }
        }
        try(var w=Files.newBufferedWriter(dir.resolve(name+"-metrics.txt"))){
            for(var setup:List.of("BREAKOUT","PULLBACK","COMBINED")){
                var subset=rows.stream().filter(r->setup.equals("COMBINED")||r.trade.plan().getSetup().name().equals(setup)).toList();
                var trades=subset.stream().map(Row::trade).toList();var closed=subset.stream().filter(r->r.trade.completed()).toList();
                var line=setup+" "+BacktestMetrics.calculate(trades)+" symbols_signals="+trades.stream().map(t->t.plan().getSymbol()).distinct().count()
                        +" symbols_completed="+closed.stream().map(r->r.trade.plan().getSymbol()).distinct().count()
                        +" not_confirmed_half="+closed.stream().filter(r->r.outcome.notConfirmedHalfR()).count()
                        +" definitely_never_half="+closed.stream().filter(r->r.outcome.definitelyNeverHalfR()).count();
                w.write(line);w.newLine();System.out.println(name+" "+line);
            }
        }
    }
}
