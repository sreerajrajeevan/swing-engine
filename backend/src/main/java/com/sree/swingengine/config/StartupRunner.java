package com.sree.swingengine.config;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.sree.swingengine.analysis.AnalysisService;
import com.sree.swingengine.market.AngelInstrumentService;
import com.sree.swingengine.market.DailyPriceService;
import com.sree.swingengine.market.MasterStockService;
import com.sree.swingengine.market.indicator.IndicatorService;
import com.sree.swingengine.market.session.AngelSessionManager;
import com.sree.swingengine.paper.PaperDailyOrchestrator;
import com.sree.swingengine.paper.PaperPerformanceService;
import com.sree.swingengine.paper.PaperGapReconciliationService;
import com.sree.swingengine.ops.OpsStatusService;
import com.sree.swingengine.ops.PaperConsoleService;
import com.sree.swingengine.ops.ResearchConsoleService;
import com.sree.swingengine.historical.importer.HistoricalImportService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.CommandLineRunner;
import org.springframework.stereotype.Component;

import java.nio.file.Path;

@Component
public class StartupRunner implements CommandLineRunner {
    private final DailyPriceService dailyPriceService;
    private static final Logger log = LoggerFactory.getLogger(StartupRunner.class);
    private final MasterStockService masterStockService;
    private final ApplicationProperties applicationProperties;
    private final AngelSessionManager angelSessionManager;
    private final AngelInstrumentService angelInstrumentService;
    private final IndicatorService indicatorService;
    private final AnalysisService analysisService;
    private final PaperDailyOrchestrator paperDailyOrchestrator;
    private final com.sree.swingengine.paper.PaperTradingService paperTradingService;
    private final PaperPerformanceService paperPerformanceService;
    @org.springframework.beans.factory.annotation.Autowired private PaperGapReconciliationService paperGapReconciliationService;
    private final OpsStatusService opsStatusService;
    private final PaperConsoleService paperConsoleService;
    private final ResearchConsoleService researchConsoleService;
    private final HistoricalImportService historicalImportService;
    @org.springframework.beans.factory.annotation.Autowired private com.sree.swingengine.historical.adjustment.RealSplitValidationService realSplitValidation;
    @org.springframework.beans.factory.annotation.Autowired private com.sree.swingengine.historical.canonical.RealActionValidationService realActionValidation;
    public StartupRunner(ApplicationProperties applicationProperties,
                         MasterStockService masterStockService,
                         DailyPriceService dailyPriceService,
                         AngelSessionManager angelSessionManager,
                         AngelInstrumentService angelInstrumentService,
                         IndicatorService indicatorService,
                         AnalysisService analysisService,
                         PaperDailyOrchestrator paperDailyOrchestrator,
                         com.sree.swingengine.paper.PaperTradingService paperTradingService,
                         PaperPerformanceService paperPerformanceService,
                         OpsStatusService opsStatusService,
                         PaperConsoleService paperConsoleService,
                         ResearchConsoleService researchConsoleService,
                         HistoricalImportService historicalImportService) {
        this.applicationProperties = applicationProperties;
        this.masterStockService = masterStockService;
        this.dailyPriceService = dailyPriceService;
        this.angelSessionManager = angelSessionManager;
        this.angelInstrumentService = angelInstrumentService;
        this.indicatorService = indicatorService;
        this.analysisService = analysisService;
        this.paperDailyOrchestrator = paperDailyOrchestrator;
        this.paperTradingService = paperTradingService;
        this.paperPerformanceService = paperPerformanceService;
        this.opsStatusService = opsStatusService;
        this.paperConsoleService = paperConsoleService;
        this.researchConsoleService = researchConsoleService;
        this.historicalImportService = historicalImportService;
    }

    @Override
    public void run(String... args) {

        switch (applicationProperties.getMode()) {

            case NONE -> log.info("Application started in NONE mode.");

            case LOAD_NIFTY500 -> {
                log.info("Loading Nifty 500...");
                masterStockService.loadNifty500();
            }

            case SMART_API_LOGIN -> {

                String jwt = angelSessionManager.getJwtToken();

                log.info("JWT Token generated successfully.");
                log.info("Token starts with: {}", jwt.substring(0, 20) + "...");
            }

            case SYNC_SYMBOL_TOKENS -> {
                log.info("Syncing Angel One symbol tokens...");
                try {
                    angelInstrumentService.syncSymbolTokens();
                } catch (JsonProcessingException e) {
                    throw new RuntimeException(e);
                }
            }

            case LOAD_DAILY_PRICES -> {
                log.info("Loading Daily Prices...");
                dailyPriceService.loadDailyPrices(false);
            }
            case CALCULATE_INDICATORS -> {

                log.info("Calculating Indicators...");

                indicatorService.calculateIndicators();

            }

            case LOAD_FUNDAMENTALS -> {
                log.info("LOAD_FUNDAMENTALS is not implemented yet.");
            }
            case ANALYZE_STOCKS -> {

                log.info("Analyzing Stocks...");

                analysisService.analyzeStocks();

            }
            case PAPER_TRADING -> paperDailyOrchestrator.runDaily();
            case PAPER_PORTFOLIO_INIT -> {
                var p=paperTradingService.initializePortfolioOnly();
                log.info("BASELINE_V1 paper portfolio initialized: cash={}, equity={}, realizedPnl={}, openPositions={}, grossExposure={}",
                        p.getCash(),p.getEquity(),p.getRealizedPnl(),0,p.getGrossExposure());
            }
            case PAPER_PERFORMANCE -> log.info("\n{}",paperPerformanceService.report().format());
            case PAPER_ACTIVE -> log.info("\n{}", paperConsoleService.active());
            case PAPER_COMPLETED -> log.info("\n{}", paperConsoleService.completed());
            case DATA_REFRESH -> {
                log.info("Running safe completed-session data refresh followed by indicator update...");
                dailyPriceService.loadDailyPrices(false);
                indicatorService.calculateIndicators();
                log.info("\n{}", opsStatusService.integrityReport());
            }
            case DATA_INTEGRITY -> log.info("\n{}", opsStatusService.integrityReport());
            case PAPER_READINESS -> log.info("\n{}", opsStatusService.paperReadinessReport());
            case PAPER_GAP_RECONCILIATION -> log.info("\n{}", paperGapReconciliationService.reconcile());
            case OPS_STATUS -> log.info("\n{}", opsStatusService.snapshot().format());
            case RESEARCH_LIST -> log.info("\n{}", researchConsoleService.list());
            case RESEARCH_RUN -> log.info("\n{}", researchConsoleService.run());
            case HISTORICAL_SPLIT_VALIDATE -> {
                try { log.info("\n{}",realSplitValidation.validate(importPath(args))); } catch(Exception e) { throw new IllegalStateException("Split validation failed",e); }
            }
            case HISTORICAL_ACTION_VALIDATE -> {
                try { log.info("\n{}", realActionValidation.validate(importPath(args))); }
                catch (Exception e) { throw new IllegalStateException("Real action validation failed", e); }
            }
            case HISTORICAL_SEED_IMPORT -> {
                try {
                    java.util.List<String> command=new java.util.ArrayList<>();
                    command.add(System.getenv().getOrDefault("NSEDATA_SEED_PYTHON","python3"));
                    command.add("tools/NsedataSeedImport.py");
                    command.addAll(java.util.Arrays.stream(args).filter(a->a.startsWith("--snapshot=")||a.startsWith("--anchors=")||a.startsWith("--db-properties=")||a.startsWith("--report=")||a.equals("--audit-only")).toList());
                    int exit=new ProcessBuilder(command).inheritIO().start().waitFor();
                    if(exit!=0)throw new IllegalStateException("Third-party seed adapter failed: "+exit);
                } catch(java.io.IOException e){throw new IllegalStateException(e);}
                catch(InterruptedException e){Thread.currentThread().interrupt();throw new IllegalStateException(e);}
            }
            case HISTORICAL_IMPORT -> log.info("\n{}", historicalImportService.importPath(importPath(args)).format());
        }
    }

    private static Path importPath(String[] args) {
        for (int i = 0; i < args.length; i++) {
            if (args[i].startsWith("--path=")) return Path.of(args[i].substring("--path=".length()));
            if ("--path".equals(args[i]) && i + 1 < args.length) return Path.of(args[i + 1]);
        }
        throw new IllegalArgumentException("HISTORICAL_IMPORT requires --path=<file-or-directory>");
    }
}
