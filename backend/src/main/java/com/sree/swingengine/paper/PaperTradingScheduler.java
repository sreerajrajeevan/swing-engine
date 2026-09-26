package com.sree.swingengine.paper;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Slf4j @Component @RequiredArgsConstructor
@ConditionalOnProperty(prefix="paper.trading",name={"enabled","schedule-enabled"},havingValue="true")
public class PaperTradingScheduler {
    private final PaperDailyOrchestrator orchestrator;
    @Scheduled(cron="${paper.trading.cron:0 15 18 * * MON-FRI}",zone="Asia/Kolkata")
    public void run(){try{orchestrator.runDaily();}catch(RuntimeException e){log.error("Paper trading daily run failed; prior journal records remain intact",e);}}
}
