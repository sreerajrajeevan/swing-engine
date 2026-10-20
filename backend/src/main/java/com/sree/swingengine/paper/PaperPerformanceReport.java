package com.sree.swingengine.paper;

import com.sree.swingengine.analysis.strategy.StrategyAnalysisResult.Setup;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

public record PaperPerformanceReport(List<Row> rows) {
    public enum SampleStatus { INSUFFICIENT_SAMPLE, EARLY_SAMPLE, MEANINGFUL_SAMPLE }
    public record Row(StrategyVersion strategyVersion,Setup setup,LocalDate start,LocalDate end,int signals,int fills,
            int completedTrades,int openTrades,int expiredEntries,int wins,int losses,int breakeven,BigDecimal winRate,
            BigDecimal expectancyR,BigDecimal averageWinR,BigDecimal averageLossR,BigDecimal profitFactor,
            BigDecimal stopRate,BigDecimal targetRate,BigDecimal timeoutRate,BigDecimal averageHolding,int distinctSymbols,
            SampleStatus sampleStatus) {}
    public String format(){
        var out=new StringBuilder("PAPER PERFORMANCE REPORT\n");
        for(var r:rows)out.append(r.strategyVersion()).append(' ').append(r.setup()).append(' ')
                .append(r.start()).append("..").append(r.end()).append(" signals=").append(r.signals())
                .append(" fills=").append(r.fills()).append(" completed=").append(r.completedTrades())
                .append(" open=").append(r.openTrades()).append(" expired=").append(r.expiredEntries())
                .append(" W/L/BE=").append(r.wins()).append('/').append(r.losses()).append('/').append(r.breakeven())
                .append(" winRate=").append(r.winRate()).append(" expectancyR=").append(r.expectancyR())
                .append(" avgWinR=").append(r.averageWinR()).append(" avgLossR=").append(r.averageLossR())
                .append(" profitFactor=").append(r.profitFactor())
                .append(" stop/target/timeout=").append(r.stopRate()).append('/').append(r.targetRate())
                .append('/').append(r.timeoutRate()).append(" avgHolding=").append(r.averageHolding())
                .append(" symbols=").append(r.distinctSymbols()).append(" sample=").append(r.sampleStatus()).append('\n');
        return out.toString().strip();
    }
}
