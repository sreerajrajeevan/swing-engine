package com.sree.swingengine.paper;

import com.sree.swingengine.analysis.model.StockAnalysisResult;
import com.sree.swingengine.analysis.planning.TradePlan;
import com.sree.swingengine.analysis.sizing.PositionSizingResult;
import com.sree.swingengine.analysis.strategy.StrategyAnalysisResult.Setup;
import com.sree.swingengine.entity.BaseEntity;
import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import java.math.*;
import java.time.*;
import java.util.Objects;
import static lombok.AccessLevel.PROTECTED;

@Entity
@Table(name="paper_signal",uniqueConstraints=@UniqueConstraint(name="uk_paper_signal_identity",
        columnNames={"strategy_version","symbol","evaluation_date","setup_type"}))
@Getter @NoArgsConstructor(access=PROTECTED)
public class PaperSignal extends BaseEntity {
    @Id @GeneratedValue(strategy=GenerationType.IDENTITY) private Long id;
    @ManyToOne(fetch=FetchType.LAZY,optional=false) @JoinColumn(name="journal_id",nullable=false,updatable=false) private PaperJournal journal;
    @Column(nullable=false,updatable=false,length=20) private String symbol;
    @Column(name="evaluation_date",nullable=false,updatable=false) private LocalDate evaluationDate;
    @Column(name="trading_date",nullable=false,updatable=false) private LocalDate tradingDate;
    @Column(name="source_latest_price_date",nullable=false,updatable=false) private LocalDate sourceLatestPriceDate;
    @Column(name="evaluation_data_final",updatable=false) private Boolean evaluationDataFinal;
    @Enumerated(EnumType.STRING) @Column(name="strategy_version",nullable=false,updatable=false,length=40) private StrategyVersion strategyVersion;
    @Enumerated(EnumType.STRING) @Column(name="setup_type",nullable=false,updatable=false,length=20) private Setup setupType;
    @Column(name="setup_score",nullable=false,updatable=false) private Integer setupScore;
    @Column(name="overall_score",updatable=false) private Double overallScore;
    @Column(name="trend_score",nullable=false,updatable=false) private Integer trendScore;
    @Column(name="momentum_score",nullable=false,updatable=false) private Integer momentumScore;
    @Column(name="volume_score",nullable=false,updatable=false) private Integer volumeScore;
    @Column(name="risk_score",nullable=false,updatable=false) private Integer riskScore;
    @Column(name="risk_status",nullable=false,updatable=false,length=30) private String riskStatus;
    @Enumerated(EnumType.STRING) @Column(name="entry_method",nullable=false,updatable=false,length=40) private TradePlan.EntryMethod entryMethod;
    @Column(name="planned_entry",nullable=false,updatable=false,precision=19,scale=8) private BigDecimal plannedEntry;
    @Column(name="stop_loss",nullable=false,updatable=false,precision=19,scale=8) private BigDecimal stopLoss;
    @Column(name="target_1",nullable=false,updatable=false,precision=19,scale=8) private BigDecimal target1;
    @Column(name="target_2",updatable=false,precision=19,scale=8) private BigDecimal target2;
    @Column(name="risk_per_share",nullable=false,updatable=false,precision=19,scale=8) private BigDecimal riskPerShare;
    @Column(name="reward_risk_1",nullable=false,updatable=false,precision=19,scale=8) private BigDecimal rewardRisk1;
    @Column(name="reward_risk_2",updatable=false,precision=19,scale=8) private BigDecimal rewardRisk2;
    @Lob @Column(name="reasons_json",nullable=false,updatable=false) private String reasonsJson;
    @Lob @Column(name="calculation_breakdown_json",nullable=false,updatable=false) private String calculationBreakdownJson;
    @Column(name="signal_created_at",nullable=false,updatable=false) private Instant signalCreatedAt;
    @Enumerated(EnumType.STRING) @Column(nullable=false,length=30) private PaperSignalStatus status;

    @Column(name="sizing_account_capital",updatable=false,precision=19,scale=4) private BigDecimal sizingAccountCapital;
    @Column(name="sizing_risk_percent",updatable=false,precision=10,scale=4) private BigDecimal sizingRiskPercent;
    @Column(name="sizing_quantity",updatable=false,precision=30,scale=0) private BigDecimal sizingQuantity;
    @Column(name="sizing_max_planned_risk",updatable=false,precision=19,scale=4) private BigDecimal sizingMaxPlannedRisk;
    @Column(name="sizing_actual_planned_risk",updatable=false,precision=19,scale=4) private BigDecimal sizingActualPlannedRisk;
    @Column(name="sizing_exposure",updatable=false,precision=19,scale=4) private BigDecimal sizingExposure;
    @Column(name="sizing_constraint",updatable=false,length=120) private String sizingConstraint;

    public record FrozenSnapshot(StrategyVersion strategyVersion,String symbol,LocalDate evaluationDate,LocalDate tradingDate,
            Setup setup,Integer setupScore,Double overallScore,Integer trendScore,Integer momentumScore,Integer volumeScore,
            Integer riskScore,String riskStatus,TradePlan.EntryMethod entryMethod,BigDecimal entry,BigDecimal stop,
            BigDecimal target1,BigDecimal target2,BigDecimal riskPerShare,BigDecimal rewardRisk1,BigDecimal rewardRisk2,
            String reasonsJson,String calculationBreakdownJson,BigDecimal sizingCapital,BigDecimal sizingRiskPercent,
            BigDecimal sizingQuantity,BigDecimal sizingMaxRisk,BigDecimal sizingActualRisk,BigDecimal sizingExposure,String sizingConstraint,
            Boolean evaluationDataFinal) {}

    public static PaperSignal freeze(PaperJournal journal,StrategyVersion version,StockAnalysisResult a,String reasonsJson,
                                     String breakdownJson,PositionSizingResult sizing,Instant now,boolean evaluationDataFinal){
        Objects.requireNonNull(a);var p=Objects.requireNonNull(a.getTradePlan());
        if(version==null||!version.productionEligible()||journal==null||journal.getStrategyVersion()!=version||p.getStatus()!=TradePlan.Status.ACTIONABLE)
            throw new IllegalArgumentException("Only an actionable production strategy plan can be journaled");
        journal.requireProspective(p.getEvaluationDate());
        if(a.getRisk()==null||a.getRisk().getScore()==null||a.getRisk().getStrength()==null)
            throw new IllegalArgumentException("Risk AVAILABLE snapshot required");
        var x=new PaperSignal();x.journal=Objects.requireNonNull(journal);x.strategyVersion=version;x.symbol=p.getSymbol();
        x.evaluationDate=p.getEvaluationDate();x.tradingDate=p.getTradingDate();x.sourceLatestPriceDate=p.getTradingDate();
        x.evaluationDataFinal=evaluationDataFinal;
        x.setupType=p.getSetup();x.setupScore=p.getSetupScore();x.overallScore=a.getOverall().getFinalScore();
        x.trendScore=a.getTrend().getScore();x.momentumScore=a.getMomentum().getScore();x.volumeScore=a.getVolume().getScore();
        x.riskScore=a.getRisk().getScore();x.riskStatus=a.getRisk().getStrength().name();x.entryMethod=p.getEntryMethod();
        x.plannedEntry=p.getEntryPrice();x.stopLoss=p.getStopLoss();x.target1=p.getTarget1();x.target2=p.getTarget2();
        x.riskPerShare=p.getRiskPerShare();x.rewardRisk1=p.getRewardRisk1();x.rewardRisk2=p.getRewardRisk2();
        x.reasonsJson=Objects.requireNonNull(reasonsJson);x.calculationBreakdownJson=Objects.requireNonNull(breakdownJson);
        x.signalCreatedAt=Objects.requireNonNull(now);x.status=PaperSignalStatus.WAITING_FOR_ENTRY;
        if(sizing!=null&&sizing.getStatus()==PositionSizingResult.Status.SIZED){
            x.sizingAccountCapital=sizing.getProfile().accountCapital();x.sizingRiskPercent=sizing.getConfiguredRiskPercent();
            x.sizingQuantity=new BigDecimal(sizing.getQuantity());x.sizingMaxPlannedRisk=sizing.getMaxAllowedRiskAmount();
            x.sizingActualPlannedRisk=sizing.getActualPlannedRiskAmount();x.sizingExposure=sizing.getPositionValue();
            x.sizingConstraint=sizing.getLimitingConstraints().toString();
        }
        x.validateFrozen();return x;
    }

    public FrozenSnapshot frozenSnapshot(){return new FrozenSnapshot(strategyVersion,symbol,evaluationDate,tradingDate,setupType,setupScore,
            overallScore,trendScore,momentumScore,volumeScore,riskScore,riskStatus,entryMethod,plannedEntry,stopLoss,target1,target2,
            riskPerShare,rewardRisk1,rewardRisk2,reasonsJson,calculationBreakdownJson,sizingAccountCapital,sizingRiskPercent,
            sizingQuantity,sizingMaxPlannedRisk,sizingActualPlannedRisk,sizingExposure,sizingConstraint,evaluationDataFinal);}

    public void transition(PaperSignalStatus next){
        Objects.requireNonNull(next);if(status==next)return;if(status.terminal())throw new IllegalStateException("Terminal paper signal cannot transition");
        boolean allowed=switch(status){
            case SIGNALLED -> next==PaperSignalStatus.WAITING_FOR_ENTRY||next==PaperSignalStatus.CANCELLED||next==PaperSignalStatus.UNAVAILABLE;
            case WAITING_FOR_ENTRY -> next==PaperSignalStatus.FILLED||next==PaperSignalStatus.ENTRY_EXPIRED||next==PaperSignalStatus.CANCELLED||next==PaperSignalStatus.UNAVAILABLE;
            case FILLED -> next==PaperSignalStatus.STOPPED||next==PaperSignalStatus.TARGET_HIT||next==PaperSignalStatus.TIMEOUT||next==PaperSignalStatus.UNAVAILABLE;
            default -> false;
        };
        if(!allowed)throw new IllegalStateException("Invalid paper lifecycle "+status+" -> "+next);status=next;
    }

    private void validateFrozen(){
        if(journal==null||symbol==null||evaluationDate==null||tradingDate==null||sourceLatestPriceDate==null||setupType==null
                ||setupScore==null||trendScore==null||momentumScore==null||volumeScore==null||riskScore==null||riskStatus==null
                ||entryMethod==null||plannedEntry==null||stopLoss==null||target1==null||riskPerShare==null||rewardRisk1==null)
            throw new IllegalArgumentException("Incomplete immutable paper signal snapshot");
    }
}
