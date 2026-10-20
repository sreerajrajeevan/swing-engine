package com.sree.swingengine.paper;

import com.sree.swingengine.entity.BaseEntity;
import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import java.math.BigDecimal;
import java.time.LocalDate;
import static lombok.AccessLevel.PROTECTED;

@Entity @Table(name="paper_portfolio_ledger",uniqueConstraints=@UniqueConstraint(name="uk_paper_portfolio_ledger_key",columnNames="idempotency_key"))
@Getter @NoArgsConstructor(access=PROTECTED)
public class PaperPortfolioLedgerEntry extends BaseEntity {
    public enum Type { ENTRY, EXIT, MARK, REJECTION }
    @Id @GeneratedValue(strategy=GenerationType.IDENTITY) private Long id;
    @ManyToOne(fetch=FetchType.LAZY,optional=false) @JoinColumn(name="portfolio_id",nullable=false,updatable=false) private PaperPortfolio portfolio;
    @ManyToOne(fetch=FetchType.LAZY) @JoinColumn(name="signal_id",updatable=false) private PaperSignal signal;
    @Enumerated(EnumType.STRING) @Column(nullable=false,length=10,updatable=false) private Type type;
    @Column(name="event_session",nullable=false,updatable=false) private LocalDate eventSession;
    @Column(name="idempotency_key",nullable=false,updatable=false,length=180) private String idempotencyKey;
    @Column(nullable=false,precision=30,scale=0,updatable=false) private BigDecimal quantity;
    @Column(precision=19,scale=8,updatable=false) private BigDecimal price;
    @Column(name="cash_delta",nullable=false,precision=19,scale=4,updatable=false) private BigDecimal cashDelta;
    @Column(name="realized_pnl_delta",nullable=false,precision=19,scale=4,updatable=false) private BigDecimal realizedPnlDelta;
    @Column(name="cash_after",nullable=false,precision=19,scale=4,updatable=false) private BigDecimal cashAfter;
    @Column(name="equity_after",nullable=false,precision=19,scale=4,updatable=false) private BigDecimal equityAfter;
    @Column(name="gross_exposure_after",nullable=false,precision=19,scale=4,updatable=false) private BigDecimal grossExposureAfter;
    @Column(name="details",nullable=false,length=500) private String details;

    static PaperPortfolioLedgerEntry event(PaperPortfolio p,PaperSignal signal,Type type,LocalDate session,String key,
            BigDecimal quantity,BigDecimal price,BigDecimal cashDelta,BigDecimal realizedDelta,String details){
        var e=new PaperPortfolioLedgerEntry();e.portfolio=p;e.signal=signal;e.type=type;e.eventSession=session;e.idempotencyKey=key;
        e.quantity=quantity;e.price=price;e.cashDelta=cashDelta;e.realizedPnlDelta=realizedDelta;e.cashAfter=p.getCash();
        e.equityAfter=p.getEquity();e.grossExposureAfter=p.getGrossExposure();e.details=details;return e;
    }
}
