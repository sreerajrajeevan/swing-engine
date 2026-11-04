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
}
