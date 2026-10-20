package com.sree.swingengine.paper;

import com.sree.swingengine.entity.BaseEntity;
import com.sree.swingengine.entity.Stock;
import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import java.math.BigDecimal;
import java.time.LocalDate;
import static lombok.AccessLevel.PROTECTED;

@Entity @Table(name="paper_position",uniqueConstraints=@UniqueConstraint(name="uk_paper_position_signal",columnNames="signal_id"))
@Getter @NoArgsConstructor(access=PROTECTED)
public class PaperPosition extends BaseEntity {
    public enum State { OPEN, CLOSED }
    @Id @GeneratedValue(strategy=GenerationType.IDENTITY) private Long id;
    @ManyToOne(fetch=FetchType.LAZY,optional=false) @JoinColumn(name="portfolio_id",nullable=false,updatable=false) private PaperPortfolio portfolio;
    @OneToOne(fetch=FetchType.LAZY,optional=false) @JoinColumn(name="signal_id",nullable=false,updatable=false) private PaperSignal signal;
    @OneToOne(fetch=FetchType.LAZY,optional=false) @JoinColumn(name="trade_id",nullable=false,updatable=false) private PaperTrade trade;
    @ManyToOne(fetch=FetchType.LAZY,optional=false) @JoinColumn(name="stock_id",nullable=false,updatable=false) private Stock stock;
    @Column(nullable=false,updatable=false,length=20) private String symbol;
    @Column(nullable=false,precision=30,scale=0,updatable=false) private BigDecimal quantity;
    @Column(name="entry_session",nullable=false,updatable=false) private LocalDate entrySession;
    @Column(name="entry_fill",nullable=false,precision=19,scale=8,updatable=false) private BigDecimal entryFill;
    @Column(name="stop_price",nullable=false,precision=19,scale=8,updatable=false) private BigDecimal stopPrice;
    @Column(name="entry_cost",nullable=false,precision=19,scale=4,updatable=false) private BigDecimal entryCost;
    @Column(name="entry_fee",nullable=false,precision=19,scale=4,updatable=false) private BigDecimal entryFee;
    @Column(name="last_mark_price",nullable=false,precision=19,scale=8) private BigDecimal lastMarkPrice;
    @Column(name="market_value",nullable=false,precision=19,scale=4) private BigDecimal marketValue;
    @Column(name="unrealized_pnl",nullable=false,precision=19,scale=4) private BigDecimal unrealizedPnl;
    @Column(name="last_mark_session",nullable=false) private LocalDate lastMarkSession;
    @Column(name="holding_sessions",nullable=false) private Integer holdingSessions;
    @Enumerated(EnumType.STRING) @Column(nullable=false,length=10) private State state;
    @Column(name="exit_session") private LocalDate exitSession;
    @Column(name="exit_fill",precision=19,scale=8) private BigDecimal exitFill;
    @Column(name="realized_pnl",precision=19,scale=4) private BigDecimal realizedPnl;

    static PaperPosition open(PaperPortfolio portfolio,PaperSignal signal,PaperTrade trade,Stock stock,long quantity,
            LocalDate session,BigDecimal fill,BigDecimal stop,BigDecimal cost,BigDecimal fee){
        var p=new PaperPosition();p.portfolio=portfolio;p.signal=signal;p.trade=trade;p.stock=stock;p.symbol=signal.getSymbol();
        p.quantity=BigDecimal.valueOf(quantity);p.entrySession=session;p.entryFill=fill;p.stopPrice=stop;p.entryCost=cost;p.entryFee=fee;
        p.lastMarkPrice=fill;p.marketValue=cost;p.unrealizedPnl=fee.negate();p.lastMarkSession=session;p.holdingSessions=0;p.state=State.OPEN;return p;
    }
    void mark(BigDecimal close,LocalDate session){lastMarkPrice=close;marketValue=close.multiply(quantity);unrealizedPnl=marketValue.subtract(entryCost).subtract(entryFee);lastMarkSession=session;}
    void holding(int value){holdingSessions=Math.max(holdingSessions,value);}
    void close(LocalDate session,BigDecimal fill,BigDecimal exitFee,BigDecimal proceeds){
        if(state==State.CLOSED)return;exitSession=session;exitFill=fill;realizedPnl=proceeds.subtract(exitFee).subtract(entryCost).subtract(entryFee);
        state=State.CLOSED;marketValue=BigDecimal.ZERO;unrealizedPnl=BigDecimal.ZERO;lastMarkSession=session;
    }
}
