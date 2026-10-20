package com.sree.swingengine.market.corporate;

import java.time.LocalDate;

public record CorporateAction(String symbol, LocalDate effectiveDate, Type type, String description,
                              String sourceReference, LocalDate retrievedDate) {
    public enum Type { SPLIT, BONUS, RIGHTS, DIVIDEND, DEMERGER, CAPITAL_REDUCTION, OTHER_MECHANICAL }
}
