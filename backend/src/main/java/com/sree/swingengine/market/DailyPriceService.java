package com.sree.swingengine.market;

import com.sree.swingengine.entity.DailyPrice;
import com.sree.swingengine.entity.Stock;
import com.sree.swingengine.market.calendar.CompletedNseSessionSelector;
import com.sree.swingengine.market.calendar.NseTradingCalendar;
import com.sree.swingengine.market.client.angel.AngelOneClient;
import com.sree.swingengine.market.client.angel.dto.AngelHistoricalCandleResponse;
import com.sree.swingengine.market.mapper.CandleMapper;
import com.sree.swingengine.repository.DailyPriceRepository;
import com.sree.swingengine.repository.StockRepository;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

import java.time.LocalDate;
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
    private final DailyPriceBatchWriter batchWriter;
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

    public DailyPriceService(AngelOneClient angelOneClient, StockRepository stockRepository,
            DailyPriceRepository dailyPriceRepository, CandleMapper candleMapper,
            NseTradingCalendar tradingCalendar, CompletedNseSessionSelector sessionSelector) {
        this(angelOneClient, stockRepository, dailyPriceRepository, candleMapper, tradingCalendar, sessionSelector, null);
    }

    @Autowired
    public DailyPriceService(AngelOneClient angelOneClient, StockRepository stockRepository,
            DailyPriceRepository dailyPriceRepository, CandleMapper candleMapper,
            NseTradingCalendar tradingCalendar, CompletedNseSessionSelector sessionSelector,
            DailyPriceBatchWriter batchWriter) {
        this.sessionSelector = sessionSelector;
        this.angelOneClient = angelOneClient;
        this.stockRepository = stockRepository;
        this.dailyPriceRepository = dailyPriceRepository;
        this.candleMapper = candleMapper;
        this.tradingCalendar = tradingCalendar;
        this.batchWriter = batchWriter;
    }

    public void loadDailyPrices(boolean fullSync) {
        long startTime = System.currentTimeMillis();
        List<Stock> stocks = stockRepository.findAllByActiveTrue();
        if (stocks.isEmpty()) {
            log.info("No active stocks require price refresh.");
            return;
        }

        // Freeze one safe boundary for this whole run. A long bootstrap may cross
        // midnight; symbols processed later must not silently target a newer session.
        final LocalDate target;
        try {
            target = sessionSelector.select(date -> stocks.stream().allMatch(stock ->
                    stock.getSymbolToken() != null && !stock.getSymbolToken().isBlank()
                            && angelOneClient.isDailySessionFinal(stock.getSymbolToken(), date)));
        } catch (RuntimeException failure) {
            throw new IllegalStateException("Cannot select one safe NSE refresh session; no symbols were processed.");
        }
        log.info("Price refresh target fixed for this run: {}", target);

        int success = 0;
        int failed = 0;
        var deferred = new java.util.ArrayList<Stock>();
        for (int i = 0; i < stocks.size(); i++) {
            Stock stock = stocks.get(i);
            log.info("[{}/{}] Syncing {}", i + 1, stocks.size(), stock.getSymbol());
            try {
                syncStock(stock, fullSync, target);
                success++;
            } catch (Exception ex) {
                failed++;
                String stage = ex instanceof RefreshFailure rf ? rf.stage : "CANDLE_VALIDATION_OR_PERSISTENCE";
                String category = safeCategory(ex);
                if (failOnRefreshErrors) {
                    log.error("Bootstrap price refresh stopped for {} (stage={}, category={}, date={}, exception={})",
                            stock.getSymbol(), stage, category,
                            ex instanceof RefreshFailure rf ? rf.date : "n/a", ex.getClass().getSimpleName());
                    String dateContext = ex instanceof RefreshFailure rf && rf.date != null
                            ? ", date=" + rf.date : "";
                    throw new IllegalStateException("Bootstrap price refresh stopped for " + stock.getSymbol()
                            + " at " + stage + " (" + category + dateContext
                            + "); successful earlier symbols are append-only and safe to resume.");
                }
                if (!fullSync && intermittentDenial(ex)) deferred.add(stock);
                log.error("[{}/{}] Failed to sync {} (stage={}, category={}, exception={})",
                        i + 1, stocks.size(), stock.getSymbol(), stage, category, ex.getClass().getSimpleName());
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

        // A partial denial can clear after the initial sweep. Never replay a broad refusal.
        if (!deferred.isEmpty() && deferred.size() <= 60 && success > 0) {
            for (long cooldown : new long[]{15000, 45000}) {
                if (deferred.isEmpty()) break;
                pauseRetry(cooldown);
                var pending = List.copyOf(deferred);
                deferred.clear();
                int recovered = 0;
                for (int i = 0; i < pending.size(); i++) {
                    if (i > 0) pauseRetry(1500);
                    var stock = pending.get(i);
                    try {
                        syncStock(stock, false, target);
                        recovered++;
                        success++;
                        failed--;
                    } catch (Exception ex) {
                        if (intermittentDenial(ex)) deferred.add(stock);
                        log.warn("Candle retry failed for {} category={}", stock.getSymbol(), safeCategory(ex));
                    }
                }
                log.info("Candle recovery through {} attempted={} recovered={} remaining failures={}",
                        target, pending.size(), recovered, failed);
                if (recovered == 0) break;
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

    private static boolean intermittentDenial(Exception ex) {
        return ex instanceof RefreshFailure failure && "FETCH_HISTORICAL_CANDLES".equals(failure.stage)
                && "HTTP_STATUS_403".equals(failure.category)
                && failure.getCause() instanceof RestClientResponseException response
                && (response.getResponseHeaders() == null || !response.getResponseHeaders().containsKey("Retry-After"));
    }

    void pauseRetry(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Candle recovery interrupted", interrupted);
        }
    }

    private void syncStock(Stock stock, boolean fullSync, LocalDate toDate) {
        if (stock.getSymbolToken() == null || stock.getSymbolToken().isBlank()) {
            throw new IllegalStateException("Missing symbol token for " + stock.getSymbol());
        }
        LocalDate fromDate;
        if (fullSync) {
            fromDate = toDate.minusYears(2);
        } else {
            Optional<DailyPrice> latestPrice = dailyPriceRepository.findTopByStockOrderByTradingDateDesc(stock);
            if (latestPrice.isPresent()) {
                fromDate = latestPrice.get().getTradingDate().plusDays(1);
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

        final AngelHistoricalCandleResponse response;
        try {
            response = angelOneClient.downloadHistoricalCandles(stock.getSymbolToken(), fromDate, toDate);
        } catch (RestClientResponseException ex) {
            throw new RefreshFailure("FETCH_HISTORICAL_CANDLES", "HTTP_STATUS_" + ex.getStatusCode().value(), ex);
        } catch (ResourceAccessException ex) {
            throw new RefreshFailure("FETCH_HISTORICAL_CANDLES", "NETWORK_IO_FAILURE", ex);
        } catch (RestClientException ex) {
            throw new RefreshFailure("FETCH_HISTORICAL_CANDLES", "REST_CLIENT_FAILURE", ex);
        }

        if (response == null || !response.isStatus()) {
            throw new RefreshFailure("CANDLE_RESPONSE", "PROVIDER_REJECTED_OR_EMPTY_RESPONSE", (Throwable) null);
        }
        if (response.getData() == null || response.getData().isEmpty()) {
            if (failOnRefreshErrors) {
                throw new RefreshFailure("CANDLE_RESPONSE", "NO_CANDLES_RETURNED", (Throwable) null);
            }
            log.info("No candles found for {}", stock.getSymbol());
            return;
        }

        List<DailyPrice> prices;
        try {
            prices = response.getData().stream()
                    .map(candle -> candleMapper.toEntity(stock, candle))
                    .toList();
        } catch (RuntimeException ex) {
            throw new RefreshFailure("MAP_HISTORICAL_CANDLES", "CANDLE_MAPPING_FAILURE", (Throwable) ex);
        }

        // Validate the complete provider batch before persistence; no synthetic bars.
        var dates = new HashSet<LocalDate>();
        for (DailyPrice price : prices) {
            LocalDate candleDate = price.getTradingDate();
            if (candleDate.isBefore(fromDate) || candleDate.isAfter(toDate)) {
                throw new RefreshFailure("VALIDATE_HISTORICAL_CANDLES",
                        "CANDLE_OUTSIDE_REQUESTED_WINDOW", candleDate);
            }
            if (!candleDate.isBefore(tradingCalendar.coverageStart())
                    && !tradingCalendar.isTradingSession(candleDate)) {
                throw new RefreshFailure("VALIDATE_HISTORICAL_CANDLES",
                        "CANDLE_NOT_IN_CANONICAL_CALENDAR", candleDate);
            }
            if (!dates.add(candleDate)) {
                throw new RefreshFailure("VALIDATE_HISTORICAL_CANDLES",
                        "DUPLICATE_PROVIDER_CANDLE_DATE", candleDate);
            }
            if (price.getOpen().signum() <= 0 || price.getLow().signum() <= 0
                    || price.getHigh().signum() <= 0 || price.getClose().signum() <= 0) {
                throw new RefreshFailure("VALIDATE_HISTORICAL_CANDLES",
                        "NON_POSITIVE_OHLC_PRICE", candleDate);
            }
            if (price.getLow().compareTo(price.getOpen().min(price.getClose())) > 0
                    || price.getHigh().compareTo(price.getOpen().max(price.getClose())) < 0) {
                throw new RefreshFailure("VALIDATE_HISTORICAL_CANDLES",
                        "INCONSISTENT_OHLC_RANGE", candleDate);
            }
            if (price.getVolume() < 0) {
                throw new RefreshFailure("VALIDATE_HISTORICAL_CANDLES",
                        "NEGATIVE_VOLUME", candleDate);
            }
        }

        try {
            if (batchWriter != null) {
                int appended = batchWriter.append(stock, prices);
                log.info("{} - Appended {} of {} validated candles", stock.getSymbol(), appended, prices.size());
            } else {
                // Compatibility for focused unit tests and legacy construction.
                prices = prices.stream().filter(price -> dailyPriceRepository
                        .findByStockAndTradingDate(stock, price.getTradingDate()).isEmpty()).toList();
                dailyPriceRepository.saveAll(prices);
                log.info("{} - Saved {} candles", stock.getSymbol(), prices.size());
            }
        } catch (DataAccessException ex) {
            throw new RefreshFailure("APPEND_PRICE_BATCH", "DATABASE_WRITE_FAILURE", ex);
        }
    }

    private static String safeCategory(Exception ex) {
        if (ex instanceof RefreshFailure rf) return rf.category;
        if (ex instanceof DataAccessException) return "DATABASE_WRITE_FAILURE";
        if (ex instanceof RestClientResponseException response) return "HTTP_STATUS_" + response.getStatusCode().value();
        if (ex instanceof ResourceAccessException) return "NETWORK_IO_FAILURE";
        if (ex instanceof RestClientException) return "REST_CLIENT_FAILURE";
        if (ex instanceof IllegalStateException || ex instanceof IllegalArgumentException) return "DATA_VALIDATION_FAILURE";
        return "UNEXPECTED_FAILURE";
    }

    private static final class RefreshFailure extends RuntimeException {
        private final String stage;
        private final String category;
        private final LocalDate date;

        private RefreshFailure(String stage, String category, Throwable cause) {
            this(stage, category, null, cause);
        }

        private RefreshFailure(String stage, String category, LocalDate date) {
            this(stage, category, date, null);
        }

        private RefreshFailure(String stage, String category, LocalDate date, Throwable cause) {
            super(category, cause);
            this.stage = stage;
            this.category = category;
            this.date = date;
        }
    }
}
