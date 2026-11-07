package com.sree.swingengine.paper;

import com.sree.swingengine.backtest.BacktestTrade;
import com.sree.swingengine.repository.DailyPriceRepository;
import com.sree.swingengine.repository.StockRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.math.BigDecimal;
import java.time.LocalDate;

@Service
public class PaperPortfolioService {
    public record EntryDecision(boolean accepted,String reason,PaperPosition position) {}
    private static final BigDecimal BPS=new BigDecimal("10000");
    private final PaperPortfolioRepository portfolios;private final PaperPositionRepository positions;
    private final PaperPortfolioLedgerRepository ledger;private final DailyPriceRepository prices;private final StockRepository stocks;
    private final PaperPortfolioSizer sizer;
    public PaperPortfolioService(PaperPortfolioRepository portfolios,PaperPositionRepository positions,PaperPortfolioLedgerRepository ledger,
            DailyPriceRepository prices,StockRepository stocks,PaperPortfolioSizer sizer){
        this.portfolios=portfolios;this.positions=positions;this.ledger=ledger;this.prices=prices;this.stocks=stocks;this.sizer=sizer;
    }

    @Transactional public PaperPortfolio openOrGet(PaperJournal journal,PaperPortfolioPolicy policy){
        var p=portfolios.findByJournalForUpdate(journal).orElseGet(()->portfolios.save(PaperPortfolio.open(journal,policy)));
        requireSamePolicy(p.policy(),policy);return p;
    }

    public record Snapshot(BigDecimal cash, BigDecimal equity, BigDecimal realizedPnl, BigDecimal unrealizedPnl,
                           BigDecimal grossExposure, int openPositions) {}

    @Transactional(readOnly=true) public Snapshot snapshot(PaperJournal journal) {
        var portfolio = portfolios.findByJournal(journal)
                .orElseThrow(() -> new IllegalStateException("Paper portfolio is not initialized"));
        int openPositions = Math.toIntExact(positions.countByPortfolioAndState(portfolio, PaperPosition.State.OPEN));
        return new Snapshot(portfolio.getCash(), portfolio.getEquity(), portfolio.getRealizedPnl(),
                portfolio.getUnrealizedPnl(), portfolio.getGrossExposure(), openPositions);
    }

    @Transactional public EntryDecision recordFill(PaperSignal signal,PaperTrade trade,BacktestTrade result,boolean allowNewPosition){
        var portfolio=locked(signal);var existing=positions.findBySignal(signal);
        if(existing.isPresent()){
            var p=existing.get();if(!p.getEntrySession().equals(result.entryDate())||p.getEntryFill().compareTo(result.entryFillPrice())!=0)
                throw new IllegalStateException("Duplicate fill differs from the immutable portfolio entry");
            return new EntryDecision(true,null,p);
        }
        if(!allowNewPosition)throw new IllegalStateException("Existing filled paper trade has no portfolio ledger position; historical portfolio backfill is prohibited");
        if(positions.countByPortfolioAndState(portfolio,PaperPosition.State.OPEN)>=portfolio.getMaxConcurrentPositions())
            return reject(portfolio,signal,result,"MAX_CONCURRENT_POSITIONS");
        var sized=sizer.size(portfolio,portfolio.policy(),result.entryFillPrice(),signal.getStopLoss(),trade.getFeeBpsPerSide(),trade.getExitSlippageBps());
        if(!sized.accepted())return reject(portfolio,signal,result,sized.rejection());
        var stock=stocks.findBySymbol(signal.getSymbol()).orElseThrow(()->new IllegalStateException("Portfolio stock is missing: "+signal.getSymbol()));
        var qty=BigDecimal.valueOf(sized.quantity());var cost=result.entryFillPrice().multiply(qty);
        var entryFee=cost.multiply(trade.getFeeBpsPerSide()).divide(BPS,8,java.math.RoundingMode.HALF_UP);
        var cashDelta=cost.add(entryFee).negate();
        portfolio.applyPositionImpact(cashDelta,cost,entryFee.negate(),BigDecimal.ZERO);
        var position=positions.save(PaperPosition.open(portfolio,signal,trade,stock,sized.quantity(),result.entryDate(),result.entryFillPrice(),signal.getStopLoss(),cost,entryFee));
        ledger.save(PaperPortfolioLedgerEntry.event(portfolio,signal,PaperPortfolioLedgerEntry.Type.ENTRY,result.entryDate(),
                "ENTRY:"+signal.getId(),qty,result.entryFillPrice(),cashDelta,BigDecimal.ZERO,
                "sizing risk budget="+sized.riskBudget()+", risk/share="+sized.riskPerShare()+", no leverage"));
        return new EntryDecision(true,null,position);
    }

    private EntryDecision reject(PaperPortfolio portfolio,PaperSignal signal,BacktestTrade result,String reason){
        var key="REJECTION:"+signal.getId();if(!ledger.existsByIdempotencyKey(key))ledger.save(PaperPortfolioLedgerEntry.event(portfolio,signal,
                PaperPortfolioLedgerEntry.Type.REJECTION,result.entryDate(),key,BigDecimal.ZERO,result.entryFillPrice(),BigDecimal.ZERO,
                BigDecimal.ZERO,reason));
        return new EntryDecision(false,reason,null);
    }

    @Transactional public void recordHolding(PaperSignal signal,int holdingSessions){
        locked(signal);positions.findBySignal(signal).filter(p->p.getState()==PaperPosition.State.OPEN)
                .ifPresent(p->{p.holding(holdingSessions);positions.save(p);});
    }

    @Transactional public void recordExit(PaperSignal signal,BacktestTrade result){
        var portfolio=locked(signal);var position=positions.findBySignal(signal).orElseThrow(()->new IllegalStateException("Completed paper trade has no portfolio position; no historical backfill is allowed"));
        if(position.getState()==PaperPosition.State.CLOSED){
            if(!result.exitDate().equals(position.getExitSession())||result.exitFillPrice().compareTo(position.getExitFill())!=0)
                throw new IllegalStateException("Duplicate paper exit differs from the immutable portfolio ledger");
            return;
        }
        var qty=position.getQuantity();var proceeds=result.exitFillPrice().multiply(qty);
        var exitFee=proceeds.multiply(position.getTrade().getFeeBpsPerSide()).divide(BPS,8,java.math.RoundingMode.HALF_UP);
        var cashDelta=proceeds.subtract(exitFee);var pnl=proceeds.subtract(exitFee).subtract(position.getEntryCost()).subtract(position.getEntryFee());
        var grossRemoval=position.getMarketValue();var unrealizedRemoval=position.getUnrealizedPnl();
        position.holding(result.holdingSessions());position.close(result.exitDate(),result.exitFillPrice(),exitFee,proceeds);
        positions.save(position);portfolio.applyPositionImpact(cashDelta,grossRemoval.negate(),unrealizedRemoval.negate(),pnl);
        ledger.save(PaperPortfolioLedgerEntry.event(portfolio,signal,PaperPortfolioLedgerEntry.Type.EXIT,result.exitDate(),
                "EXIT:"+signal.getId(),qty,result.exitFillPrice(),cashDelta,pnl,"exit="+result.exitReason()+", net portfolio P&L"));
    }

    @Transactional public void markAtOpen(PaperJournal journal,LocalDate session){mark(journal,session,true);}
    @Transactional public void markToMarket(PaperJournal journal,LocalDate session){mark(journal,session,false);}
    private void mark(PaperJournal journal,LocalDate session,boolean atOpen){
        var portfolio=portfolios.findByJournalForUpdate(journal).orElseThrow(()->new IllegalStateException("Paper portfolio is not initialized"));
        if(portfolio.getLastValuationSession()!=null&&session.isBefore(portfolio.getLastValuationSession()))
            throw new IllegalArgumentException("Portfolio valuation cannot move backward");
        var open=positions.findByPortfolioAndStateOrderById(portfolio,PaperPosition.State.OPEN);BigDecimal gross=BigDecimal.ZERO,unrealized=BigDecimal.ZERO;
        for(var position:open){
            var bar=prices.findByStockAndTradingDate(position.getStock(),session)
                    .orElseThrow(()->new IllegalStateException("Missing current-session price for open paper position "+position.getSymbol()+" on "+session));
            var markPrice=atOpen?bar.getOpen():bar.getClose();
            if(markPrice==null||markPrice.signum()<=0||bar.getLow()==null||bar.getHigh()==null||bar.getLow().signum()<=0||bar.getHigh().compareTo(bar.getLow())<0)
                throw new IllegalStateException("Invalid current-session valuation bar for "+position.getSymbol()+" on "+session);
            position.mark(markPrice,session);position.holding(position.getTrade().getHoldingSessions());positions.save(position);
            gross=gross.add(position.getMarketValue());unrealized=unrealized.add(position.getUnrealizedPnl());
        }
        portfolio.mark(gross,unrealized,session);
        String key="MARK_"+(atOpen?"OPEN":"CLOSE")+":"+portfolio.getId()+":"+session;
        if(!ledger.existsByIdempotencyKey(key))ledger.save(PaperPortfolioLedgerEntry.event(portfolio,null,PaperPortfolioLedgerEntry.Type.MARK,
                session,key,BigDecimal.ZERO,null,BigDecimal.ZERO,BigDecimal.ZERO,(atOpen?"open":"close")+"-price mark; missing bars fail closed"));
    }

    private PaperPortfolio locked(PaperSignal signal){return portfolios.findByJournalForUpdate(signal.getJournal())
            .orElseThrow(()->new IllegalStateException("Paper portfolio is not initialized"));}
    private static void requireSamePolicy(PaperPortfolioPolicy a,PaperPortfolioPolicy b){
        if(a.startingCapital().compareTo(b.startingCapital())!=0||a.riskPercentPerTrade().compareTo(b.riskPercentPerTrade())!=0
                ||a.maxPositionAllocationPercent().compareTo(b.maxPositionAllocationPercent())!=0||a.maxConcurrentPositions()!=b.maxConcurrentPositions()
                ||a.maxGrossExposurePercent().compareTo(b.maxGrossExposurePercent())!=0
                ||(a.maxPositionValue()==null?b.maxPositionValue()!=null:b.maxPositionValue()==null||a.maxPositionValue().compareTo(b.maxPositionValue())!=0))
            throw new IllegalStateException("Paper portfolio risk settings are frozen; create no entry with changed settings");
    }
}
