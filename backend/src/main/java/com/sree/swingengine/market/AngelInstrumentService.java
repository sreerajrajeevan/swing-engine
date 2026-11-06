package com.sree.swingengine.market;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sree.swingengine.entity.Stock;
import com.sree.swingengine.market.client.angel.AngelOneClient;
import com.sree.swingengine.market.client.angel.dto.AngelInstrumentDto;
import com.sree.swingengine.repository.StockRepository;
import jakarta.transaction.Transactional;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.beans.factory.annotation.Value;

import java.util.List;
import java.util.Set;
import java.util.Map;
import java.util.stream.Collectors;

@Slf4j
@Service
@RequiredArgsConstructor
public class AngelInstrumentService {

    private final AngelOneClient angelOneClient;
    private final ObjectMapper objectMapper;
    private final StockRepository stockRepository;
    @Value("${bootstrap.append-only:false}")
    private boolean appendOnly;
    @Value("${bootstrap.marketdata.excluded-symbols:}")
    private String excludedSymbols = "";

    public List<AngelInstrumentDto> getNseEquities() throws JsonProcessingException {

        String json = angelOneClient.downloadInstrumentMaster();

        List<AngelInstrumentDto> instruments = objectMapper.readValue(
                json,
                new TypeReference<List<AngelInstrumentDto>>() {
                });

        log.info("Total instruments: {}", instruments.size());

        return instruments.stream()
                .filter(i -> "NSE".equals(i.getExch_seg()))
                .filter(i -> i.getSymbol() != null)
                .filter(i -> i.getSymbol().endsWith("-EQ"))
                .toList();
    }

    public Map<String, String> getTokenMap() throws JsonProcessingException {

        return getNseEquities().stream()
                .collect(Collectors.toMap(
                        instrument -> instrument.getSymbol().replace("-EQ", ""),
                        AngelInstrumentDto::getToken,
                        (existing, replacement) -> existing
                ));
    }

    @Transactional
    public void syncSymbolTokens() throws JsonProcessingException {

        Map<String, String> tokenMap = getTokenMap();

        Set<String> excluded = java.util.Arrays.stream(excludedSymbols.split(","))
                .map(String::strip)
                .filter(symbol -> !symbol.isEmpty())
                .collect(Collectors.toUnmodifiableSet());
        List<Stock> stocks = stockRepository.findAll();
        List<Stock> changed = new java.util.ArrayList<>();
        List<String> unmappedEligible = new java.util.ArrayList<>();
        List<String> excludedNow = new java.util.ArrayList<>();

        for (Stock stock : stocks) {
            if (excluded.contains(stock.getSymbol())) {
                if (!Boolean.FALSE.equals(stock.getActive())) {
                    stock.setActive(false);
                    changed.add(stock);
                }
                excludedNow.add(stock.getSymbol());
                continue;
            }

            String token = tokenMap.get(stock.getSymbol());
            boolean tokenMissing = stock.getSymbolToken() == null || stock.getSymbolToken().isBlank();
            if (token == null) {
                if (!Boolean.FALSE.equals(stock.getActive())) unmappedEligible.add(stock.getSymbol());
                continue;
            }

            if (tokenMissing || (!appendOnly && !token.equals(stock.getSymbolToken()))) {
                stock.setSymbolToken(token);
                if (tokenMissing) stock.setActive(true);
                changed.add(stock);
            }
        }

        if (!unmappedEligible.isEmpty()) {
            throw new IllegalStateException("Angel One has no exact NSE -EQ mapping for eligible stocks: "
                    + String.join(", ", unmappedEligible));
        }

        if (!changed.isEmpty()) stockRepository.saveAll(changed);
        log.info("Updated {} token/eligibility records; explicitly excluded {} symbols without price history: {}",
                changed.size(), excludedNow.size(), excludedNow);
    }
}