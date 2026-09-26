import com.sree.swingengine.market.calendar.NseTradingCalendar;
import com.sree.swingengine.market.calendar.TradingCalendarAudit;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.util.*;

/** Read-only comparison of stored rows with the versioned NSE equity-session calendar. */
class NseCalendarAudit {
    static final LocalDate START=LocalDate.parse("2025-07-01"), END=LocalDate.parse("2026-09-18");
    public static void main(String[] args) throws Exception {
        var properties=new Properties();try(var reader=Files.newBufferedReader(Path.of(args[0]))){properties.load(reader);}
        var union=new TreeSet<LocalDate>();var bySymbol=new TreeMap<String,Set<LocalDate>>();
        var active=new TreeMap<String,Boolean>();var nonSessionRows=new TreeMap<String,List<LocalDate>>();
        var calendar=NseTradingCalendar.loadDefault();
        try(var db=DriverManager.getConnection(properties.getProperty("spring.datasource.url"),
                properties.getProperty("spring.datasource.username"),properties.getProperty("spring.datasource.password"))) {
            db.setReadOnly(true);db.setAutoCommit(false);
            try(var query=db.createStatement();var rows=query.executeQuery("select symbol,active from stocks order by symbol")) {
                while(rows.next()){var symbol=rows.getString(1);active.put(symbol,rows.getBoolean(2));bySymbol.put(symbol,new TreeSet<>());}
            }
            try(var query=db.prepareStatement("select s.symbol,p.trading_date from daily_price p join stocks s on s.id=p.stock_id where p.trading_date between ? and ? order by s.symbol,p.trading_date")) {
                query.setObject(1,START);query.setObject(2,END);
                try(var rows=query.executeQuery()){while(rows.next()){
                    var symbol=rows.getString(1);var date=rows.getObject(2,LocalDate.class);
                    union.add(date);bySymbol.get(symbol).add(date);
                    if(!calendar.isTradingSession(date))nonSessionRows.computeIfAbsent(symbol,k->new ArrayList<>()).add(date);
                }}
            }
            db.rollback();
        }
        var audit=TradingCalendarAudit.audit(calendar,START,END,union,bySymbol);
        System.out.println("CALENDAR_COVERAGE "+calendar.coverageStart()+".."+calendar.coverageEnd());
        System.out.println("VALIDATION expected="+audit.expected().size()+" stored_union="+union.size()
                +" missing_union="+new TreeSet<>(audit.missingUnion())+" extra_union="+new TreeSet<>(audit.extraUnion()));
        System.out.println("NON_SESSION_ROWS count="+nonSessionRows.values().stream().mapToInt(List::size).sum()+" rows="+nonSessionRows);
        System.out.println("WEEKEND_STORED_ROWS "+nonSessionRows.entrySet().stream().flatMap(e->e.getValue().stream()
                .filter(d->d.getDayOfWeek()==DayOfWeek.SATURDAY||d.getDayOfWeek()==DayOfWeek.SUNDAY)
                .map(d->e.getKey()+":"+d)).toList());
        long totalMissing=audit.bySymbol().values().stream().mapToLong(TradingCalendarAudit.SymbolCoverage::missing).sum();
        var missingSymbols=audit.bySymbol().entrySet().stream().filter(e->e.getValue().missing()>0)
                .sorted(Comparator.<Map.Entry<String,TradingCalendarAudit.SymbolCoverage>>comparingInt(e->e.getValue().missing()).reversed()
                        .thenComparing(Map.Entry::getKey)).toList();
        System.out.println("SYMBOL_MISSING total="+totalMissing+" symbols="+missingSymbols.size());
        System.out.println("SYMBOL_MISSING_DETAILS "+missingSymbols);
        var activeTrailing=missingSymbols.stream().filter(e->Boolean.TRUE.equals(active.get(e.getKey()))&&e.getValue().trailingMissing()>0).toList();
        var inactive=active.entrySet().stream().filter(e->!e.getValue()).map(Map.Entry::getKey).toList();
        System.out.println("STALE_OR_SUSPENDED active_with_trailing_missing="+activeTrailing+" inactive="+inactive);
    }
}
