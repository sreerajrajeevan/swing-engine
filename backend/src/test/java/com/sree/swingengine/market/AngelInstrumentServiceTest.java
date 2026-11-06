package com.sree.swingengine.market;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sree.swingengine.entity.Stock;
import com.sree.swingengine.market.client.angel.AngelOneClient;
import com.sree.swingengine.repository.StockRepository;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.*;

class AngelInstrumentServiceTest {
    @Test
    void bootstrapResumeFillsMissingTokensButPreservesExistingTokens() throws Exception {
        AngelOneClient client = mock(AngelOneClient.class);
        StockRepository repository = mock(StockRepository.class);
        Stock existing = Stock.builder().symbol("RELIANCE").symbolToken("existing-token").build();
        Stock missing = Stock.builder().symbol("TCS").build();
        when(client.downloadInstrumentMaster()).thenReturn("[" +
                "{\"exch_seg\":\"NSE\",\"symbol\":\"RELIANCE-EQ\",\"token\":\"replacement-token\"}," +
                "{\"exch_seg\":\"NSE\",\"symbol\":\"TCS-EQ\",\"token\":\"12345\"}]");
        when(repository.findAll()).thenReturn(List.of(existing, missing));
        AngelInstrumentService service = new AngelInstrumentService(client, new ObjectMapper(), repository);
        ReflectionTestUtils.setField(service, "appendOnly", true);

        service.syncSymbolTokens();

        assertEquals("existing-token", existing.getSymbolToken());
        assertEquals("12345", missing.getSymbolToken());
        verify(repository).saveAll(argThat(rows -> {
            var iterator = rows.iterator();
            return iterator.hasNext() && iterator.next() == missing && !iterator.hasNext();
        }));
    }
    @Test
    void explicitlyExcludedSymbolsBecomeInactiveAndValidEquitiesRemainActive() throws Exception {
        AngelOneClient client = mock(AngelOneClient.class);
        StockRepository repository = mock(StockRepository.class);
        Stock bagmane = Stock.builder().symbol("BAGMANE").build();
        Stock valid = Stock.builder().symbol("RELIANCE").build();
        when(client.downloadInstrumentMaster()).thenReturn("["
                + "{\"exch_seg\":\"NSE\",\"symbol\":\"RELIANCE-EQ\",\"token\":\"2885\"}]");
        when(repository.findAll()).thenReturn(List.of(bagmane, valid));
        AngelInstrumentService service = new AngelInstrumentService(client, new ObjectMapper(), repository);
        ReflectionTestUtils.setField(service, "appendOnly", true);
        ReflectionTestUtils.setField(service, "excludedSymbols", "BAGMANE");

        service.syncSymbolTokens();

        assertEquals(false, bagmane.getActive());
        assertEquals("2885", valid.getSymbolToken());
        assertEquals(true, valid.getActive());
        verify(repository).saveAll(argThat(rows -> {\n            var iterator = rows.iterator();\n            return iterator.hasNext() && iterator.next() != null && iterator.hasNext() && iterator.next() != null && !iterator.hasNext();\n        }));
    }

    @Test
    void unknownActiveStockWithoutAngelMappingFailsBeforeSaving() throws Exception {
        AngelOneClient client = mock(AngelOneClient.class);
        StockRepository repository = mock(StockRepository.class);
        Stock unmapped = Stock.builder().symbol("UNMAPPED").build();
        when(client.downloadInstrumentMaster()).thenReturn("[]");
        when(repository.findAll()).thenReturn(List.of(unmapped));
        AngelInstrumentService service = new AngelInstrumentService(client, new ObjectMapper(), repository);

        var error = org.junit.jupiter.api.Assertions.assertThrows(IllegalStateException.class,
                service::syncSymbolTokens);

        org.junit.jupiter.api.Assertions.assertTrue(error.getMessage().contains("UNMAPPED"));
        verify(repository, never()).saveAll(any());
    }

}
