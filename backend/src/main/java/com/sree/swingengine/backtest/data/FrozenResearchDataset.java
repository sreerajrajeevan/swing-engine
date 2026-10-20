package com.sree.swingengine.backtest.data;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sree.swingengine.backtest.BacktestEngine;
import com.sree.swingengine.entity.Stock;
import com.sree.swingengine.entity.DailyPrice;
import com.sree.swingengine.entity.DailyIndicator;
import java.nio.file.*;
import java.time.LocalDate;
import java.security.MessageDigest;
import java.util.*;
import java.util.zip.GZIPInputStream;
import java.io.*;

/** Development-only reader. A caller must pin the manifest hash, never discover/accept a new hash implicitly. */
public final class FrozenResearchDataset {
    private FrozenResearchDataset() {}
    public static final LocalDate START=LocalDate.of(2024,1,4), END=LocalDate.of(2025,3,27);
    public static final String VERSION="NSE-RESEARCH-2023PREFIX-V1";
    public static ObjectMapper mapper(){return new ObjectMapper().findAndRegisterModules();}
    public record HistoryRow(Stock stock,List<DailyPrice> prices,List<DailyIndicator> indicators) {}
    public static String sha256(Path file)throws Exception {
        var digest=MessageDigest.getInstance("SHA-256");
        try(var in=Files.newInputStream(file)){byte[] buf=new byte[65536];int n;while((n=in.read(buf))>=0)digest.update(buf,0,n);}
        return HexFormat.of().formatHex(digest.digest());
    }
    public static void verify(Path root,String pinnedManifestSha,Path repository)throws Exception {
        if(pinnedManifestSha==null||!pinnedManifestSha.matches("[0-9a-f]{64}")
                ||!sha256(root.resolve("manifest.json")).equals(pinnedManifestSha))
            throw new IllegalStateException("Pinned research manifest mismatch");
        var m=mapper().readTree(root.resolve("manifest.json").toFile());
        if(!VERSION.equals(m.path("dataset_id").asText())||!START.toString().equals(m.path("development_start").asText())
                ||!END.toString().equals(m.path("development_end").asText()))throw new IllegalStateException("Dataset boundary/version mismatch");
        for(var it=m.path("snapshot_files").fields();it.hasNext();){var e=it.next();
            if(!sha256(inside(root,e.getKey())).equals(e.getValue().asText()))throw new IllegalStateException("Snapshot drift: "+e.getKey());}
        if(repository!=null)for(var it=m.path("runtime_sources").fields();it.hasNext();){var e=it.next();
            if(!sha256(inside(repository,e.getKey())).equals(e.getValue().asText()))throw new IllegalStateException("Calculation/source drift: "+e.getKey());}
    }
    private static Path inside(Path root,String name)throws IOException {
        var base=root.toRealPath();var path=base.resolve(name).normalize();
        if(!path.startsWith(base)||!path.toRealPath().startsWith(base))throw new IOException("Snapshot path escapes root");
        return path;
    }
    public static List<BacktestEngine.History> loadDevelopment(Path root,String pinnedManifestSha,Path repository)throws Exception {
        verify(root,pinnedManifestSha,repository);
        var result=new ArrayList<BacktestEngine.History>();var symbols=new HashSet<String>();var mapper=mapper();
        try(var reader=new BufferedReader(new InputStreamReader(new GZIPInputStream(Files.newInputStream(root.resolve("development.jsonl.gz"))),java.nio.charset.StandardCharsets.UTF_8))){
            String line;while((line=reader.readLine())!=null){var row=mapper.readValue(line,HistoryRow.class);requireDevelopment(row);
                if(!symbols.add(row.stock().getSymbol()))throw new IllegalStateException("Duplicate snapshot symbol");
                result.add(new BacktestEngine.History(row.stock(),List.copyOf(row.prices()),List.copyOf(row.indicators())));}
        }
        return List.copyOf(result);
    }
    public static void requireDevelopment(HistoryRow row){
        if(row.stock()==null||row.stock().getSymbol()==null||row.prices()==null||row.indicators()==null)throw new IllegalStateException("Incomplete snapshot row");
        var prices=new TreeSet<LocalDate>();for(var p:row.prices()){
            if(p.getTradingDate()==null||p.getTradingDate().isAfter(END)||!prices.add(p.getTradingDate()))throw new IllegalStateException("Future/duplicate development price");}
        var indicators=new TreeSet<LocalDate>();for(var i:row.indicators()){
            if(i.getTradingDate()==null||i.getTradingDate().isAfter(END)||!indicators.add(i.getTradingDate()))throw new IllegalStateException("Future/duplicate development indicator");}
        if(!prices.equals(indicators))throw new IllegalStateException("Unaligned snapshot indicators");
    }
}
