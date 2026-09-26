package com.sree.swingengine.backtest;

import java.math.*;
import java.util.*;

/** Rates are fractions; null means undefined. Profit factor is in R, not portfolio currency. */
public record BacktestMetrics(int signals, int filledTrades, int completedTrades, int unfilledEntries, int expiredEntries,
        int censoredOrInvalid, int wins, int losses, int breakeven, BigDecimal winRate,
        BigDecimal averageWinningR, BigDecimal averageLosingR, BigDecimal expectancyR,
        BigDecimal profitFactor, ProfitFactorStatus profitFactorStatus, BigDecimal averageR,
        BigDecimal medianR, BigDecimal targetHitRate, BigDecimal stopHitRate, BigDecimal timeoutRate,
        BigDecimal averageHoldingSessions, int maxConsecutiveWins, int maxConsecutiveLosses) {
    public enum ProfitFactorStatus { FINITE, NO_LOSSES, NO_COMPLETED_PNL }
    public static BacktestMetrics calculate(List<BacktestTrade> trades) {
        var closed = trades.stream().filter(BacktestTrade::completed)
                .sorted(Comparator.comparing(BacktestTrade::exitDate)
                        .thenComparing(t -> t.plan().getSymbol())
                        .thenComparing(t -> t.plan().getEvaluationDate())).toList();
        int wins=0, losses=0, even=0, ws=0, ls=0, maxW=0, maxL=0, targets=0, stops=0, timeouts=0, holding=0;
        BigDecimal pos=BigDecimal.ZERO, neg=BigDecimal.ZERO;
        var rs = new ArrayList<BigDecimal>();
        for (var t : closed) {
            var r=t.realizedR(); rs.add(r); holding+=t.holdingSessions();
            if (r.signum()>0) { wins++; pos=pos.add(r); ws++; ls=0; }
            else if (r.signum()<0) { losses++; neg=neg.add(r); ls++; ws=0; }
            else { even++; ws=0; ls=0; }
            maxW=Math.max(maxW,ws); maxL=Math.max(maxL,ls);
            switch(t.exitReason()) { case TARGET -> targets++; case STOP -> stops++; case TIMEOUT -> timeouts++; default -> {} }
        }
        rs.sort(BigDecimal::compareTo);
        int n=closed.size();
        BigDecimal median=n==0 ? null : n%2==1 ? rs.get(n/2) : rs.get(n/2-1).add(rs.get(n/2)).divide(BigDecimal.valueOf(2));
        var pf=losses>0 ? ProfitFactorStatus.FINITE : wins>0 ? ProfitFactorStatus.NO_LOSSES : ProfitFactorStatus.NO_COMPLETED_PNL;
        var avg=ratio(pos.add(neg),n);
        return new BacktestMetrics(trades.size(), (int)trades.stream().filter(BacktestTrade::filled).count(), n,
                (int)trades.stream().filter(t -> !t.filled()).count(),
                (int)trades.stream().filter(t -> t.exitReason()==BacktestTrade.ExitReason.ENTRY_EXPIRED).count(),
                (int)trades.stream().filter(t -> !t.completed() && t.exitReason()!=BacktestTrade.ExitReason.ENTRY_EXPIRED).count(),
                wins,losses,even,ratio(BigDecimal.valueOf(wins),n),ratio(pos,wins),ratio(neg,losses),avg,
                losses>0 ? pos.divide(neg.negate(),MathContext.DECIMAL128) : null,pf,avg,median,
                ratio(BigDecimal.valueOf(targets),n),ratio(BigDecimal.valueOf(stops),n),ratio(BigDecimal.valueOf(timeouts),n),
                ratio(BigDecimal.valueOf(holding),n),maxW,maxL);
    }
    private static BigDecimal ratio(BigDecimal a,int n) { return n==0 ? null : a.divide(BigDecimal.valueOf(n),MathContext.DECIMAL128); }
}
