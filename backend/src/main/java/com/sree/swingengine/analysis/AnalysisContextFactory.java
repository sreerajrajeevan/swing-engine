package com.sree.swingengine.analysis;

import com.sree.swingengine.analysis.common.AnalysisContext;
import com.sree.swingengine.entity.DailyIndicator;
import com.sree.swingengine.entity.DailyPrice;
import com.sree.swingengine.entity.Stock;
import com.sree.swingengine.market.calendar.NseTradingCalendar;
import com.sree.swingengine.repository.DailyIndicatorRepository;
import com.sree.swingengine.repository.DailyPriceRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.util.List;
import java.time.LocalDate;
import java.time.ZoneId;

@Component
public class AnalysisContextFactory {

    private final DailyPriceRepository dailyPriceRepository;
    private final DailyIndicatorRepository dailyIndicatorRepository;
    private final NseTradingCalendar calendar;

    public AnalysisContextFactory(DailyPriceRepository prices, DailyIndicatorRepository indicators) {
        this(prices, indicators, NseTradingCalendar.loadDefault());
    }

    @Autowired
    public AnalysisContextFactory(DailyPriceRepository prices, DailyIndicatorRepository indicators,
                                  NseTradingCalendar calendar) {
        this.dailyPriceRepository = prices;
        this.dailyIndicatorRepository = indicators;
        this.calendar = calendar;
    }

    public AnalysisContext build(Stock stock) {

        return build(stock, LocalDate.now(ZoneId.of("Asia/Kolkata")).minusDays(1));
    }

    public LocalDate latestSession(LocalDate asOf) {
        try { return calendar.latestSessionOnOrBefore(asOf); }
        catch (IllegalArgumentException outsideCoverage) { return null; }
    }

    public AnalysisContext build(Stock stock, LocalDate asOf) {
        List<DailyPrice> prices =
                dailyPriceRepository.findByStockOrderByTradingDateAsc(stock).stream()
                        .filter(row -> !row.getTradingDate().isAfter(asOf)).toList();

        List<DailyIndicator> indicators =
                dailyIndicatorRepository.findByStockOrderByTradingDateAsc(stock).stream()
                        .filter(row -> !row.getTradingDate().isAfter(asOf)).toList();

        if (prices.isEmpty()) {
            throw new IllegalStateException(
                    "No DailyPrice found for " + stock.getSymbol());
        }

        if (indicators.isEmpty()) {
            throw new IllegalStateException(
                    "No DailyIndicator found for " + stock.getSymbol());
        }

        return AnalysisContext.builder()
                .stock(stock)
                .currentPrice(prices.get(prices.size() - 1))
                .currentIndicator(indicators.get(indicators.size() - 1))
                .priceHistory(prices)
                .indicatorHistory(indicators)
                .build();
    }
}
