package com.sree.swingengine.historical.entity;

import jakarta.persistence.*;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Objects;
import java.util.UUID;

@Entity
@Table(name = "historical_daily_price", uniqueConstraints = {
        @UniqueConstraint(name = "uk_historical_price_symbol_date",
                columnNames = {"trade_date", "symbol", "series"}),
        @UniqueConstraint(name = "uk_historical_price_isin_date",
                columnNames = {"trade_date", "isin", "series"}),
        @UniqueConstraint(name = "uk_historical_price_source_row",
                columnNames = {"source_artifact_id", "source_row_number"})
})
public class HistoricalDailyPrice {
    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "security_id", nullable = false, updatable = false)
    private SecurityIdentity security;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "source_artifact_id", nullable = false, updatable = false)
    private SourceArtifact sourceArtifact;

    @Column(name = "source_row_number", nullable = false, updatable = false)
    private long sourceRowNumber;

    @Column(name = "trade_date", nullable = false, updatable = false)
    private LocalDate tradeDate;

    @Column(nullable = false, length = 64, updatable = false)
    private String symbol;

    @Column(nullable = false, length = 16, updatable = false)
    private String series;

    @Column(nullable = false, length = 64, updatable = false)
    private String isin;

    @Column(nullable = false, precision = 38, scale = 12, updatable = false)
    private BigDecimal open;
    @Column(nullable = false, precision = 38, scale = 12, updatable = false)
    private BigDecimal high;
    @Column(nullable = false, precision = 38, scale = 12, updatable = false)
    private BigDecimal low;
    @Column(nullable = false, precision = 38, scale = 12, updatable = false)
    private BigDecimal close;
    @Column(nullable = true, precision = 38, scale = 12, updatable = false)
    private BigDecimal last;
    @Column(name = "prev_close", nullable = false, precision = 38, scale = 12, updatable = false)
    private BigDecimal prevClose;
    @Column(name = "traded_quantity", nullable = false, updatable = false)
    private long tradedQuantity;
    @Column(name = "traded_value", nullable = false, precision = 38, scale = 12, updatable = false)
    private BigDecimal tradedValue;
    @Column(name = "total_trades", nullable = false, updatable = false)
    private long totalTrades;

    @Lob
    @Column(name = "raw_source_values", nullable = true, updatable = false)
    private String rawSourceValues;

    @Column(name="seed_source_values",columnDefinition="text",updatable=false)
    private String seedSourceValues;
    @Column(name="source_storage_key",columnDefinition="text",updatable=false)
    private String sourceStorageKey;
    public String getSourceStorageKey(){return sourceStorageKey;}
    protected HistoricalDailyPrice() {}

    public HistoricalDailyPrice(SecurityIdentity security, SourceArtifact sourceArtifact, long sourceRowNumber,
                                LocalDate tradeDate, String symbol, String series, String isin,
                                BigDecimal open, BigDecimal high, BigDecimal low, BigDecimal close,
                                BigDecimal last, BigDecimal prevClose, long tradedQuantity,
                                BigDecimal tradedValue, long totalTrades, String rawSourceValues) {
        this.security = Objects.requireNonNull(security, "security");
        this.sourceArtifact = Objects.requireNonNull(sourceArtifact, "sourceArtifact");
        this.sourceRowNumber = sourceRowNumber;
        this.tradeDate = Objects.requireNonNull(tradeDate, "tradeDate");
        this.symbol = Objects.requireNonNull(symbol, "symbol");
        this.series = Objects.requireNonNull(series, "series");
        this.isin = Objects.requireNonNull(isin, "isin");
        this.open = Objects.requireNonNull(open, "open");
        this.high = Objects.requireNonNull(high, "high");
        this.low = Objects.requireNonNull(low, "low");
        this.close = Objects.requireNonNull(close, "close");
        this.last = Objects.requireNonNull(last, "last");
        this.prevClose = Objects.requireNonNull(prevClose, "prevClose");
        this.tradedQuantity = tradedQuantity;
        this.tradedValue = Objects.requireNonNull(tradedValue, "tradedValue");
        this.totalTrades = totalTrades;
        this.rawSourceValues = Objects.requireNonNull(rawSourceValues, "rawSourceValues");
    }

    public UUID getId() { return id; }
    public SecurityIdentity getSecurity() { return security; }
    public SourceArtifact getSourceArtifact() { return sourceArtifact; }
    public long getSourceRowNumber() { return sourceRowNumber; }
    public LocalDate getTradeDate() { return tradeDate; }
    public String getSymbol() { return symbol; }
    public String getSeries() { return series; }
    public String getIsin() { return isin; }
    public BigDecimal getOpen() { return open; }
    public BigDecimal getHigh() { return high; }
    public BigDecimal getLow() { return low; }
    public BigDecimal getClose() { return close; }
    public BigDecimal getLast() { return last; }
    public BigDecimal getPrevClose() { return prevClose; }
    public long getTradedQuantity() { return tradedQuantity; }
    public BigDecimal getTradedValue() { return tradedValue; }
    public long getTotalTrades() { return totalTrades; }
    public String getRawSourceValues() { return rawSourceValues != null ? rawSourceValues : seedSourceValues; }
}
