package com.sree.swingengine.market;

import com.sree.swingengine.entity.Stock;
import com.sree.swingengine.market.client.MarketDataClient;
import com.sree.swingengine.market.dto.StockMasterDto;
import com.sree.swingengine.repository.StockRepository;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.*;

class MasterStockServiceTest {
    @Test
    void bootstrapResumeDoesNotOverwriteExistingStockMetadata() {
        MarketDataClient client = mock(MarketDataClient.class);
        StockRepository repository = mock(StockRepository.class);
        Stock existing = Stock.builder()
                .symbol("RELIANCE")
                .companyName("Stored name")
                .industry("Stored industry")
                .isinCode("STOREDISIN")
                .nifty500(false)
                .active(false)
                .build();
        when(client.downloadNifty500()).thenReturn(List.of(StockMasterDto.builder()
                .symbol("RELIANCE").companyName("New name").industry("New industry").isinCode("NEWISIN").build()));
        when(repository.findBySymbol("RELIANCE")).thenReturn(Optional.of(existing));
        MasterStockService service = new MasterStockService(client, repository);
        ReflectionTestUtils.setField(service, "appendOnly", true);
        ReflectionTestUtils.setField(service, "failOnRefreshErrors", true);

        service.loadNifty500();

        org.junit.jupiter.api.Assertions.assertEquals("Stored name", existing.getCompanyName());
        org.junit.jupiter.api.Assertions.assertEquals("Stored industry", existing.getIndustry());
        org.junit.jupiter.api.Assertions.assertEquals("STOREDISIN", existing.getIsinCode());
        verify(repository, never()).save(existing);
    }

    @Test
    void bootstrapRejectsEmptyUniverseResponse() {
        MarketDataClient client = mock(MarketDataClient.class);
        StockRepository repository = mock(StockRepository.class);
        when(client.downloadNifty500()).thenReturn(List.of());
        MasterStockService service = new MasterStockService(client, repository);
        ReflectionTestUtils.setField(service, "failOnRefreshErrors", true);

        assertThrows(IllegalStateException.class, service::loadNifty500);
        verify(repository, never()).save(any(Stock.class));
    }
}
