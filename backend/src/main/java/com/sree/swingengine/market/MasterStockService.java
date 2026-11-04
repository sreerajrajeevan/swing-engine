package com.sree.swingengine.market;

import com.sree.swingengine.market.dto.StockMasterDto;
import com.sree.swingengine.entity.Stock;
import com.sree.swingengine.market.client.MarketDataClient;
import com.sree.swingengine.repository.StockRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.beans.factory.annotation.Value;

import java.util.List;
import java.util.Optional;

@Service
public class MasterStockService {

    private static final Logger log =
            LoggerFactory.getLogger(MasterStockService.class);
    private final MarketDataClient marketDataClient;
    private final StockRepository stockRepository;
    @Value("${bootstrap.append-only:false}")
    private boolean appendOnly;
    @Value("${bootstrap.fail-on-refresh-errors:false}")
    private boolean failOnRefreshErrors;

    public MasterStockService(MarketDataClient marketDataClient, StockRepository stockRepository) {
        this.marketDataClient = marketDataClient;
        this.stockRepository = stockRepository;
    }
    public void loadNifty500() {

        List<StockMasterDto> stocks = marketDataClient.downloadNifty500();

        if (stocks == null || stocks.isEmpty()) {
            if (failOnRefreshErrors) {
                throw new IllegalStateException("Bootstrap stock-universe response was empty");
            }
            log.warn("Stock-universe response was empty");
            return;
        }
        log.info("Downloaded {} stocks", stocks.size());

        for (StockMasterDto dto : stocks) {
            saveOrUpdate(dto);
        }

        log.info("Successfully imported {} stocks.", stocks.size());

    }
    private void saveOrUpdate(StockMasterDto dto) {

        Optional<Stock> existingStock = stockRepository.findBySymbol(dto.getSymbol());

        if (existingStock.isPresent()) {

            if (appendOnly) {
                return;
            }
            Stock stock = existingStock.get();

            stock.setCompanyName(dto.getCompanyName());
            stock.setIndustry(dto.getIndustry());
            stock.setIsinCode(dto.getIsinCode());
            stock.setNifty500(true);
            stock.setActive(true);

            stockRepository.save(stock);

        } else {

            Stock stock = toEntity(dto);

            stockRepository.save(stock);
        }

    }
    private Stock toEntity(StockMasterDto dto) {

        return Stock.builder()
                .symbol(dto.getSymbol())
                .companyName(dto.getCompanyName())
                .industry(dto.getIndustry())
                .isinCode(dto.getIsinCode())
                .nifty500(true)
                .active(true)
                .build();
    }

}