package com.sree.swingengine.backtest.diagnostics;

import org.junit.jupiter.api.Test;
import java.time.LocalDate;
import java.util.List;
import static org.assertj.core.api.Assertions.*;

class DiagnosticStatisticsTest {
    @Test void bucketsAndWinnerLoserStatisticsAreDeterministic() {
        var rows=List.of(row(.9,1),row(1.0,-1),row(1.19,2),row(1.2,-.5),row(2.0,0));
        var scheme=new DiagnosticStatistics.BucketScheme(List.of(1.0,1.2),List.of("<1","1-1.2",">=1.2"));
        var first=DiagnosticStatistics.buckets(rows,DiagnosticTrade.SignalFeatures::relativeVolume,scheme);
        assertThat(first).isEqualTo(DiagnosticStatistics.buckets(rows.reversed(),DiagnosticTrade.SignalFeatures::relativeVolume,scheme));
        assertThat(first).extracting(DiagnosticStatistics.BucketResult::count).containsExactly(1,2,2);
        assertThat(first.get(1).wins()).isEqualTo(1);assertThat(first.get(1).losses()).isEqualTo(1);
        var comparison=DiagnosticStatistics.compare(rows,DiagnosticTrade.SignalFeatures::relativeVolume);
        assertThat(comparison.winners().count()).isEqualTo(2);assertThat(comparison.losers().count()).isEqualTo(2);
    }

    private DiagnosticTrade row(double value,double r){
        var identity=new DiagnosticTrade.IdentityOutcome("X","BREAKOUT",LocalDate.MIN,LocalDate.MIN,LocalDate.MIN,
                "STOP",r,r>0?DiagnosticTrade.Outcome.WIN:r<0?DiagnosticTrade.Outcome.LOSS:DiagnosticTrade.Outcome.BREAKEVEN,1);
        return new DiagnosticTrade(identity,signal(value),new DiagnosticTrade.OutcomeFeatures(0,0,false,false,false,1,1));
    }
    private DiagnosticTrade.SignalFeatures signal(double rvol){
        return new DiagnosticTrade.SignalFeatures(90,80d,80,70,60,50,true,1d,2d,30d,20d,10d,"BUY","STRONG",
                60d,1d,1d,0d,0d,60d,50d,55d,rvol,rvol,true,true,2d,2d,"STRONG",1d,1d,
                100d,.5d,.5d,1d,.5d,.8d,.1d,.1d,2,1d,null,null,null,null,null,null,null,null,null,
                100d,2d,1d,4d,2d,3d,false);
    }
}
