-- Causal universe only. No strategy, performance, paper, or protected-dataset reads.
CREATE TEMP TABLE universe_prices ON COMMIT DROP AS
WITH prioritized AS (
 SELECT p.*, a.source_type,
 row_number() OVER (PARTITION BY p.security_id,p.trade_date
 ORDER BY CASE a.source_type WHEN 'NSE_CM_BHAVCOPY' THEN 0 ELSE 1 END,
 CASE p.series WHEN 'EQ' THEN 0 ELSE 1 END,p.symbol,p.series,a.sha256,p.source_row_number) choice
 FROM historical_daily_price p JOIN historical_source_artifact a ON a.id=p.source_artifact_id
 WHERE p.trade_date BETWEEN %(start)s AND %(end)s
 AND a.source_type IN ('NSE_CM_BHAVCOPY','THIRD_PARTY_NSEDATA4ME_SEED')
)
SELECT *, (series='EQ' AND security_id IS NOT NULL AND nullif(trim(isin),'') IS NOT NULL
 AND open>0 AND high>0 AND low>0 AND close>0 AND low<=least(open,close)
 AND high>=greatest(open,close) AND low<=high
 AND traded_quantity>=0 AND traded_value>=0 AND total_trades>=0) valid
FROM prioritized WHERE choice=1;
CREATE UNIQUE INDEX ON universe_prices(security_id,trade_date);
CREATE INDEX ON universe_prices(symbol,trade_date);
ANALYZE universe_prices;

-- Two independent IDs for the same observed symbol/ISIN are a causal conflict
-- only from the date the second identity was observed, never retrospectively.
CREATE TEMP TABLE IF NOT EXISTS universe_quarantined_identities(symbol text,isin text,conflict_from date) ON COMMIT DROP;
CREATE TEMP TABLE universe_identity_conflicts ON COMMIT DROP AS
WITH evidence AS (
 SELECT symbol,isin,security_id,min(trade_date) first_date
 FROM universe_prices GROUP BY symbol,isin,security_id
), ordered AS (
 SELECT *,row_number() OVER(PARTITION BY symbol,isin ORDER BY first_date,security_id) n
 FROM evidence
)
SELECT symbol,isin,min(first_date) conflict_from FROM ordered WHERE n=2 GROUP BY symbol,isin
UNION ALL SELECT symbol,isin,conflict_from FROM universe_quarantined_identities;
CREATE INDEX ON universe_identity_conflicts(symbol,isin);

-- Official instrument evidence binds to a security only when a matching price
-- exists on that observation date. Otherwise the symbol evidence is conservative.
CREATE TEMP TABLE universe_instrument_evidence ON COMMIT DROP AS
SELECT DISTINCT o.symbol,o.observed_on,o.classification,p.security_id
FROM historical_instrument_classification_observation o
JOIN historical_source_artifact official ON official.id=o.source_artifact_id AND official.source_type='PR_ZIP'
LEFT JOIN universe_prices p ON p.symbol=o.symbol AND p.trade_date=o.observed_on
 AND (nullif(trim(o.series),'') IS NULL OR p.series=o.series)
WHERE o.observed_on<=%(end)s;
CREATE INDEX ON universe_instrument_evidence(security_id,observed_on);
CREATE INDEX ON universe_instrument_evidence(symbol,observed_on);

-- Raw immutable observations are the causal evidence. Even confirmed mechanical
-- events are conservatively quarantined in V1: eligibility does not calculate
-- momentum or consume adjusted histories. Their eventual analytical use remains
-- exclusively the existing official canonical adjustment engine's responsibility.
-- Later canonical status/identity revisions therefore cannot change earlier t.
CREATE TEMP TABLE universe_action_evidence ON COMMIT DROP AS
SELECT DISTINCT symbol,archive_session_date observed_on,ex_date,action_key
FROM historical_corporate_action_observation o
JOIN historical_source_artifact official ON official.id=o.source_artifact_id AND official.source_type='PR_ZIP'
WHERE archive_session_date<=%(end)s;
CREATE INDEX ON universe_action_evidence(symbol,observed_on);
CREATE TEMP TABLE universe_action_bindings ON COMMIT DROP AS
WITH seen AS (SELECT security_id,symbol,min(trade_date) symbol_known_from FROM universe_prices GROUP BY security_id,symbol)
SELECT e.*,s.security_id,s.symbol_known_from FROM universe_action_evidence e JOIN seen s USING(symbol);
CREATE INDEX ON universe_action_bindings(security_id,observed_on);
ANALYZE universe_action_bindings;

CREATE TEMP TABLE universe_windows ON COMMIT DROP AS
WITH valid_history AS (
 SELECT security_id,trade_date,
 count(*) OVER(PARTITION BY security_id ORDER BY trade_date) history_count,
 count(*) OVER w126 turnover_count,avg(traded_value) OVER w126 avg_turnover,
 min(trade_date) OVER w253 history_start
 FROM universe_prices WHERE valid
 WINDOW w126 AS (PARTITION BY security_id ORDER BY trade_date ROWS BETWEEN 125 PRECEDING AND CURRENT ROW),
 w253 AS (PARTITION BY security_id ORDER BY trade_date ROWS BETWEEN 252 PRECEDING AND CURRENT ROW)
), base AS (
 SELECT p.*,coalesce(h.history_count,0) history_count,h.turnover_count,h.avg_turnover,h.history_start,
 EXISTS(SELECT 1 FROM universe_instrument_evidence e WHERE e.classification='ETF'
 AND e.observed_on<=p.trade_date AND (e.security_id=p.security_id OR (e.security_id IS NULL AND e.symbol=p.symbol))) excluded_etf,
 EXISTS(SELECT 1 FROM universe_instrument_evidence e WHERE e.classification='SME'
 AND e.observed_on<=p.trade_date AND (e.security_id=p.security_id OR (e.security_id IS NULL AND e.symbol=p.symbol))) excluded_sme,
 EXISTS(SELECT 1 FROM universe_identity_conflicts i WHERE i.symbol=p.symbol AND (i.isin IS NULL OR i.isin=p.isin)
 AND i.conflict_from<=p.trade_date) identity_conflict,
 EXISTS(SELECT 1 FROM universe_action_bindings e WHERE e.security_id=p.security_id
 AND e.observed_on<=p.trade_date AND e.symbol_known_from<=p.trade_date
 AND (e.ex_date IS NULL OR e.ex_date BETWEEN coalesce(h.history_start,p.trade_date) AND p.trade_date)) action_quarantine
 FROM universe_prices p LEFT JOIN valid_history h USING(security_id,trade_date)
)
SELECT *,CASE
 WHEN security_id IS NULL OR identity_conflict THEN 'IDENTITY_CONFLICT'
 WHEN series<>'EQ' THEN 'NON_EQ'
 WHEN NOT valid THEN 'INVALID_RAW_OHLCV'
 WHEN excluded_etf THEN 'ETF'
 WHEN excluded_sme THEN 'SME'
 WHEN history_count<253 OR turnover_count<126 THEN 'INSUFFICIENT_HISTORY'
 WHEN action_quarantine THEN 'DATA_QUALITY_QUARANTINE'
 ELSE NULL END initial_exclusion
FROM base;
ANALYZE universe_windows;

-- Midrank handles ties without arbitrary security ordering. All equal -> 0.5.
-- The bottom decile is percentile <=0.10; a tie group is kept/excluded together.
CREATE TEMP TABLE universe_ranked ON COMMIT DROP AS
SELECT security_id,trade_date,
 (rank() OVER(PARTITION BY trade_date ORDER BY avg_turnover)-1
 +count(*) OVER(PARTITION BY trade_date,avg_turnover)/2.0)
 /count(*) OVER(PARTITION BY trade_date) percentile
FROM universe_windows WHERE initial_exclusion IS NULL;
CREATE UNIQUE INDEX ON universe_ranked(security_id,trade_date);

CREATE TEMP TABLE universe_result ON COMMIT DROP AS
SELECT w.security_id,w.trade_date,w.symbol,w.series,w.isin,
 (w.initial_exclusion IS NULL AND r.percentile>0.10) eligible,
 CASE WHEN w.excluded_etf THEN 'ETF' WHEN w.excluded_sme THEN 'SME'
 WHEN w.series='EQ' AND w.valid AND NOT w.identity_conflict THEN 'ORDINARY_EQUITY_CANDIDATE'
 ELSE 'UNKNOWN' END classification,
 w.history_count::bigint history_observation_count,
 CASE WHEN w.turnover_count=126 THEN w.avg_turnover END avg_turnover126,
 r.percentile turnover_percentile,
 CASE w.source_type WHEN 'NSE_CM_BHAVCOPY' THEN 'OFFICIAL_NSE'
 ELSE 'THIRD_PARTY_DEVELOPMENT_SEED' END source_quality,
 NOT w.action_quarantine corporate_action_clean,
 coalesce(w.initial_exclusion,CASE WHEN r.percentile<=0.10 THEN 'BOTTOM_LIQUIDITY_DECILE' END) exclusion_reason,
 w.excluded_etf,w.excluded_sme,w.identity_conflict,w.action_quarantine,
 w.source_artifact_id,w.source_row_number
FROM universe_windows w LEFT JOIN universe_ranked r USING(security_id,trade_date);
