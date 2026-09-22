package com.sree.swingengine.analysis.model;

import com.sree.swingengine.analysis.momentum.MomentumAnalysisResult;
import com.sree.swingengine.analysis.overall.OverallScoreResult;
import com.sree.swingengine.analysis.risk.RiskAnalysisResult;
import com.sree.swingengine.analysis.trend.TrendAnalysisResult;
import com.sree.swingengine.analysis.volume.VolumeAnalysisResult;
import com.sree.swingengine.entity.Stock;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class StockAnalysisResult {

    private Stock stock;

    private TrendAnalysisResult trend;

    private MomentumAnalysisResult momentum;

    private VolumeAnalysisResult volume;

    private RiskAnalysisResult risk;

    private OverallScoreResult overall;

    private com.sree.swingengine.analysis.strategy.StrategyAnalysisResult strategy;

    private com.sree.swingengine.analysis.planning.TradePlan tradePlan;

}
