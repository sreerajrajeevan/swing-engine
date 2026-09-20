package com.sree.swingengine.market;

import com.sree.swingengine.entity.DailyPrice;
import com.sree.swingengine.entity.Stock;
import com.sree.swingengine.market.client.angel.AngelOneClient;
import com.sree.swingengine.market.client.angel.dto.AngelHistoricalCandleResponse;
import com.sree.swingengine.market.mapper.CandleMapper;
import com.sree.swingengine.repository.DailyPriceRepository;
import com.sree.swingengine.repository.StockRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;

@Slf4j
@Service
@RequiredArgsConstructor
public class DailyPriceService {

    private final AngelOneClient angelOneClient;
    private final StockRepository stockRepository;
    private final DailyPriceRepository dailyPriceRepository;
    private final CandleMapper candleMapper;

    public void loadDailyPrices(boolean fullSync) {

        // Conservatively ingest only prior calendar days in exchange time. The provider
        // supplies the trading calendar (no synthetic weekend/holiday candles).
        LocalDate toDate = LocalDate.now(ZoneId.of("Asia/Kolkata")).minusDays(1);
        long startTime = System.currentTimeMillis();

        List<Stock> stocks = stockRepository.findAll();

        int success = 0;
        int failed = 0;

        for (int i = 0; i < stocks.size(); i++) {

            Stock stock = stocks.get(i);

            log.info("[{}/{}] Syncing {}",
                    i + 1,
                    stocks.size(),
                    stock.getSymbol());

            try {

                syncStock(stock, fullSync, toDate);
                success++;

            } catch (Exception ex) {

                failed++;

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
                fromDate = toDate.minusYears(5);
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