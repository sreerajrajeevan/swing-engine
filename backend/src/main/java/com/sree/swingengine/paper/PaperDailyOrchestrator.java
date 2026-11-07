package com.sree.swingengine.paper;

import com.sree.swingengine.market.DailyPriceService;
import com.sree.swingengine.market.calendar.CompletedNseSessionSelector;
import com.sree.swingengine.market.indicator.IndicatorService;
import com.sree.swingengine.ops.OpsStatusService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

@Slf4j @Service
public class PaperDailyOrchestrator {
    private final DailyPriceService prices;private final IndicatorService indicators;private final CompletedNseSessionSelector sessions;
    private final PaperTradingService paper;private final PaperTradingProperties properties;
    private final PaperAutomationGuard safety;private final OpsStatusService status;
    @Autowired
    public PaperDailyOrchestrator(DailyPriceService prices,IndicatorService indicators,CompletedNseSessionSelector sessions,
                                  PaperTradingService paper,PaperTradingProperties properties,
                                  PaperAutomationGuard safety,OpsStatusService status){
        this.prices=prices;this.indicators=indicators;this.sessions=sessions;this.paper=paper;this.properties=properties;
        this.safety=safety;this.status=status;}
    public PaperDailySummary runDaily(){
        if(!properties.isEnabled())throw new IllegalStateException("Paper trading is disabled; set paper.trading.enabled=true explicitly");
        if(properties.getEnabledFromSession()==null)
            throw new IllegalStateException("Set paper.trading.enabled-from-session to the first genuinely prospective NSE session");
        properties.requirePortfolioPolicy();
        safety.requirePreOpenTradingSession();
        // Angel One cannot currently prove same-day finality, so this orchestration fails closed to the prior confirmed session.
        var target=sessions.select(date->false);
        if(target.isBefore(properties.getEnabledFromSession()))
            throw new IllegalStateException("Paper journal is not enabled until "+properties.getEnabledFromSession());
        status.requireRuntimeAccessAndRiskSettings();
        prices.loadDailyPrices(false);indicators.calculateIndicators();
        // The selector's result is a completed, source-safe prior session; store that attestation with each signal.
        safety.requirePreOpenTradingSession();
        safety.requireFreshCompletedSession(target,status.snapshot());
        var summary=paper.processSession(target,true);log.info("\n{}",summary.format());return summary;
    }
}
