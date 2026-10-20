import com.sree.swingengine.analysis.*;
import com.sree.swingengine.analysis.momentum.MomentumAnalyzer;
import com.sree.swingengine.analysis.overall.OverallScoreCalculator;
import com.sree.swingengine.analysis.planning.*;
import com.sree.swingengine.analysis.risk.RiskAnalyzer;
import com.sree.swingengine.analysis.strategy.*;
import com.sree.swingengine.analysis.trend.TrendAnalyzer;
import com.sree.swingengine.analysis.volume.VolumeAnalyzer;
import com.sree.swingengine.backtest.*;
import com.sree.swingengine.backtest.data.FrozenResearchDataset;
import com.sree.swingengine.backtest.diagnostics.DiagnosticFeatureExtractor;
import com.sree.swingengine.backtest.redesign.*;
import java.nio.file.*;
import java.io.*;
import java.time.*;
import java.util.*;
import java.util.stream.*;
import java.util.zip.GZIPInputStream;

/** Snapshot-only research; no Spring, repositories or database access. */
public class BreakoutV5Research {
 static final Path ROOT=Path.of("research-data/NSE-RESEARCH-2023PREFIX-V1"), OUT=Path.of("docs/experiments/breakout-v5");
 static final String PIN="d47f50a9844f3c65b117a7fd03d58007b6744fb6459813fb77408303ca9ec6c3";
 static List<LocalDate> sessions() throws Exception {
  try(var lines=Files.lines(ROOT.resolve("sources/src/main/resources/market-data/nse-equity-sessions-2023-2026.csv"))){return lines.skip(1).map(s->LocalDate.parse(s.split(",")[0])).filter(d->!d.isBefore(FrozenResearchDataset.START)&&!d.isAfter(FrozenResearchDataset.END)).toList();}
 }
 static Set<String> eligibility() throws Exception {
  var result=new HashSet<String>();try(var r=new BufferedReader(new InputStreamReader(new GZIPInputStream(Files.newInputStream(ROOT.resolve("development-eligibility.csv.gz")))))){
   r.readLine();String s;while((s=r.readLine())!=null){var x=s.split(",");if(x[5].equals("true"))result.add(x[0]+"@"+x[1]);}}
  return result;
 }
 static BacktestEngine.History bounded(BacktestEngine.History h,LocalDate end){return new BacktestEngine.History(h.stock(),h.prices().stream().filter(p->!p.getTradingDate().isAfter(end)).toList(),h.indicators().stream().filter(p->!p.getTradingDate().isAfter(end)).toList());}
 static String codePin() throws Exception {
  var paths=new ArrayList<Path>(List.of(Path.of("tools/BreakoutV5Research.java"),Path.of("tools/BreakoutV4Development.java"),OUT.resolve("protocol.md")));
  try(var files=Files.walk(Path.of("src/main/java/com/sree/swingengine/backtest"))){paths.addAll(files.filter(p->p.toString().endsWith(".java")).sorted().toList());}
  var sb=new StringBuilder();for(var p:paths)sb.append(p).append('=').append(FrozenResearchDataset.sha256(p)).append('\n');return sb.toString();
 }
 static void requireSelection(String selected){if(!Set.of("HOLD","CONTINUATION").contains(selected))throw new IllegalStateException("DEV-B locked: no candidate");}
 public static void main(String[] args)throws Exception {
  if(args.length!=1||!Set.of("diagnose","concepts","confirm").contains(args[0]))throw new IllegalArgumentException("diagnose|concepts|confirm only");
  String phase=args[0];boolean confirm=phase.equals("confirm"),diagnose=phase.equals("diagnose");
  var all=sessions();if(all.size()!=307||!all.get(203).toString().equals("2024-10-29")||!all.get(204).toString().equals("2024-10-30"))throw new IllegalStateException("Fold drift");
  String pins=codePin();var lock=OUT.resolve("pre-outcome-source-lock.txt");
  if(Files.exists(lock)){if(!Files.readString(lock).equals(pins))throw new IllegalStateException("Source/protocol drift");}
  else {if(!diagnose)throw new IllegalStateException("Diagnosis first");Files.writeString(lock,pins,StandardOpenOption.CREATE_NEW);}
  String selected=null;
  if(confirm){selected=Files.readString(OUT.resolve("selection.txt")).trim();requireSelection(selected);if(!Files.readString(OUT.resolve("candidate-source-lock.txt")).equals(pins))throw new IllegalStateException("Candidate drift");Files.writeString(OUT.resolve("dev-b-claim.txt"),selected+"\n"+PIN,StandardOpenOption.CREATE_NEW);}
  var dates=confirm?all.subList(204,307):all.subList(0,204);
  var histories=FrozenResearchDataset.loadDevelopment(ROOT,PIN,Path.of(".")).stream().map(h->bounded(h,dates.getLast())).toList();
  var eligible=eligibility();var pipeline=new AnalysisService(null,null,new TrendAnalyzer(),new MomentumAnalyzer(),new VolumeAnalyzer(),new RiskAnalyzer(),new OverallScoreCalculator(),new StrategyAnalyzer(),new TradePlanner());
  var contexts=new HistoricalContextBuilder();var simulator=new TradeSimulator();var extractor=new DiagnosticFeatureExtractor();
  var config=BacktestConfig.defaults(dates.getFirst(),dates.getLast(),new BacktestConfig.Costs(true,new java.math.BigDecimal("5"),new java.math.BigDecimal("5"),new java.math.BigDecimal("10")));
  var runs=new ArrayList<BreakoutV4Development.StockRun>();int evaluations=0;
  for(var h:histories){
   var baseline=new ArrayList<BacktestTrade>();var audits=new ArrayList<BreakoutMechanicsAudit.Audit>();
   for(var d:dates){if(!eligible.contains(h.stock().getSymbol()+"@"+d))continue;evaluations++;
    var a=pipeline.analyze(contexts.build(h.stock(),h.prices(),h.indicators(),d,config.minimumWarmup()),d,d);var plan=a.getTradePlan();
    if(plan.getSetup()!=StrategyAnalysisResult.Setup.BREAKOUT||plan.getStatus()!=TradePlan.Status.ACTIONABLE)continue;
    var t=simulator.simulate(plan,h.prices(),dates,config);baseline.add(t);
    if(diagnose)audits.add(BreakoutMechanicsAudit.extract(t,h,dates,t.completed()?extractor.extract(t,new BacktestResult.Evaluation(h.stock().getSymbol(),d,"SIGNAL","",a),h,dates):null));
   }
   var filtered=baseline.stream().filter(t->{int k=dates.indexOf(t.plan().getEvaluationDate());return k+1>=dates.size()||eligible.contains(h.stock().getSymbol()+"@"+dates.get(k+1));}).toList();
   var empty=new BreakoutV4Concept.Run(List.of(),0,0,0,0,List.of());var hold=empty;var continuation=empty;
   if(!diagnose){if(selected==null||selected.equals("HOLD"))hold=BreakoutV4Concept.run(h,dates,config,filtered,BreakoutV4Concept.Confirmation.HOLD);if(selected==null||selected.equals("CONTINUATION"))continuation=BreakoutV4Concept.run(h,dates,config,filtered,BreakoutV4Concept.Confirmation.CONTINUATION);}
   runs.add(new BreakoutV4Development.StockRun(h,baseline,audits,hold,continuation));
  }
  var report=new ArrayList<String>();report.add("PHASE="+phase+" WINDOW="+dates.getFirst()+".."+dates.getLast()+" SESSIONS="+dates.size()+" ELIGIBLE_EVALUATIONS="+evaluations);report.add("DATASET_PIN="+PIN);
  var baseline=runs.stream().flatMap(r->r.baseline().stream()).toList();report.add("BASELINE="+metrics(baseline,baseline.size(),runs,dates));
  if(diagnose){
   var audits=runs.stream().flatMap(r->r.audits().stream()).filter(a->a.trade().completed()).toList();
   var hs=histories.stream().collect(Collectors.toMap(h->h.stock().getSymbol(),h->h));
   report.add(BreakoutV4Development.compare("STRUCTURAL_BASE",audits,a->BreakoutV4Concept.candidate(a.trade().plan(),hs.get(a.trade().plan().getSymbol())).isPresent()));
   report.add(BreakoutV4Development.compare("ENTRY_AT_OR_BELOW_RESISTANCE_OUTCOME",audits,a->a.outcome().entryBelowOrAtResistance()));
   report.add(BreakoutV4Development.compare("GAP_FADE_OUTCOME",audits,a->a.outcome().gapAndFade()));
   report.add(BreakoutV4Development.compare("CLOSE_BELOW_FIRST3_OUTCOME",audits,a->a.outcome().closedBelowResistanceFirstThree()));
   report.add(BreakoutV4Development.compare("BASE_AT_LEAST5",audits,a->a.signal().baseDuration()>=5));report.add(BreakoutV4Development.compare("TWO_TOUCH_EPISODES",audits,a->a.signal().resistanceTouchEpisodes()>=2));
   report.addAll(BreakoutV4Development.concentration("BASELINE",baseline));BreakoutV4Development.writeAudits(OUT.resolve("dev-a-baseline-audits.csv"),audits);
  } else {
   var accepted=new TreeMap<String,Double>();boolean anyBreadth=false;
   for(var name:List.of("HOLD","CONTINUATION")){
    if(selected!=null&&!selected.equals(name))continue;
    var rs=runs.stream().map(r->name.equals("HOLD")?r.hold():r.continuation()).toList();var ts=rs.stream().flatMap(r->r.trades().stream()).toList();int signals=rs.stream().mapToInt(r->r.signals().size()).sum();
    report.add(name+"="+metrics(ts,signals,runs,dates));report.add(name+"_FLOW confirmations="+rs.stream().mapToInt(r->r.confirmations()).sum()+" confirmation_rejected="+rs.stream().mapToInt(r->r.confirmationRejected()).sum()+" entry_rejected="+rs.stream().mapToInt(r->r.entryRejected()).sum()+" fold_end="+rs.stream().mapToInt(r->r.foldEndExpired()).sum());
    var m=BacktestMetrics.calculate(ts);var b=BacktestMetrics.calculate(baseline);var closed=ts.stream().filter(BacktestTrade::completed).toList();var counts=closed.stream().collect(Collectors.groupingBy(t->t.plan().getSymbol(),Collectors.counting()));
    long months=closed.stream().map(t->YearMonth.from(t.entryDate())).distinct().count();double share=closed.isEmpty()?1:counts.values().stream().mapToLong(x->x).max().orElse(0)/(double)closed.size();
    boolean breadth=closed.size()>=(confirm?20:40)&&counts.size()>=(confirm?12:20)&&months>=(confirm?3:6)&&share<=(confirm?.20:.15);anyBreadth|=breadth;
    double trimmed=trimmed(ts,confirm?3:5),withoutSymbols=withoutSymbols(ts);var mm=BreakoutV4Development.mechanics(ts,runs,dates);var bm=BreakoutV4Development.mechanics(baseline,runs,dates);
    boolean performance=m.expectancyR()!=null&&m.profitFactor()!=null&&m.expectancyR().doubleValue()>0&&m.profitFactor().doubleValue()>=1.1&&m.expectancyR().doubleValue()>=b.expectancyR().doubleValue()+(confirm?0:.1)&&trimmed>0&&withoutSymbols>0&&(confirm||mm.stoppedWithinThree()/(double)Math.max(1,mm.completed())<=bm.stoppedWithinThree()/(double)Math.max(1,bm.completed()));
    report.add(name+"_ROBUSTNESS months="+months+" max_symbol_share="+share+" trim_best_expectancy="+trimmed+" remove_top2_symbols_expectancy="+withoutSymbols+" fill_reduction="+(1-m.filledTrades()/(double)Math.max(1,b.filledTrades()))+" breadth_pass="+breadth+" performance_pass="+performance);report.addAll(BreakoutV4Development.concentration(name,ts));
    BreakoutV4Development.writeTrades(OUT.resolve((confirm?"dev-b-":"dev-a-")+name.toLowerCase()+"-trades.csv"),ts);if(breadth&&performance)accepted.put(name,trimmed);
    if(confirm)report.add("CLASSIFICATION="+(!breadth?"INCONCLUSIVE":performance?"READY_FOR_NEW_FORWARD":"REJECTED"));
   }
   if(!confirm){String pick=accepted.entrySet().stream().sorted(Map.Entry.<String,Double>comparingByValue().reversed().thenComparing(e->e.getKey().equals("HOLD")?0:1)).map(Map.Entry::getKey).findFirst().orElse("NONE");Files.writeString(OUT.resolve("selection.txt"),pick+"\n",StandardOpenOption.CREATE_NEW);Files.writeString(OUT.resolve("candidate-source-lock.txt"),pins,StandardOpenOption.CREATE_NEW);report.add("SELECTED="+pick);if(pick.equals("NONE"))report.add("CLASSIFICATION="+(anyBreadth?"REJECTED":"INCONCLUSIVE"));}
  }
  BreakoutV4Development.writeTrades(OUT.resolve(confirm?"dev-b-baseline-trades.csv":"dev-a-baseline-trades.csv"),baseline);Files.write(OUT.resolve(phase+"-report.txt"),report,StandardOpenOption.CREATE_NEW);report.forEach(System.out::println);
 }
 static String metrics(List<BacktestTrade> ts,int signals,List<BreakoutV4Development.StockRun> runs,List<LocalDate> dates){return BreakoutV4Development.metrics(ts,signals,BreakoutV4Development.mechanics(ts,runs,dates))+" censored_or_invalid="+BacktestMetrics.calculate(ts).censoredOrInvalid()+" trim_best5_mean_r="+trimmed(ts,5);}
 static double trimmed(List<BacktestTrade> ts,int n){return ts.stream().filter(BacktestTrade::completed).sorted(Comparator.comparing(BacktestTrade::realizedR).reversed()).skip(n).mapToDouble(t->t.realizedR().doubleValue()).average().orElse(Double.NaN);}
 static double withoutSymbols(List<BacktestTrade> ts){var sums=new HashMap<String,Double>();ts.stream().filter(BacktestTrade::completed).forEach(t->sums.merge(t.plan().getSymbol(),t.realizedR().doubleValue(),Double::sum));var top=sums.entrySet().stream().sorted(Map.Entry.<String,Double>comparingByValue().reversed().thenComparing(Map.Entry.comparingByKey())).limit(2).map(Map.Entry::getKey).collect(Collectors.toSet());return ts.stream().filter(BacktestTrade::completed).filter(t->!top.contains(t.plan().getSymbol())).mapToDouble(t->t.realizedR().doubleValue()).average().orElse(Double.NaN);}
}
