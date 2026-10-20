package com.sree.swingengine.historical.adjustment;
import com.sree.swingengine.historical.repository.*;
import com.sree.swingengine.historical.importer.CmBhavcopyParser;
import com.sree.swingengine.historical.canonical.AdjustmentAcceptanceGate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.nio.file.*;
import java.time.LocalDate;
import java.math.*;
import java.util.*;
@Service
public class RealSplitValidationService {
 private final CanonicalCorporateActionRepository actions;private final HistoricalDailyPriceRepository prices;
 private final CorporateActionObservationRepository raw;private final CmBhavcopyParser parser;
 public RealSplitValidationService(CanonicalCorporateActionRepository actions,HistoricalDailyPriceRepository prices,CorporateActionObservationRepository raw,CmBhavcopyParser parser){this.actions=actions;this.prices=prices;this.raw=raw;this.parser=parser;}
 @Transactional(readOnly=true) public String validate(Path directory)throws Exception{
 var all=actions.findAll();AdjustmentAcceptanceGate.evaluate(all,raw.count()).requirePassed();
 var rows=new ArrayList<CmBhavcopyParser.ParsedRow>();StringBuilder out=new StringBuilder();
 try(var files=Files.list(directory)){for(var file:files.filter(p->p.toString().endsWith(".csv")).sorted().toList()){
 var parsed=parser.parse(parser.probe(file));out.append("SOURCE ").append(file.getFileName()).append(" sha256=").append(parsed.sha256()).append('\n');rows.addAll(parsed.rows());}}
 for(String symbol:List.of("HATHWAY","BANKBARODA")){
 var a=all.stream().filter(x->symbol.equals(x.getSymbol())&&x.getExDate()!=null).findFirst().orElseThrow();
 var factor=AnalyticalSplitSeries.factor(a,a.getExDate()).orElseThrow();
 var identity=prices.findAll().stream().filter(p->symbol.equals(p.getSymbol())&&p.getSecurity().getSecurityId().equals(a.getSecurityId())&&!p.getTradeDate().isAfter(a.getFirstObservedSession())).max(Comparator.comparing(p->p.getTradeDate())).orElseThrow();
 if(!identity.getSecurity().getSecurityId().equals(a.getSecurityId()))throw new IllegalStateException("Identity mismatch "+symbol);
 LocalDate pre=a.getExDate().minusDays(1);var input=new ArrayList<AnalyticalSplitSeries.Price>();
 for(var r:rows)if(symbol.equals(r.symbol())&&"EQ".equals(r.series())&&(r.tradeDate().equals(pre)||r.tradeDate().equals(a.getExDate()))){
 if(!r.isin().equals(identity.getIsin()))throw new IllegalStateException("ISIN mismatch "+symbol);
 input.add(new AnalyticalSplitSeries.Price(a.getSecurityId(),r.tradeDate(),new BigDecimal(r.open()),new BigDecimal(r.high()),new BigDecimal(r.low()),new BigDecimal(r.close()),new BigDecimal(r.prevClose())));}
 if(input.size()!=2)throw new IllegalStateException("Need exactly pre/ex evidence for "+symbol+": "+input.size());
 var rawSeries=AnalyticalSplitSeries.construct(input,all,a.getExDate(),AnalyticalSplitSeries.Mode.RAW);
 var adjusted=AnalyticalSplitSeries.construct(input,all,a.getExDate(),AnalyticalSplitSeries.Mode.ANALYTICAL_ADJUSTED);
 var before=rawSeries.getFirst();var ex=rawSeries.getLast();var adj=adjusted.getFirst();
 out.append(symbol).append(" preDate=").append(pre).append(" preRawClose=").append(before.close()).append(" preAdjustedClose=").append(adj.close())
 .append(" exOHLC=").append(ex.open()).append('/').append(ex.high()).append('/').append(ex.low()).append('/').append(ex.close())
 .append(" exPREVCLOSE=").append(ex.prevClose()).append(" factor=").append(factor.priceFactor()).append(" shareMultiplier=").append(factor.shareMultiplier())
 .append(" rawOpenDiscontinuityPct=").append(pct(ex.open(),before.close())).append(" adjustedOpenDiscontinuityPct=").append(pct(ex.open(),adj.close()))
 .append(" rawCloseDiscontinuityPct=").append(pct(ex.close(),before.close())).append(" adjustedCloseDiscontinuityPct=").append(pct(ex.close(),adj.close())).append('\n');
 if(!ex.equals(adjusted.getLast()))throw new IllegalStateException("Ex-date row changed");
 if(!AnalyticalSplitSeries.construct(input,all,pre,AnalyticalSplitSeries.Mode.RAW).equals(AnalyticalSplitSeries.construct(input,all,pre,AnalyticalSplitSeries.Mode.ANALYTICAL_ADJUSTED)))throw new IllegalStateException("Pre-ex lookahead");
 }
 return out.toString();
 }
 private static BigDecimal pct(BigDecimal price,BigDecimal base){return price.divide(base,MathContext.DECIMAL128).subtract(BigDecimal.ONE).multiply(BigDecimal.valueOf(100));}
}
