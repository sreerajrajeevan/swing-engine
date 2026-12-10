package com.sree.swingengine.paper;

import com.sree.swingengine.backtest.BacktestTrade;
import com.sree.swingengine.entity.BaseEntity;
import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Objects;
import static lombok.AccessLevel.PROTECTED;

@Entity
@Table(name="paper_trade",uniqueConstraints=@UniqueConstraint(name="uk_paper_trade_signal",columnNames="signal_id"))
@Getter @NoArgsConstructor(access=PROTECTED)
public class PaperTrade extends BaseEntity {
    @Id @GeneratedValue(strategy=GenerationType.IDENTITY) private Long id;
    @OneToOne(fetch=FetchType.LAZY,optional=false) @JoinColumn(name="signal_id",nullable=false,updatable=false) private PaperSignal signal;
    @Column(name="entry_slippage_bps",nullable=false,updatable=false,precision=10,scale=4) private BigDecimal entrySlippageBps;
    @Column(name="exit_slippage_bps",nullable=false,updatable=false,precision=10,scale=4) private BigDecimal exitSlippageBps;
    @Column(name="fee_bps_per_side",nullable=false,updatable=false,precision=10,scale=4) private BigDecimal feeBpsPerSide;
    @Column(name="entry_expiry_sessions",nullable=false,updatable=false) private Integer entryExpirySessions;
    @Column(name="max_holding_sessions",nullable=false,updatable=false) private Integer maxHoldingSessions;
    @Column(name="actual_entry_date") private LocalDate actualEntryDate;
    @Column(name="raw_entry_price",precision=19,scale=8) private BigDecimal rawEntryPrice;
    @Column(name="actual_entry_fill",precision=19,scale=8) private BigDecimal actualEntryFill;
    @Column(name="actual_exit_date") private LocalDate actualExitDate;
    @Column(name="raw_exit_price",precision=19,scale=8) private BigDecimal rawExitPrice;
    @Column(name="actual_exit_fill",precision=19,scale=8) private BigDecimal actualExitFill;
    @Column(name="exit_reason",length=30) private String exitReason;
    @Column(name="holding_sessions",nullable=false) private Integer holdingSessions;
    @Column(name="gross_pnl_per_share",precision=19,scale=8) private BigDecimal grossPnlPerShare;
    @Column(name="net_pnl_per_share",precision=19,scale=8) private BigDecimal netPnlPerShare;
    @Column(name="fees_per_share",precision=19,scale=8) private BigDecimal feesPerShare;
    @Column(name="realized_r",precision=19,scale=10) private BigDecimal realizedR;
    @Column(name="mfe_r",precision=19,scale=10) private BigDecimal mfeR;
    @Column(name="mae_r",precision=19,scale=10) private BigDecimal maeR;
    @Column(name="first_half_r_date") private LocalDate firstHalfRDate;
    @Column(name="daily_ohlc_ambiguous",nullable=false) private boolean dailyOhlcAmbiguous;
    @Column(name="entry_rejected_session") private LocalDate entryRejectedSession;
    @Column(name="entry_rejection_reason",length=1000) private String entryRejectionReason;

    public record Excursion(BigDecimal mfeR,BigDecimal maeR,LocalDate firstHalfRDate,boolean ambiguous) {}

    public static PaperTrade pending(PaperSignal signal,BigDecimal entryBps,BigDecimal exitBps,BigDecimal feeBps,
                                     int expiry,int holding){
        if(signal==null||entryBps==null||exitBps==null||feeBps==null||expiry<1||holding<1)
            throw new IllegalArgumentException("Complete execution assumptions required");
        var t=new PaperTrade();t.signal=signal;t.entrySlippageBps=entryBps;t.exitSlippageBps=exitBps;t.feeBpsPerSide=feeBps;
        t.entryExpirySessions=expiry;t.maxHoldingSessions=holding;t.holdingSessions=0;return t;
    }

    public void apply(BacktestTrade result,Excursion excursion){
        Objects.requireNonNull(result);if(result.filled()){
            freezeOrVerify(actualEntryDate,result.entryDate(),"entry date");freezeOrVerify(rawEntryPrice,result.rawEntryPrice(),"raw entry");
            freezeOrVerify(actualEntryFill,result.entryFillPrice(),"entry fill");
            if(actualEntryDate==null){actualEntryDate=result.entryDate();rawEntryPrice=result.rawEntryPrice();actualEntryFill=result.entryFillPrice();}
        }
        holdingSessions=Math.max(holdingSessions,result.holdingSessions());
        if(excursion!=null){mfeR=max(mfeR,excursion.mfeR());maeR=max(maeR,excursion.maeR());
            if(firstHalfRDate==null)firstHalfRDate=excursion.firstHalfRDate();dailyOhlcAmbiguous|=excursion.ambiguous();}
        if(result.completed()){
            freezeOrVerify(actualExitDate,result.exitDate(),"exit date");freezeOrVerify(rawExitPrice,result.rawExitPrice(),"raw exit");
            freezeOrVerify(actualExitFill,result.exitFillPrice(),"exit fill");freezeOrVerify(exitReason,result.exitReason().name(),"exit reason");
            freezeOrVerify(grossPnlPerShare,result.grossPnlPerShare(),"gross P&L");freezeOrVerify(netPnlPerShare,result.netPnlPerShare(),"net P&L");
            freezeOrVerify(feesPerShare,result.feesPerShare(),"fees");freezeOrVerify(realizedR,result.realizedR(),"realized R");
            if(actualExitDate==null){actualExitDate=result.exitDate();rawExitPrice=result.rawExitPrice();actualExitFill=result.exitFillPrice();
                exitReason=result.exitReason().name();grossPnlPerShare=result.grossPnlPerShare();netPnlPerShare=result.netPnlPerShare();
                feesPerShare=result.feesPerShare();realizedR=result.realizedR();}
        }else if(result.exitReason()==BacktestTrade.ExitReason.ENTRY_EXPIRED)exitReason=result.exitReason().name();
    }
    public void rejectEntry(LocalDate session,String reason){
        if(session==null||reason==null||reason.isBlank())throw new IllegalArgumentException("Rejection session and reason required");
        if(entryRejectionReason!=null){
            if(!Objects.equals(entryRejectedSession,session)||!Objects.equals(entryRejectionReason,reason))
                throw new IllegalStateException("Paper entry rejection is immutable");
            return;
        }
        if(actualEntryDate!=null)throw new IllegalStateException("Cannot reject an already filled paper entry");
        entryRejectedSession=session;entryRejectionReason=reason;
    }
    private static BigDecimal max(BigDecimal a,BigDecimal b){return b==null?a:a==null?b:a.max(b);}
    private static void freezeOrVerify(Object existing,Object incoming,String name){
        boolean unchanged = existing instanceof BigDecimal oldValue && incoming instanceof BigDecimal newValue
                ? oldValue.compareTo(newValue)==0 : Objects.equals(existing,incoming);
        if(existing!=null&&!unchanged)throw new IllegalStateException("Immutable paper "+name+" changed");
    }
}
