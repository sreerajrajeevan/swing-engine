package com.sree.swingengine.repository;

import com.sree.swingengine.entity.DailyIndicator;
import com.sree.swingengine.entity.Stock;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

public interface DailyIndicatorRepository extends JpaRepository<DailyIndicator, Long> {

    Optional<DailyIndicator> findByStockAndTradingDate(
            Stock stock,
            LocalDate tradingDate);

    Optional<DailyIndicator> findTopByStockOrderByTradingDateDesc(
            Stock stock);

    List<DailyIndicator> findByStockOrderByTradingDateAsc(
            Stock stock);

    @Query("select max(i.tradingDate) from DailyIndicator i")
    LocalDate findLatestTradingDate();

    long countByTradingDateAfter(LocalDate date);

    @Query(value = "select count(*) from (select stock_id, trading_date from daily_indicator group by stock_id, trading_date having count(*) > 1) duplicates", nativeQuery = true)
    long countDuplicateStockDates();
}
