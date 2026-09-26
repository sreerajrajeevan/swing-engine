package com.sree.swingengine.backtest;

import com.sree.swingengine.analysis.common.AnalysisContext;
import com.sree.swingengine.entity.*;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.*;
import org.springframework.stereotype.Component;

@Component
public class HistoricalContextBuilder {
    public AnalysisContext build(Stock stock, List<DailyPrice> prices, List<DailyIndicator> indicators,
                                 LocalDate date, int warmup) {
        if (stock == null || prices == null || indicators == null) throw new IllegalArgumentException("Missing history/stock");
        if (prices.stream().anyMatch(x -> x == null || x.getTradingDate() == null)
                || indicators.stream().anyMatch(x -> x == null || x.getTradingDate() == null))
            throw new IllegalArgumentException("Undated history cannot be assigned to a causal prefix");
        // Select BEFORE inspecting values: even corrupt future rows must not change the decision at T.
        var p = prices.stream().filter(x -> x != null && x.getTradingDate() != null
                && !x.getTradingDate().isAfter(date)).sorted(Comparator.comparing(DailyPrice::getTradingDate)).toList();
        var i = indicators.stream().filter(x -> x != null && x.getTradingDate() != null
                && !x.getTradingDate().isAfter(date)).sorted(Comparator.comparing(DailyIndicator::getTradingDate)).toList();
        if (p.size() < warmup) throw new IllegalArgumentException("Insufficient price warmup");
        if (i.isEmpty() || !p.getLast().getTradingDate().equals(date) || !i.getLast().getTradingDate().equals(date))
            throw new IllegalArgumentException("Missing/stale session or aligned indicator");
        if (p.stream().map(DailyPrice::getTradingDate).distinct().count() != p.size()
                || i.stream().map(DailyIndicator::getTradingDate).distinct().count() != i.size()
                || p.stream().anyMatch(x -> !validBar(x)))
            throw new IllegalArgumentException("Invalid/duplicate historical bars");
        var current = i.getLast();
        if (i.size() < 2 || !i.get(i.size()-2).getTradingDate().equals(p.get(p.size()-2).getTradingDate()))
            throw new IllegalArgumentException("Missing previous-session indicator alignment");
        var missing = missingInputs(current);
        if (!missing.isEmpty()) throw new IllegalArgumentException("Current indicator missing/invalid: " + missing);
        missing = missingInputs(i.get(i.size()-2));
        if (!missing.isEmpty()) throw new IllegalArgumentException("Previous indicator missing/invalid: " + missing);
        return AnalysisContext.builder().stock(stock).currentPrice(p.getLast()).currentIndicator(current)
                .priceHistory(p).indicatorHistory(i).build();
    }
    private static List<String> missingInputs(DailyIndicator i) {
        var names = new String[]{"EMA20", "EMA50", "EMA200", "ATR14", "VolumeSMA20", "ADX", "RSI14",
                "MACD", "MACDSignal", "MACDHistogram", "StochasticK", "StochasticD", "MFI", "OBV", "RelativeVolume"};
        var values = new BigDecimal[]{i.getEma20(), i.getEma50(), i.getEma200(), i.getAtr14(), i.getVolumeSma20(),
                i.getAdx(), i.getRsi14(), i.getMacd(), i.getMacdSignal(), i.getMacdHistogram(),
                i.getStochasticK(), i.getStochasticD(), i.getMfi(), i.getObv(), i.getRelativeVolume()};
        var missing = new ArrayList<String>();
        for (int k=0; k<names.length; k++) {
            var value=values[k];
            boolean invalid=value==null || (k<5 && value.signum()<=0);
            if (value!=null && (k==5 || k==6 || k==10 || k==11 || k==12))
                invalid |= value.signum()<0 || value.compareTo(BigDecimal.valueOf(100))>0;
            if (value!=null && k==14) invalid |= value.signum()<0;
            if (invalid) missing.add(names[k]);
        }
        if (i.getSupertrendDirection()==null) missing.add("SupertrendDirection");
        return missing;
    }
    static boolean positive(BigDecimal n) { return n != null && n.signum() > 0; }
    static boolean validBar(DailyPrice p) {
        return p != null && p.getTradingDate() != null && positive(p.getOpen()) && positive(p.getClose())
                && positive(p.getHigh()) && positive(p.getLow()) && p.getHigh().compareTo(p.getLow()) >= 0
                && p.getHigh().compareTo(p.getOpen().max(p.getClose())) >= 0
                && p.getLow().compareTo(p.getOpen().min(p.getClose())) <= 0
                && p.getVolume() != null && p.getVolume() >= 0;
    }
}
