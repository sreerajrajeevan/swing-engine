package com.sree.swingengine.market.corporate;

import org.springframework.stereotype.Component;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;

/** Immutable, versioned official-action catalog; loading it repeatedly is idempotent. */
@Component
public class CorporateActionCatalog {
    public static final String RESOURCE = "/market-data/verified-corporate-actions.csv";
    private final Map<String, List<CorporateAction>> bySymbol;

    public CorporateActionCatalog() {
        this(loadResource());
    }

    public CorporateActionCatalog(List<CorporateAction> actions) {
        var grouped = new TreeMap<String, List<CorporateAction>>();
        for (var action : actions) {
            if (action == null || action.symbol() == null || action.symbol().isBlank()
                    || action.effectiveDate() == null || action.type() == null
                    || action.sourceReference() == null || action.sourceReference().isBlank())
                throw new IllegalArgumentException("Complete sourced corporate action required");
            var rows = grouped.computeIfAbsent(action.symbol(), ignored -> new ArrayList<>());
            if (rows.stream().anyMatch(existing -> existing.effectiveDate().equals(action.effectiveDate())))
                throw new IllegalArgumentException("Duplicate action date for " + action.symbol());
            rows.add(action);
        }
        grouped.replaceAll((symbol, rows) -> rows.stream()
                .sorted(Comparator.comparing(CorporateAction::effectiveDate)).toList());
        bySymbol = Map.copyOf(grouped);
    }

    public static CorporateActionCatalog loadDefault() { return new CorporateActionCatalog(loadResource()); }

    public Optional<CorporateAction> verifiedAction(String symbol, LocalDate effectiveDate) {
        if (symbol == null || effectiveDate == null) return Optional.empty();
        return bySymbol.getOrDefault(symbol, List.of()).stream()
                .filter(action -> action.effectiveDate().equals(effectiveDate)).findFirst();
    }

    public Optional<CorporateAction> latestActionOnOrBefore(String symbol, LocalDate date) {
        if (symbol == null || date == null) return Optional.empty();
        return bySymbol.getOrDefault(symbol, List.of()).stream()
                .filter(action -> !action.effectiveDate().isAfter(date)).reduce((first, second) -> second);
    }

    public List<CorporateAction> actions() {
        return bySymbol.values().stream().flatMap(List::stream).sorted(
                Comparator.comparing(CorporateAction::effectiveDate).thenComparing(CorporateAction::symbol)).toList();
    }

    private static List<CorporateAction> loadResource() {
        try (var input = CorporateActionCatalog.class.getResourceAsStream(RESOURCE)) {
            if (input == null) throw new IllegalStateException("Missing corporate-action resource " + RESOURCE);
            try (var reader = new BufferedReader(new InputStreamReader(input))) {
                if (!"symbol,effective_date,action_type,description,source_reference,retrieved_date".equals(reader.readLine()))
                    throw new IllegalStateException("Unexpected corporate-action header");
                var actions = new ArrayList<CorporateAction>(); String line;
                while ((line = reader.readLine()) != null) {
                    if (line.isBlank()) continue;
                    var fields = line.split(",", 6);
                    if (fields.length != 6) throw new IllegalStateException("Malformed corporate-action row: " + line);
                    actions.add(new CorporateAction(fields[0], LocalDate.parse(fields[1]),
                            CorporateAction.Type.valueOf(fields[2]), fields[3], fields[4], LocalDate.parse(fields[5])));
                }
                return actions;
            }
        } catch (IOException e) {
            throw new IllegalStateException("Cannot load corporate-action catalog", e);
        }
    }
}
