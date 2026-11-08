package com.sree.swingengine.repository;

import com.sree.swingengine.entity.DailyPrice;
import com.sree.swingengine.entity.Stock;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

public interface DailyPriceRepository extends JpaRepository<DailyPrice, Long> {

    Optional<DailyPrice> findTopByTradingDateLessThanEqualOrderByTradingDateDesc(LocalDate date);

    Optional<DailyPrice> findByStockAndTradingDate(Stock stock, LocalDate tradingDate);
    Optional<DailyPrice> findTopByStockOrderByTradingDateDesc(Stock stock);
    List<DailyPrice> findByStockOrderByTradingDateAsc(Stock stock);
    List<DailyPrice> findByStockIdOrderByTradingDateAsc(Long stockId);

    @Query("select max(p.tradingDate) from DailyPrice p")
    LocalDate findLatestTradingDate();

    long countByTradingDateAfter(LocalDate date);

    long countByStockAndTradingDateLessThanEqual(Stock stock, LocalDate date);

    @Query(value = "select count(*) from (select stock_id, trading_date from daily_price group by stock_id, trading_date having count(*) > 1) duplicates", nativeQuery = true)
    long countDuplicateStockDates();

}
