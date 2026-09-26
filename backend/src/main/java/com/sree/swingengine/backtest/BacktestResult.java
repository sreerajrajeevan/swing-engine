package com.sree.swingengine.backtest;

import com.sree.swingengine.analysis.model.StockAnalysisResult;
import com.sree.swingengine.analysis.strategy.StrategyAnalysisResult.Setup;
import java.time.LocalDate;
import java.util.*;

public record BacktestResult(BacktestConfig config, int stocks, int evaluationDates,
        List<Evaluation> evaluations, List<BacktestTrade> trades, BacktestMetrics combined,
        Map<Setup, BacktestMetrics> bySetup, Map<String, Long> exclusions) {
    public record Evaluation(String symbol, LocalDate date, String status, String reason, StockAnalysisResult analysis) {}
}
