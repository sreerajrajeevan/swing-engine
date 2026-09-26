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

/** Read-only Baseline V1 diagnostics. Detailed features/outcomes are TRAIN-only. */
class StrategyDiagnostics {
    static final BacktestConfig.Costs COSTS=new BacktestConfig.Costs(true,new BigDecimal("5"),new BigDecimal("5"),new BigDecimal("10"));
    record Counts(int evaluations,int signals,int fills,int completed,int breakoutSignals,int breakoutCompleted,
                  int pullbackSignals,int pullbackCompleted) {
        Counts add(BacktestResult result){
            int bs=(int)result.trades().stream().filter(t->t.plan().getSetup().name().equals("BREAKOUT")).count();
            int bc=(int)result.trades().stream().filter(t->t.plan().getSetup().name().equals("BREAKOUT")&&t.completed()).count();
            int ps=(int)result.trades().stream().filter(t->t.plan().getSetup().name().equals("PULLBACK")).count();
            int pc=(int)result.trades().stream().filter(t->t.plan().getSetup().name().equals("PULLBACK")&&t.completed()).count();
            return new Counts(evaluations+result.evaluationDates(),signals+result.trades().size(),
                    fills+(int)result.trades().stream().filter(BacktestTrade::filled).count(),
                    completed+(int)result.trades().stream().filter(BacktestTrade::completed).count(),
                    breakoutSignals+bs,breakoutCompleted+bc,pullbackSignals+ps,pullbackCompleted+pc);
        }
    }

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
        var guard=HoldoutGuard.locked();guard.requireDetailedAccess(DiagnosticSplit.Name.TRAIN);
        var split=DiagnosticSplit.predeclared();
        System.out.println("PREDECLARED_SPLIT TRAIN="+split.train().sessions().size()+":"+split.train().start()+".."+split.train().end()
                +" VALIDATION="+split.validation().sessions().size()+":"+split.validation().start()+".."+split.validation().end()
                +" HOLDOUT="+split.holdout().sessions().size()+":"+split.holdout().start()+".."+split.holdout().end()+" LOCKED="+!guard.holdoutUnlocked());
        var properties=new Properties();try(var reader=Files.newBufferedReader(Path.of(args[0]))){properties.load(reader);}
        var pipeline=new AnalysisService(null,null,new TrendAnalyzer(),new MomentumAnalyzer(),new VolumeAnalyzer(),new RiskAnalyzer(),
                new OverallScoreCalculator(),new StrategyAnalyzer(),new TradePlanner());
        var engine=new BacktestEngine(new HistoricalContextBuilder(),pipeline,new TradeSimulator(),null,null);
        var extractor=new DiagnosticFeatureExtractor();var trainTrades=new ArrayList<BacktestTrade>();
        var trainRows=new ArrayList<DiagnosticTrade>();var counts=new EnumMap<DiagnosticSplit.Name,Counts>(DiagnosticSplit.Name.class);
        for(var name:DiagnosticSplit.Name.values())counts.put(name,new Counts(0,0,0,0,0,0,0,0));
        long begin=System.nanoTime();int stocks=0;
        try(var db=DriverManager.getConnection(properties.getProperty("spring.datasource.url"),properties.getProperty("spring.datasource.username"),properties.getProperty("spring.datasource.password"))){
            db.setReadOnly(true);db.setAutoCommit(false);db.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ);
            try(var query=db.createStatement();var stockRows=query.executeQuery("select * from stocks order by symbol")){
                while(stockRows.next()){
                    stocks++;var stock=map(stockRows,Stock.class);var prices=new ArrayList<DailyPrice>();var indicators=new ArrayList<DailyIndicator>();
                    try(var q=db.prepareStatement("select * from daily_price where stock_id=? and trading_date<=? order by trading_date")){
                        q.setLong(1,stock.getId());q.setObject(2,split.holdout().end());try(var r=q.executeQuery()){while(r.next())prices.add(map(r,DailyPrice.class));}}
                    try(var q=db.prepareStatement("select * from daily_indicator where stock_id=? and trading_date<=? order by trading_date")){
                        q.setLong(1,stock.getId());q.setObject(2,split.holdout().end());try(var r=q.executeQuery()){while(r.next())indicators.add(map(r,DailyIndicator.class));}}
                    var history=new BacktestEngine.History(stock,prices,indicators);
                    for(var partition:List.of(split.train(),split.validation(),split.holdout())){
                        var config=BacktestConfig.defaults(partition.start(),partition.end(),COSTS);
                        var result=engine.run(List.of(history),partition.sessions(),config);
                        counts.put(partition.name(),counts.get(partition.name()).add(result));
                        if(partition.name()==DiagnosticSplit.Name.TRAIN){
                            trainTrades.addAll(result.trades());
                            var evaluations=new HashMap<LocalDate,BacktestResult.Evaluation>();
                            for(var evaluation:result.evaluations())evaluations.put(evaluation.date(),evaluation);
                            for(var trade:result.trades())if(trade.completed())
                                trainRows.add(extractor.extract(trade,evaluations.get(trade.plan().getEvaluationDate()),history,partition.sessions()));
                        }
                    }
                }
            }db.rollback();
        }
        System.out.println("UNIVERSE "+stocks);for(var entry:counts.entrySet())System.out.println("COUNTS "+entry.getKey()+" "+entry.getValue());
        System.out.println("TRAIN COMBINED "+BacktestMetrics.calculate(trainTrades));
        for(var setup:List.of("BREAKOUT","PULLBACK")){
            var trades=trainTrades.stream().filter(t->t.plan().getSetup().name().equals(setup)).toList();
            var rows=trainRows.stream().filter(t->t.identity().setup().equals(setup)).toList();
            System.out.println("TRAIN "+setup+" "+BacktestMetrics.calculate(trades));
            report(setup,rows);
        }
        var directory=Path.of("build/reports/strategy-diagnostics");Files.createDirectories(directory);
        writeCsv(directory.resolve("train-completed-trades.csv"),trainRows);
        System.out.println("TRAIN_DATASET rows="+trainRows.size()+" path="+directory.resolve("train-completed-trades.csv"));
        System.out.println("HOLDOUT_STATUS locked=true detailed_features=0 performance_metrics=NOT_EXPOSED_OR_INSPECTED");
        System.out.println("RUNTIME_MS "+(System.nanoTime()-begin)/1_000_000);
    }

    static void report(String setup,List<DiagnosticTrade> rows){
        var features=new LinkedHashMap<String,Function<DiagnosticTrade.SignalFeatures,Double>>();
        features.put("rvol",DiagnosticTrade.SignalFeatures::relativeVolume);features.put("adx",DiagnosticTrade.SignalFeatures::adx);
        features.put("atr_pct",DiagnosticTrade.SignalFeatures::atrPercent);features.put("rsi",DiagnosticTrade.SignalFeatures::rsi14);
        features.put("setup_score",s->(double)s.setupScore());features.put("ema20_extension_atr",DiagnosticTrade.SignalFeatures::ema20ExtensionAtr);
        features.put("stop_atr",DiagnosticTrade.SignalFeatures::stopDistanceAtr);features.put("planned_rr1",DiagnosticTrade.SignalFeatures::plannedRewardRisk1);
        if(setup.equals("BREAKOUT")){features.put("breakout_atr",DiagnosticTrade.SignalFeatures::breakoutDistanceAtr);
            features.put("candle_range_atr",DiagnosticTrade.SignalFeatures::candleRangeAtr);features.put("body_range",DiagnosticTrade.SignalFeatures::bodyToRange);
            features.put("close_location",DiagnosticTrade.SignalFeatures::closeLocation);}
        else{features.put("pullback_depth_atr",DiagnosticTrade.SignalFeatures::pullbackDepthAtr);
            features.put("recovery_atr",DiagnosticTrade.SignalFeatures::recoveryCandleAtr);features.put("recovery_close",DiagnosticTrade.SignalFeatures::recoveryCloseLocation);}
        features.forEach((name,feature)->System.out.println("COMPARE "+setup+" "+name+" "+DiagnosticStatistics.compare(rows,feature)));
        bucket(setup,"rvol",rows,DiagnosticTrade.SignalFeatures::relativeVolume,List.of(1d,1.2,1.5,2d),List.of("<1","1-1.2","1.2-1.5","1.5-2",">=2"));
        bucket(setup,"adx",rows,DiagnosticTrade.SignalFeatures::adx,List.of(20d,25d,30d,40d),List.of("<20","20-25","25-30","30-40",">=40"));
        bucket(setup,"atr_pct",rows,DiagnosticTrade.SignalFeatures::atrPercent,List.of(2d,4d,6d),List.of("<2","2-4","4-6",">=6"));
        bucket(setup,"rsi",rows,DiagnosticTrade.SignalFeatures::rsi14,List.of(50d,55d,60d,65d,70d),List.of("<50","50-55","55-60","60-65","65-70",">=70"));
        bucket(setup,"setup_score",rows,s->(double)s.setupScore(),List.of(90d,100d),List.of("<90","90-99",">=100"));
        bucket(setup,"ema20_extension_atr",rows,DiagnosticTrade.SignalFeatures::ema20ExtensionAtr,List.of(.5,1d,1.5,2d),List.of("<.5",".5-1","1-1.5","1.5-2",">=2"));
        bucket(setup,"stop_atr",rows,DiagnosticTrade.SignalFeatures::stopDistanceAtr,List.of(1.25,1.5,2d,3d),List.of("1-1.25","1.25-1.5","1.5-2","2-3",">=3"));
        if(setup.equals("BREAKOUT")){
            bucket(setup,"breakout_atr",rows,DiagnosticTrade.SignalFeatures::breakoutDistanceAtr,List.of(.25,.5,1d,1.25),List.of(".1-.25",".25-.5",".5-1","1-1.25","1.25-1.5"));
            bucket(setup,"candle_range_atr",rows,DiagnosticTrade.SignalFeatures::candleRangeAtr,List.of(1d,1.5,2d,3d),List.of("<1","1-1.5","1.5-2","2-3",">=3"));
        }else bucket(setup,"pullback_depth_atr",rows,DiagnosticTrade.SignalFeatures::pullbackDepthAtr,List.of(1d,1.5,2d,3d),List.of("<1","1-1.5","1.5-2","2-3",">=3"));
        var losses=rows.stream().filter(r->r.identity().classification()==DiagnosticTrade.Outcome.LOSS).toList();
        System.out.println("LOSS_EXCURSION "+setup+" losses="+losses.size()+" halfR="+losses.stream().filter(r->r.outcome().achievedHalfR()).count()
                +" oneR="+losses.stream().filter(r->r.outcome().achievedOneR()).count()+" oneHalfR="+losses.stream().filter(r->r.outcome().achievedOneAndHalfR()).count());
    }
    static void bucket(String setup,String name,List<DiagnosticTrade> rows,Function<DiagnosticTrade.SignalFeatures,Double> feature,List<Double> bounds,List<String> labels){
        System.out.println("BUCKET "+setup+" "+name+" "+DiagnosticStatistics.buckets(rows,feature,new DiagnosticStatistics.BucketScheme(bounds,labels)));
    }

    static void writeCsv(Path path,List<DiagnosticTrade> rows)throws Exception{
        try(var out=Files.newBufferedWriter(path)){
            header(out,DiagnosticTrade.IdentityOutcome.class);out.write(",");header(out,DiagnosticTrade.SignalFeatures.class);out.write(",");header(out,DiagnosticTrade.OutcomeFeatures.class);out.newLine();
            for(var row:rows){values(out,row.identity());out.write(",");values(out,row.signal());out.write(",");values(out,row.outcome());out.newLine();}
        }
    }
    static void header(BufferedWriter out,Class<?> type)throws Exception{var c=type.getRecordComponents();for(int i=0;i<c.length;i++){if(i>0)out.write(",");out.write(c[i].getName());}}
    static void values(BufferedWriter out,Object record)throws Exception{RecordComponent[] c=record.getClass().getRecordComponents();for(int i=0;i<c.length;i++){if(i>0)out.write(",");var value=c[i].getAccessor().invoke(record);out.write(csv(value));}}
    static String csv(Object value){if(value==null)return "";var text=value.toString();return text.contains(",")||text.contains("\"")?"\""+text.replace("\"","\"\"")+"\"":text;}
}
