package com.sree.swingengine.historical.repository;

import com.sree.swingengine.historical.entity.HistoricalDailyPrice;
import org.springframework.data.jpa.repository.JpaRepository;

import java.time.LocalDate;
import java.util.Optional;
import java.util.List;
import java.util.UUID;

public interface HistoricalDailyPriceRepository extends JpaRepository<HistoricalDailyPrice, UUID> {
    List<HistoricalDailyPrice> findBySourceArtifactSourceType(com.sree.swingengine.historical.model.SourceType sourceType);
    boolean existsByTradeDateAndSymbolAndSeries(LocalDate tradeDate, String symbol, String series);
    boolean existsByTradeDateAndIsinAndSeries(LocalDate tradeDate, String isin, String series);
    Optional<HistoricalDailyPrice> findTopBySymbolAndIsinAndSeriesOrderByTradeDateDesc(
            String symbol, String isin, String series);
    Optional<HistoricalDailyPrice> findTopBySymbolAndSeriesOrderByTradeDateDesc(String symbol, String series);
    Optional<HistoricalDailyPrice> findTopByIsinAndSeriesOrderByTradeDateDesc(String isin, String series);
    List<HistoricalDailyPrice> findByTradeDateAndSeries(LocalDate tradeDate, String series);
}
