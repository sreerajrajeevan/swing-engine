import com.sree.swingengine.backtest.data.FrozenResearchDataset;
import com.sree.swingengine.entity.DailyIndicator;
import java.io.*;
import java.nio.file.*;
import java.sql.*;
import java.time.LocalDate;
import java.util.*;
import java.util.zip.GZIPInputStream;

/** Restores the already-frozen V1 indicator bytes after an over-broad historical rebuild. */
class RestoreV1IndicatorsAfter2022 {
 static final Path SNAPSHOT=Path.of("research-data/NSE-RESEARCH-2023PREFIX-V1/development.jsonl.gz");
 static final LocalDate FROM=LocalDate.of(2024,1,1), TO=LocalDate.of(2025,3,27);
 static final String SQL="""
   update daily_indicator set ema20=?,ema50=?,ema200=?,rsi14=?,macd=?,macd_signal=?,macd_histogram=?,
   adx=?,plus_di=?,minus_di=?,atr14=?,bb_upper=?,bb_middle=?,bb_lower=?,stochastick=?,stochasticd=?,
   supertrend=?,supertrend_direction=?,obv=?,mfi=?,volume_sma20=?,relative_volume=?
   where id=? and stock_id=? and trading_date=?
   """;
 public static void main(String[] args)throws Exception{
  if(args.length!=0)throw new IllegalArgumentException("No overrides permitted");
  var properties=new Properties();try(var reader=Files.newBufferedReader(Path.of("src/main/resources/application.properties"))){properties.load(reader);}
  try(var db=DriverManager.getConnection(properties.getProperty("spring.datasource.url"),properties.getProperty("spring.datasource.username"),properties.getProperty("spring.datasource.password"))){
   db.setAutoCommit(false);String protectedBefore=protectedFingerprint(db);int restored=0;
   try(var update=db.prepareStatement(SQL);var reader=new BufferedReader(new InputStreamReader(new GZIPInputStream(Files.newInputStream(SNAPSHOT))))){
    String line;while((line=reader.readLine())!=null){var row=FrozenResearchDataset.mapper().readValue(line,FrozenResearchDataset.HistoryRow.class);Long stockId=row.stock().getId();
     for(var indicator:row.indicators())if(!indicator.getTradingDate().isBefore(FROM)&&!indicator.getTradingDate().isAfter(TO)){
      bind(update,indicator,stockId);update.addBatch();restored++;if(restored%1000==0)update.executeBatch();
     }
    }update.executeBatch();
   }
   if(restored==0)throw new IllegalStateException("No V1 rows restored");
   db.commit();String protectedAfter=protectedFingerprint(db);if(!protectedBefore.equals(protectedAfter))throw new IllegalStateException("Forward/holdout/paper changed");
   int verified=verify(db);if(verified!=restored)throw new IllegalStateException("V1 verification count mismatch");
   System.out.println("V1_INDICATORS_RESTORED="+restored);System.out.println("V1_INDICATORS_EXACTLY_VERIFIED="+verified);System.out.println("PROTECTED_UNCHANGED=true");
  }
 }
 static void bind(PreparedStatement p,DailyIndicator i,Long stockId)throws Exception{
  int n=1;p.setBigDecimal(n++,i.getEma20());p.setBigDecimal(n++,i.getEma50());p.setBigDecimal(n++,i.getEma200());p.setBigDecimal(n++,i.getRsi14());p.setBigDecimal(n++,i.getMacd());p.setBigDecimal(n++,i.getMacdSignal());p.setBigDecimal(n++,i.getMacdHistogram());p.setBigDecimal(n++,i.getAdx());p.setBigDecimal(n++,i.getPlusDi());p.setBigDecimal(n++,i.getMinusDi());p.setBigDecimal(n++,i.getAtr14());p.setBigDecimal(n++,i.getBbUpper());p.setBigDecimal(n++,i.getBbMiddle());p.setBigDecimal(n++,i.getBbLower());p.setBigDecimal(n++,i.getStochasticK());p.setBigDecimal(n++,i.getStochasticD());p.setBigDecimal(n++,i.getSupertrend());p.setString(n++,i.getSupertrendDirection()==null?null:i.getSupertrendDirection().name());p.setBigDecimal(n++,i.getObv());p.setBigDecimal(n++,i.getMfi());p.setBigDecimal(n++,i.getVolumeSma20());p.setBigDecimal(n++,i.getRelativeVolume());p.setLong(n++,i.getId());p.setLong(n++,stockId);p.setObject(n,i.getTradingDate());
 }
 static String protectedFingerprint(Connection db)throws Exception{
  var out=new StringBuilder();for(var table:List.of("paper_journal","paper_signal","paper_trade","daily_price","daily_indicator")){
   String where=table.startsWith("daily_")?" where trading_date>=date '2025-03-28'":"";
   try(var q=db.createStatement();var rows=q.executeQuery("select count(*),md5(coalesce(string_agg(h,',' order by h),'')) from (select md5(row_to_json(t)::text) h from "+table+" t"+where+") x")){rows.next();out.append(table).append('|').append(rows.getLong(1)).append('|').append(rows.getString(2)).append('\n');}
  }return out.toString();
 }
 static int verify(Connection db)throws Exception{
  var current=new HashMap<Long,DailyIndicator>();try(var q=db.prepareStatement("select * from daily_indicator where trading_date between ? and ?")){q.setObject(1,FROM);q.setObject(2,TO);try(var rows=q.executeQuery()){while(rows.next()){var row=FreezeResearchDataset.map(rows,DailyIndicator.class);current.put(row.getId(),row);}}}
  int checked=0;try(var reader=new BufferedReader(new InputStreamReader(new GZIPInputStream(Files.newInputStream(SNAPSHOT))))){String line;while((line=reader.readLine())!=null){var history=FrozenResearchDataset.mapper().readValue(line,FrozenResearchDataset.HistoryRow.class);for(var expected:history.indicators())if(!expected.getTradingDate().isBefore(FROM)&&!expected.getTradingDate().isAfter(TO)){var actual=current.remove(expected.getId());if(actual==null||!same(expected,actual))throw new IllegalStateException("V1 restore mismatch "+expected.getId());checked++;}}}
  if(!current.isEmpty())throw new IllegalStateException("Unexpected V1-period indicator rows");return checked;
 }
 static boolean same(DailyIndicator a,DailyIndicator b){return Objects.equals(a.getTradingDate(),b.getTradingDate())&&eq(a.getEma20(),b.getEma20())&&eq(a.getEma50(),b.getEma50())&&eq(a.getEma200(),b.getEma200())&&eq(a.getRsi14(),b.getRsi14())&&eq(a.getMacd(),b.getMacd())&&eq(a.getMacdSignal(),b.getMacdSignal())&&eq(a.getMacdHistogram(),b.getMacdHistogram())&&eq(a.getAdx(),b.getAdx())&&eq(a.getPlusDi(),b.getPlusDi())&&eq(a.getMinusDi(),b.getMinusDi())&&eq(a.getAtr14(),b.getAtr14())&&eq(a.getBbUpper(),b.getBbUpper())&&eq(a.getBbMiddle(),b.getBbMiddle())&&eq(a.getBbLower(),b.getBbLower())&&eq(a.getStochasticK(),b.getStochasticK())&&eq(a.getStochasticD(),b.getStochasticD())&&eq(a.getSupertrend(),b.getSupertrend())&&a.getSupertrendDirection()==b.getSupertrendDirection()&&eq(a.getObv(),b.getObv())&&eq(a.getMfi(),b.getMfi())&&eq(a.getVolumeSma20(),b.getVolumeSma20())&&eq(a.getRelativeVolume(),b.getRelativeVolume());}
 static boolean eq(java.math.BigDecimal a,java.math.BigDecimal b){return a==null?b==null:b!=null&&a.compareTo(b)==0;}
}
