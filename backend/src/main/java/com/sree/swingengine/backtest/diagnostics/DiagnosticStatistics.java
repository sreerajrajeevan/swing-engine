package com.sree.swingengine.backtest.diagnostics;

import java.util.*;
import java.util.function.Function;

public final class DiagnosticStatistics {
    private DiagnosticStatistics() {}
    public record Distribution(int count,double mean,double p25,double median,double p75) {}
    public record Comparison(Distribution winners,Distribution losers) {}
    public record BucketScheme(List<Double> upperExclusive,List<String> labels) {
        public BucketScheme { upperExclusive=List.copyOf(upperExclusive);labels=List.copyOf(labels);
            if(labels.size()!=upperExclusive.size()+1)throw new IllegalArgumentException("One label per bucket required");
            for(int i=1;i<upperExclusive.size();i++)if(upperExclusive.get(i)<=upperExclusive.get(i-1))
                throw new IllegalArgumentException("Bucket boundaries must increase"); }
        String label(double value){for(int i=0;i<upperExclusive.size();i++)if(value<upperExclusive.get(i))return labels.get(i);return labels.getLast();}
    }
    public record BucketResult(String bucket,int count,int wins,int losses,double winRate,double expectancyR,Double profitFactor) {}

    public static Comparison compare(List<DiagnosticTrade> rows,Function<DiagnosticTrade.SignalFeatures,Double> feature){
        return new Comparison(distribution(values(rows,feature,DiagnosticTrade.Outcome.WIN)),
                distribution(values(rows,feature,DiagnosticTrade.Outcome.LOSS)));
    }

    public static List<BucketResult> buckets(List<DiagnosticTrade> rows,
            Function<DiagnosticTrade.SignalFeatures,Double> feature,BucketScheme scheme){
        var grouped=new LinkedHashMap<String,List<DiagnosticTrade>>();for(var label:scheme.labels())grouped.put(label,new ArrayList<>());
        for(var row:rows){var value=feature.apply(row.signal());if(value!=null&&Double.isFinite(value))grouped.get(scheme.label(value)).add(row);}
        var result=new ArrayList<BucketResult>();
        for(var entry:grouped.entrySet()){
            int wins=(int)entry.getValue().stream().filter(r->r.identity().classification()==DiagnosticTrade.Outcome.WIN).count();
            int losses=(int)entry.getValue().stream().filter(r->r.identity().classification()==DiagnosticTrade.Outcome.LOSS).count();
            double sum=entry.getValue().stream().mapToDouble(r->r.identity().realizedR()).sum();
            double grossWins=entry.getValue().stream().mapToDouble(r->Math.max(0,r.identity().realizedR())).sum();
            double grossLosses=entry.getValue().stream().mapToDouble(r->Math.max(0,-r.identity().realizedR())).sum();
            int count=entry.getValue().size();
            result.add(new BucketResult(entry.getKey(),count,wins,losses,count==0?Double.NaN:(double)wins/count,
                    count==0?Double.NaN:sum/count,grossLosses==0?null:grossWins/grossLosses));
        }
        return List.copyOf(result);
    }

    private static List<Double> values(List<DiagnosticTrade> rows,Function<DiagnosticTrade.SignalFeatures,Double> feature,
                                       DiagnosticTrade.Outcome outcome){
        return rows.stream().filter(r->r.identity().classification()==outcome).map(r->feature.apply(r.signal()))
                .filter(Objects::nonNull).filter(Double::isFinite).sorted().toList();
    }
    private static Distribution distribution(List<Double> values){
        if(values.isEmpty())return new Distribution(0,Double.NaN,Double.NaN,Double.NaN,Double.NaN);
        return new Distribution(values.size(),values.stream().mapToDouble(Double::doubleValue).average().orElseThrow(),
                percentile(values,.25),percentile(values,.5),percentile(values,.75));
    }
    private static double percentile(List<Double> sorted,double p){
        if(sorted.size()==1)return sorted.getFirst();double index=p*(sorted.size()-1);int low=(int)Math.floor(index),high=(int)Math.ceil(index);
        if(low==high)return sorted.get(low);double fraction=index-low;return sorted.get(low)*(1-fraction)+sorted.get(high)*fraction;
    }
}
