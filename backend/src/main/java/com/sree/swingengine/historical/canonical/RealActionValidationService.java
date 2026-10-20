package com.sree.swingengine.historical.canonical;
import com.sree.swingengine.historical.importer.PrZipImportService;
import com.sree.swingengine.historical.repository.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.nio.file.*;
import java.util.*;
@Service
public class RealActionValidationService {
 private final PrZipImportService imports;private final CorporateActionCanonicalizer canonicalizer;
 private final HistoricalDailyPriceRepository prices;private final CanonicalCorporateActionRepository actions;private final CorporateActionObservationRepository raw;
 public RealActionValidationService(PrZipImportService imports,CorporateActionCanonicalizer canonicalizer,HistoricalDailyPriceRepository prices,CanonicalCorporateActionRepository actions,CorporateActionObservationRepository raw){this.imports=imports;this.canonicalizer=canonicalizer;this.prices=prices;this.actions=actions;this.raw=raw;}
 @Transactional public String validate(Path directory)throws Exception{
 StringBuilder out=new StringBuilder();var priceRows=prices.findAll();
 out.append("PRICE EVIDENCE: rows=").append(priceRows.size()).append(" sessions=").append(priceRows.stream().map(p->p.getTradeDate()).distinct().sorted().toList()).append('\n');
 try(var files=Files.list(directory)){
 for(var file:files.filter(f->f.getFileName().toString().matches("(?i)PR[0-9]{6}\\.zip")).sorted().toList()){
 var date=PrZipImportService.session(file);
 if(priceRows.stream().noneMatch(p->p.getTradeDate().equals(date))){out.append("SKIPPED ").append(file.getFileName()).append(": no corresponding historical price session\n");continue;}
 out.append(file.getFileName()).append(": ").append(imports.importZip(file)).append('\n');
 }
 }
 var stats=canonicalizer.canonicalize();out.append(stats).append('\n');
 var before=actions.findAll().stream().collect(java.util.stream.Collectors.toMap(a->a.getCanonicalKey(),a->a.getActionId()));
 var rerun=canonicalizer.canonicalize();var after=actions.findAll();
 boolean stable=stats.equals(rerun)&&before.equals(after.stream().collect(java.util.stream.Collectors.toMap(a->a.getCanonicalKey(),a->a.getActionId())));
 out.append("IDEMPOTENT=").append(stable).append('\n');if(!stable)throw new IllegalStateException("Canonical drift");
 out.append("PHASE_3B_GATE=").append(AdjustmentAcceptanceGate.evaluate(after,raw.count())).append('\n');
 out.append("MECHANICAL_ACTIONS=").append(after.stream().filter(a->MechanicalPurposeParser.mechanical(a.getActionType())).count()).append('\n');
 for(var a:after)out.append(a.getSymbol()).append(" exDate=").append(a.getExDate()).append(" firstObserved=").append(a.getFirstObservedSession())
 .append(" type=").append(a.getActionType()).append(" securityId=").append(a.getSecurityId()).append(" reason=").append(a.getResolutionReason())
 .append(" operands=").append(a.getOldFaceValue()).append('/').append(a.getNewFaceValue()).append(" bonus=").append(a.getBonusNewShares()).append(':').append(a.getBonusExistingShares())
 .append(" status=").append(a.getCanonicalStatus()).append(" eligibility=").append(a.getAdjustmentEligibility()).append('\n');
 for(var a:after)for(var c:a.getComponents())out.append("COMPONENT actionId=").append(a.getActionId()).append(" symbol=").append(a.getSymbol()).append(" type=").append(c.getComponentType()).append(" operands=").append(c.getOperandA()).append('/').append(c.getOperandB()).append(" exactPriceFactor=").append(c.exactPriceFactor()).append(" shareMultiplier=").append(c.componentShareMultiplier()).append('\n');
 return out.toString();
 }
}
