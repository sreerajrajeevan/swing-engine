package com.sree.swingengine.backtest;

import com.sree.swingengine.entity.*;
import com.sree.swingengine.market.indicator.calculator.*;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;

/** Regression for the audit's stored-indicator trust boundary; no database or APIs. */
class HistoricalIndicatorCausalityTest {
    @Test void allPersistedCalculatorFieldsAreInvariantToAppendingAndMutatingFutureBars() {
        var prices=new ArrayList<DailyPrice>();
        for(int k=0;k<300;k++) {
            double close=100+k*.03+Math.sin(k*.43)*2;
            prices.add(DailyPrice.builder().tradingDate(LocalDate.of(2024,1,1).plusDays(k))
                .open(BigDecimal.valueOf(close-.2)).high(BigDecimal.valueOf(close+1.1))
                .low(BigDecimal.valueOf(close-1.2)).close(BigDecimal.valueOf(close)).volume(10000L+k*7).build());
        }
        var prefix=recompute(prices.subList(0,250));var full=recompute(prices);
        for(var key:prefix.keySet())assertThat(full.get(key).subList(0,250)).as(key).isEqualTo(prefix.get(key));
        for(int k=250;k<300;k++) {
            prices.get(k).setOpen(new BigDecimal("501"));prices.get(k).setHigh(new BigDecimal("600"));
            prices.get(k).setLow(new BigDecimal("400"));prices.get(k).setClose(new BigDecimal("550"));
            prices.get(k).setVolume(9999999L);
        }
        var mutated=recompute(prices);
        for(var key:prefix.keySet())assertThat(mutated.get(key).subList(0,250)).as(key).isEqualTo(prefix.get(key));
    }
    static Map<String,List<?>> recompute(List<DailyPrice> p) {
        var c=p.stream().map(DailyPrice::getClose).toList(); var out=new TreeMap<String,List<?>>();
        var ema=new EmaCalculator(); var tr=new TrueRangeCalculator();
        var atr=new AtrCalculator(tr,new WilderSmoothingCalculator());
        out.put("ema20",ema.calculate(c,20));out.put("ema50",ema.calculate(c,50));out.put("ema200",ema.calculate(c,200));
        var rsi=new RsiCalculator().calculate(c,14);out.put("rsi14",rsi);
        var macd=new MacdCalculator(ema).calculate(c);out.put("macd",macd.getMacd());out.put("macdSignal",macd.getSignal());out.put("macdHistogram",macd.getHistogram());
        var adx=new AdxCalculator(tr).calculate(p,14);out.put("adx",adx.getAdx());out.put("plusDi",adx.getPlusDi());out.put("minusDi",adx.getMinusDi());
        out.put("atr14",atr.calculate(p,14));
        var bb=new BollingerBandsCalculator(new RollingStatisticsCalculator()).calculate(c,20);out.put("bbUpper",bb.getUpperBand());out.put("bbMiddle",bb.getMiddleBand());out.put("bbLower",bb.getLowerBand());
        var stoch=new StochasticRsiCalculator(new RollingStatisticsCalculator()).calculate(rsi,14,14,3,3);out.put("stochasticK",stoch.getK());out.put("stochasticD",stoch.getD());
        // Suppress the existing calculator's verbose diagnostics in this single-threaded audit only.
        var stdout=System.out;
        try(var quiet=new java.io.PrintStream(java.io.OutputStream.nullOutputStream())) {
            System.setOut(quiet);var st=new SupertrendCalculator(atr).calculate(p,14,BigDecimal.valueOf(3));
            out.put("supertrend",st.getSupertrend());out.put("supertrendDirection",st.getDirection());
        } finally {System.setOut(stdout);}
        out.put("obv",new ObvCalculator().calculate(p));out.put("mfi",new MfiCalculator().calculate(p,14));
        var volume=new VolumeSmaCalculator().calculate(p,20);out.put("volumeSma20",volume);out.put("relativeVolume",new RelativeVolumeCalculator().calculate(p,volume));
        return out;
    }
}
