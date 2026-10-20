import com.sree.swingengine.SwingEngineApplication;
import com.sree.swingengine.market.integrity.HistoricalIndicatorRebuildService;
import com.sree.swingengine.market.integrity.HistoricalPriceBackfillService;
import com.sree.swingengine.market.integrity.OfficialHistoricalGapImportService;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;

/** Explicit bounded 2024 prefix backfill. It starts no web server, scheduler, scanner, or paper journal. */
class HistoricalPrefixBackfill {
    public static void main(String[] args) {
        boolean indicatorsOnly = args.length > 0 && "indicators-only".equals(args[0]);
        boolean officialGapsOnly = args.length > 0 && "official-gaps".equals(args[0]);
        boolean pricesOnly = args.length > 0 && "prices-only".equals(args[0]);
        try (var context = new SpringApplicationBuilder(SwingEngineApplication.class)
                .web(WebApplicationType.NONE)
                .properties("spring.jpa.show-sql=false", "logging.level.org.hibernate.SQL=INFO",
                        "logging.level.org.hibernate.orm.jdbc.bind=INFO")
                .run("--application.mode=NONE")) {
            HistoricalPriceBackfillService.Result prices = null;
            if (!indicatorsOnly && !officialGapsOnly) {
                prices = context.getBean(HistoricalPriceBackfillService.class).backfill();
                System.out.println("HISTORICAL_PRICE_SUMMARY " + prices);
            }
            if (!indicatorsOnly && !pricesOnly) {
                var official = context.getBean(OfficialHistoricalGapImportService.class).apply();
                System.out.println("HISTORICAL_OFFICIAL_GAP_SUMMARY " + official);
            }
            HistoricalIndicatorRebuildService.Result indicators = null;
            if (!pricesOnly) {
                indicators = context.getBean(HistoricalIndicatorRebuildService.class)
                        .rebuild(HistoricalPriceBackfillService.FROM, HistoricalPriceBackfillService.TO);
                System.out.println("HISTORICAL_INDICATOR_SUMMARY " + indicators);
            }
            if ((prices != null && prices.failed() != 0) || (indicators != null && indicators.failed() != 0))
                throw new IllegalStateException("Historical prefix backfill completed with failures");
        }
    }
}
