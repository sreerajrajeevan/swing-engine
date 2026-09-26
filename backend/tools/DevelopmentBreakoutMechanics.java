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
import com.sree.swingengine.backtest.redesign.*;
import com.sree.swingengine.entity.*;

import java.io.BufferedWriter;
import java.nio.file.*;
import java.sql.*;
import java.time.LocalDate;
import java.util.*;

/** Fixed DEVELOPMENT-only audit. It has no phase/date/unlock argument. */
class DevelopmentBreakoutMechanics {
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
        if(args.length!=1)throw new IllegalArgumentException("Only database properties path is accepted");
        var window=TrainV2Protocol.authorize(TrainV2Protocol.Fold.DEVELOPMENT,null,null);
        var properties=new Properties();try(var r=Files.newBufferedReader(Path.of(args[0]))){properties.load(r);}
        var pipeline=new AnalysisService(null,null,new TrendAnalyzer(),new MomentumAnalyzer(),new VolumeAnalyzer(),new RiskAnalyzer(),
                new OverallScoreCalculator(),new StrategyAnalyzer(),new TradePlanner());
        var engine=new BacktestEngine(new HistoricalContextBuilder(),pipeline,new TradeSimulator(),null,null);
        var extractor=new DiagnosticFeatureExtractor();var audits=new ArrayList<BreakoutMechanicsAudit.Audit>();int stocks=0;
        try(var db=DriverManager.getConnection(properties.getProperty("spring.datasource.url"),properties.getProperty("spring.datasource.username"),properties.getProperty("spring.datasource.password"))){
            db.setReadOnly(true);db.setAutoCommit(false);db.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ);
            try(var q=db.createStatement();var stockRows=q.executeQuery("select * from stocks order by symbol")){
                while(stockRows.next()){
                    stocks++;var stock=map(stockRows,Stock.class);var prices=new ArrayList<DailyPrice>();var indicators=new ArrayList<DailyIndicator>();
                    try(var p=db.prepareStatement("select * from daily_price where stock_id=? and trading_date<=? order by trading_date")){
                        p.setLong(1,stock.getId());p.setObject(2,window.end());try(var r=p.executeQuery()){while(r.next())prices.add(map(r,DailyPrice.class));}}
                    try(var p=db.prepareStatement("select * from daily_indicator where stock_id=? and trading_date<=? order by trading_date")){
                        p.setLong(1,stock.getId());p.setObject(2,window.end());try(var r=p.executeQuery()){while(r.next())indicators.add(map(r,DailyIndicator.class));}}
                    var history=new BacktestEngine.History(stock,prices,indicators);TrainV2Protocol.requireBoundedHistory(window,history);
                    var result=engine.run(List.of(history),window.sessions(),window.config());
                    var evaluations=new HashMap<LocalDate,BacktestResult.Evaluation>();for(var e:result.evaluations())evaluations.put(e.date(),e);
                    for(var trade:result.trades())if(trade.plan().getSetup().name().equals("BREAKOUT")){
                        DiagnosticTrade diagnosed=trade.completed()?extractor.extract(trade,evaluations.get(trade.plan().getEvaluationDate()),history,window.sessions()):null;
                        audits.add(BreakoutMechanicsAudit.extract(trade,history,window.sessions(),diagnosed));
                    }
                }
            }db.rollback();
        }
        var output=Path.of("build/reports/breakout-mechanics-development");Files.createDirectories(output);
        write(output.resolve("audits.csv"),audits);
        System.out.println("DEVELOPMENT_ONLY "+window.start()+".."+window.end()+" sessions="+window.sessions().size()+" stocks="+stocks+" breakout_signals="+audits.size());
        System.out.println("FORWARD_1=INACCESSIBLE FORWARD_2=INACCESSIBLE EXTERNAL_VALIDATION=INACCESSIBLE HOLDOUT=INACCESSIBLE");
    }

    static void write(Path path,List<BreakoutMechanicsAudit.Audit> rows)throws Exception{
        try(var w=Files.newBufferedWriter(path)){
            w.write("symbol,signal_date,entry_date,exit_date,exit_reason,filled,completed,realized_r,holding_sessions,failure_type,");
            w.write("atr,resistance,resistance_age,resistance_touches,touch_episodes,failed_attempt_bars,resistance_prominence_atr,base_duration,base_width_atr,compression_ratio,base_volume_contraction,breakout_volume_expansion,breakout_atr,signal_gap_atr,signal_range_atr,body_fraction,upper_wick_fraction,close_location,older_overhead_atr,older_overhead_r,planned_entry,entry_extension_atr,planned_stop,stop_atr,stop_to_noise,");
            w.write("fill_delay,raw_entry,entry_open_atr,entry_close_atr,entry_at_open,entry_below_resistance,retested_first3,held_retest_close,closed_below_first3,gap_and_fade,no_close_half_first3,stopped_within3,mfe_r,mae_r,");
            w.write("signal_cross_retest_same_bar,intraday_limit_fill,entry_stop_same_bar,entry_target_same_bar,entry_half_stop_same_bar,retest_continuation_same_bar,entry_mfe_order_unknown,stop_target_order_unknown,signal_window,post_window,exit_bar\n");
            for(var a:rows){var t=a.trade();var s=a.signal();var o=a.outcome();var x=a.ambiguity();
                var values=new ArrayList<Object>(Arrays.asList(t.plan().getSymbol(),t.plan().getEvaluationDate(),t.entryDate(),t.exitDate(),t.exitReason(),t.filled(),t.completed(),t.realizedR(),t.holdingSessions(),o.failureType(),
                        s.atr(),s.resistance(),s.resistanceAgeSessions(),s.resistanceTouches(),s.resistanceTouchEpisodes(),s.failedAttemptBars(),s.resistanceProminenceAtr(),s.baseDuration(),s.baseWidthAtr(),s.compressionRatio(),s.baseVolumeContractionRatio(),s.breakoutVolumeExpansion(),s.breakoutDistanceAtr(),s.signalGapAtr(),s.signalRangeAtr(),s.signalBodyFraction(),s.signalUpperWickFraction(),s.signalCloseLocation(),s.olderOverheadDistanceAtr(),s.olderOverheadDistanceR(),s.plannedEntry(),s.entryExtensionAtr(),s.plannedStop(),s.stopDistanceAtr(),s.stopToMedianRangeRatio(),
                        o.fillDelaySessions(),o.rawEntry(),o.entryOpenFromResistanceAtr(),o.entryCloseFromResistanceAtr(),o.entryAtOpen(),o.entryBelowOrAtResistance(),o.retestedResistanceFirstThree(),o.heldResistanceOnRetestClose(),o.closedBelowResistanceFirstThree(),o.gapAndFade(),o.noCloseHalfRFirstThree(),o.stoppedWithinThree(),o.mfeR(),o.maeR(),
                        x.signalCrossAndRetestSameBar(),x.intradayLimitFill(),x.entryAndStopSameBar(),x.entryAndTargetSameBar(),x.entryHalfRAndStopSameBar(),x.retestAndContinuationSameBar(),x.entryBarMfeOrderingUnknown(),x.stopTargetOrderUnknown(),bars(o.signalWindow()),bars(o.firstThreeAfterSignal()),o.exitBar()));
                w.write(values.stream().map(DevelopmentBreakoutMechanics::csv).collect(java.util.stream.Collectors.joining(",")));w.newLine();
            }
        }
    }
    static String bars(List<BreakoutMechanicsAudit.BarEvent> bars){return bars.stream().map(Object::toString).collect(java.util.stream.Collectors.joining("|"));}
    static String csv(Object value){if(value==null)return "";var text=value.toString();return text.contains(",")||text.contains("\"")?"\""+text.replace("\"","\"\"")+"\"":text;}
}
