package com.sree.swingengine.market.indicator;

import com.sree.swingengine.entity.DailyIndicator;
import com.sree.swingengine.entity.DailyPrice;
import com.sree.swingengine.entity.Stock;
import com.sree.swingengine.market.enums.TrendDirection;
import com.sree.swingengine.market.indicator.calculator.*;
import com.sree.swingengine.market.indicator.mapper.IndicatorMapper;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/** Pure causal calculation used by the normal producer and authoritative repair path. */
@Component
public class IndicatorHistoryCalculator {
    public List<DailyIndicator> calculate(Stock stock, List<DailyPrice> source) {
        if (stock == null || source == null || source.isEmpty()) throw new IllegalArgumentException("Stock prices required");
        var prices = source.stream().sorted(Comparator.comparing(DailyPrice::getTradingDate)).toList();
        if (prices.stream().map(DailyPrice::getTradingDate).distinct().count() != prices.size())
            throw new IllegalArgumentException("Duplicate price dates");
        var closes = prices.stream().map(DailyPrice::getClose).toList();
        var ema = new EmaCalculator();
        var tr = new TrueRangeCalculator();
        var atrCalculator = new AtrCalculator(tr, new WilderSmoothingCalculator());
        var ema20 = ema.calculate(closes, 20);
        var ema50 = ema.calculate(closes, 50);
        var ema200 = ema.calculate(closes, 200);
        var rsi14 = new RsiCalculator().calculate(closes, 14);
        var stochastic = new StochasticRsiCalculator(new RollingStatisticsCalculator())
                .calculate(rsi14, 14, 14, 3, 3);
        var macd = new MacdCalculator(ema).calculate(closes);
        var adx = new AdxCalculator(tr).calculate(prices, 14);
        var atr = atrCalculator.calculate(prices, 14);
        var bands = new BollingerBandsCalculator(new RollingStatisticsCalculator()).calculate(closes, 20);
        var supertrend = new SupertrendCalculator(atrCalculator).calculate(prices, 14, BigDecimal.valueOf(3));
        var obv = new ObvCalculator().calculate(prices);
        var mfi = new MfiCalculator().calculate(prices, 14);
        var volume = new VolumeSmaCalculator().calculate(prices, 20);
        var relativeVolume = new RelativeVolumeCalculator().calculate(prices, volume);
        var mapper = new IndicatorMapper();
        var result = new ArrayList<DailyIndicator>(prices.size());
        for (int i = 0; i < prices.size(); i++) {
            String direction = supertrend.getDirection().get(i);
            result.add(mapper.toEntity(stock, prices.get(i), ema20.get(i), ema50.get(i), ema200.get(i), rsi14.get(i),
                    macd.getMacd().get(i), macd.getSignal().get(i), macd.getHistogram().get(i), adx.getAdx().get(i),
                    adx.getPlusDi().get(i), adx.getMinusDi().get(i), atr.get(i), bands.getUpperBand().get(i),
                    bands.getMiddleBand().get(i), bands.getLowerBand().get(i), stochastic.getK().get(i),
                    stochastic.getD().get(i), supertrend.getSupertrend().get(i),
                    direction == null ? null : TrendDirection.valueOf(direction), obv.get(i), mfi.get(i),
                    volume.get(i), relativeVolume.get(i)));
        }
        return List.copyOf(result);
    }
}
