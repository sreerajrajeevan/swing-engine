package com.sree.swingengine.market;

import com.sree.swingengine.entity.DailyPrice;
import com.sree.swingengine.entity.Stock;
import com.sree.swingengine.market.client.angel.AngelOneClient;
import com.sree.swingengine.market.client.angel.dto.AngelHistoricalCandleResponse;
import com.sree.swingengine.market.mapper.CandleMapper;
import com.sree.swingengine.market.calendar.NseTradingCalendar;
import com.sree.swingengine.repository.DailyPriceRepository;
import com.sree.swingengine.repository.StockRepository;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import com.sree.swingengine.market.calendar.CompletedNseSessionSelector;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;

@Slf4j
@Service
public class DailyPriceService {

    private final AngelOneClient angelOneClient;
    private final StockRepository stockRepository;
    private final DailyPriceRepository dailyPriceRepository;
    private final CandleMapper candleMapper;
    private final NseTradingCalendar tradingCalendar;
    private final CompletedNseSessionSelector sessionSelector;
    /** Optional bound for a fresh operational database; unset preserves the existing five-year bootstrap. */
    @Value("${marketdata.initial-lookback-days:0}")
    private int initialLookbackDays;
    @Value("${bootstrap.fail-on-refresh-errors:false}")
    private boolean failOnRefreshErrors;

    public DailyPriceService(AngelOneClient angelOneClient, StockRepository stockRepository,
            DailyPriceRepository dailyPriceRepository, CandleMapper candleMapper) {
        this(angelOneClient, stockRepository, dailyPriceRepository, candleMapper, NseTradingCalendar.loadDefault());
    }

    public DailyPriceService(AngelOneClient angelOneClient, StockRepository stockRepository,
            DailyPriceRepository dailyPriceRepository, CandleMapper candleMapper,
            NseTradingCalendar tradingCalendar) {
        this(angelOneClient, stockRepository, dailyPriceRepository, candleMapper, tradingCalendar,
                new CompletedNseSessionSelector(tradingCalendar));
    }

    @Autowired
    public DailyPriceService(AngelOneClient angelOneClient, StockRepository stockRepository,
            DailyPriceRepository dailyPriceRepository, CandleMapper candleMapper,
            NseTradingCalendar tradingCalendar, CompletedNseSessionSelector sessionSelector) {
        this.sessionSelector = sessionSelector;
        this.angelOneClient = angelOneClient;
        this.stockRepository = stockRepository;
        this.dailyPriceRepository = dailyPriceRepository;
        this.candleMapper = candleMapper;
        this.tradingCalendar = tradingCalendar;
    }

    public void loadDailyPrices(boolean fullSync) {

        long startTime = System.currentTimeMillis();

        List<Stock> stocks = stockRepository.findAllByActiveTrue();

        int success = 0;
        int failed = 0;

        for (int i = 0; i < stocks.size(); i++) {

            Stock stock = stocks.get(i);

            log.info("[{}/{}] Syncing {}",
                    i + 1,
                    stocks.size(),
                    stock.getSymbol());

            try {

                LocalDate target = sessionSelector.select(date ->
                        angelOneClient.isDailySessionFinal(stock.getSymbolToken(), date));
                log.info("{} refresh target: {}", stock.getSymbol(), target);
                syncStock(stock, fullSync, target);
                success++;

            } catch (Exception ex) {

                failed++;
                if (failOnRefreshErrors) {
                    log.error("Bootstrap price refresh stopped for {} ({})", stock.getSymbol(), ex.getClass().getSimpleName());
                    throw new IllegalStateException("Bootstrap price refresh stopped for " + stock.getSymbol()
                            + "; successful earlier symbols are append-only and safe to resume.");
                }

                log.error("[{}/{}] Failed to sync {}",
                        i + 1,
                        stocks.size(),
                        stock.getSymbol(),
                        ex);
            }

            if (i < stocks.size() - 1) {
                try {
                    Thread.sleep(1000);
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                    if (failOnRefreshErrors) {
                        throw new IllegalStateException(
                                "Bootstrap price refresh interrupted; successful per-stock writes are append-only and safe to resume.");
                    }
                    log.warn("Sync interrupted.");
                    break;
                }
            }
        }

        long elapsedMillis = System.currentTimeMillis() - startTime;

        long minutes = elapsedMillis / 60000;
        long seconds = (elapsedMillis % 60000) / 1000;

        log.info("====================================");
        log.info("Sync Completed");
        log.info("Success : {}", success);
        log.info("Failed  : {}", failed);
        log.info("Time Taken : {} min {} sec", minutes, seconds);
        log.info("====================================");
    }

    private void syncStock(Stock stock, boolean fullSync, LocalDate toDate) {

        if (stock.getSymbolToken() == null || stock.getSymbolToken().isBlank()) {
            throw new IllegalStateException("Missing symbol token for " + stock.getSymbol());
        }
        LocalDate fromDate;

        if (fullSync) {

            fromDate = toDate.minusYears(2);

        } else {

            Optional<DailyPrice> latestPrice =
                    dailyPriceRepository.findTopByStockOrderByTradingDateDesc(stock);

            if (latestPrice.isPresent()) {
                fromDate = latestPrice.get()
                        .getTradingDate()
                        .plusDays(1);
            } else {
                fromDate = initialLookbackDays > 0
                        ? toDate.minusDays(initialLookbackDays)
                        : toDate.minusYears(5);
            }
        }

        if (fromDate.isAfter(toDate)) {
            log.info("{} is already up to date.", stock.getSymbol());
            return;
        }

        AngelHistoricalCandleResponse response =
                angelOneClient.downloadHistoricalCandles(
                        stock.getSymbolToken(),
                        fromDate,
                        toDate);

        if (response == null || !response.isStatus()) {
            throw new IllegalStateException("Historical candle request failed: "
                    + (response == null ? "null response" : response.getMessage()));
        }
        if (response.getData() == null || response.getData().isEmpty()) {
            if (failOnRefreshErrors) {
                throw new IllegalStateException("No historical candles returned for " + stock.getSymbol());
            }
            log.info("No candles found for {}", stock.getSymbol());
            return;
        }

        List<DailyPrice> prices = response.getData().stream()
                .map(candle -> candleMapper.toEntity(stock, candle))
                .toList();

        // Validate the complete batch before persisting any row. Refuse provider
        // duplicates/out-of-range dates instead of silently accepting partial data.
        var dates = new HashSet<LocalDate>();
        for (DailyPrice price : prices) {
            if (price.getTradingDate().isBefore(fromDate) || price.getTradingDate().isAfter(toDate)
                    || (!price.getTradingDate().isBefore(tradingCalendar.coverageStart())
                        && !tradingCalendar.isTradingSession(price.getTradingDate()))
                    || !dates.add(price.getTradingDate())) {
                throw new IllegalStateException("Duplicate or out-of-range candle date");
            }
            if (price.getOpen().signum() <= 0 || price.getLow().signum() <= 0
                    || price.getHigh().signum() <= 0 || price.getClose().signum() <= 0
                    || price.getLow().compareTo(price.getOpen().min(price.getClose())) > 0
                    || price.getHigh().compareTo(price.getOpen().max(price.getClose())) < 0
                    || price.getVolume() < 0) {
                throw new IllegalStateException("Invalid OHLCV candle on " + price.getTradingDate());
            }
        }
        // Full sync is also append-only: never overwrite or duplicate existing history.
        prices = prices.stream().filter(price -> dailyPriceRepository
                .findByStockAndTradingDate(stock, price.getTradingDate()).isEmpty()).toList();
        dailyPriceRepository.saveAll(prices);

        log.info("{} - Saved {} candles",
                stock.getSymbol(),
                prices.size());
    }
}
