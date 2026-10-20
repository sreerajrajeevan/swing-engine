package com.sree.swingengine.paper;

import com.sree.swingengine.entity.BaseEntity;
import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import java.math.BigDecimal;
import java.time.LocalDate;
import static lombok.AccessLevel.PROTECTED;

@Entity @Table(name="paper_portfolio",uniqueConstraints=@UniqueConstraint(name="uk_paper_portfolio_journal",columnNames="journal_id"))
@Getter @NoArgsConstructor(access=PROTECTED)
public class PaperPortfolio extends BaseEntity {
    @Id @GeneratedValue(strategy=GenerationType.IDENTITY) private Long id;
    @OneToOne(fetch=FetchType.LAZY,optional=false) @JoinColumn(name="journal_id",nullable=false,updatable=false) private PaperJournal journal;
    @Column(name="starting_capital",nullable=false,updatable=false,precision=19,scale=4) private BigDecimal startingCapital;
    @Column(nullable=false,precision=19,scale=4) private BigDecimal cash;
    @Column(name="realized_pnl",nullable=false,precision=19,scale=4) private BigDecimal realizedPnl;
    @Column(name="unrealized_pnl",nullable=false,precision=19,scale=4) private BigDecimal unrealizedPnl;
    @Column(nullable=false,precision=19,scale=4) private BigDecimal equity;
    @Column(name="gross_exposure",nullable=false,precision=19,scale=4) private BigDecimal grossExposure;
    @Column(name="risk_percent_per_trade",nullable=false,updatable=false,precision=10,scale=4) private BigDecimal riskPercentPerTrade;
    @Column(name="max_position_allocation_percent",nullable=false,updatable=false,precision=10,scale=4) private BigDecimal maxPositionAllocationPercent;
    @Column(name="max_concurrent_positions",nullable=false,updatable=false) private Integer maxConcurrentPositions;
    @Column(name="max_gross_exposure_percent",nullable=false,updatable=false,precision=10,scale=4) private BigDecimal maxGrossExposurePercent;
    @Column(name="max_position_value",updatable=false,precision=19,scale=4) private BigDecimal maxPositionValue;
    @Column(name="last_valuation_session") private LocalDate lastValuationSession;
    @Version private long version;

    static PaperPortfolio open(PaperJournal journal,PaperPortfolioPolicy policy){
        var p=new PaperPortfolio();p.journal=journal;p.startingCapital=policy.startingCapital();p.cash=policy.startingCapital();
        p.realizedPnl=BigDecimal.ZERO;p.unrealizedPnl=BigDecimal.ZERO;p.equity=policy.startingCapital();p.grossExposure=BigDecimal.ZERO;
        p.riskPercentPerTrade=policy.riskPercentPerTrade();p.maxPositionAllocationPercent=policy.maxPositionAllocationPercent();
        p.maxConcurrentPositions=policy.maxConcurrentPositions();p.maxGrossExposurePercent=policy.maxGrossExposurePercent();p.maxPositionValue=policy.maxPositionValue();return p;
    }
    PaperPortfolioPolicy policy(){return new PaperPortfolioPolicy(startingCapital,riskPercentPerTrade,maxPositionAllocationPercent,maxConcurrentPositions,maxGrossExposurePercent,maxPositionValue);}
    void applyCash(BigDecimal delta){cash=cash.add(delta);if(cash.signum()<0)throw new IllegalStateException("Portfolio cannot use leverage");}
    void applyPositionImpact(BigDecimal cashDelta,BigDecimal grossDelta,BigDecimal unrealizedDelta,BigDecimal realizedDelta){
        applyCash(cashDelta);grossExposure=grossExposure.add(grossDelta);unrealizedPnl=unrealizedPnl.add(unrealizedDelta);
        realizedPnl=realizedPnl.add(realizedDelta);equity=cash.add(grossExposure);
        if(grossExposure.signum()<0||equity.signum()<0)throw new IllegalStateException("Invalid portfolio balance");
    }
    void setRealizedPnl(BigDecimal value){realizedPnl=value;}
    void mark(BigDecimal exposure,BigDecimal unrealized,LocalDate session){
        grossExposure=exposure;unrealizedPnl=unrealized;equity=cash.add(exposure);lastValuationSession=session;
        if(equity.signum()<0)throw new IllegalStateException("Portfolio equity cannot be negative");
    }
}
