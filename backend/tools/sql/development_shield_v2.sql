CREATE TEMP TABLE shield_prices ON COMMIT DROP AS
SELECT v.*,p.open,p.high,p.low,p.close,p.source_storage_key
FROM historical_universe_eligibility v JOIN historical_daily_price p
 ON p.source_artifact_id=v.source_artifact_id AND p.source_row_number=v.source_row_number
WHERE v.dataset_version='NSE-FREE-DEV-2015-2026-V1';
CREATE INDEX ON shield_prices(security_id,trade_date);
ANALYZE shield_prices;

CREATE TEMP TABLE shield_mapping ON COMMIT DROP AS
SELECT security_id,symbol,source_storage_key,min(trade_date) known_from FROM shield_prices GROUP BY 1,2,3;
CREATE INDEX ON shield_mapping(symbol);CREATE INDEX ON shield_mapping(source_storage_key);
CREATE INDEX ON shield_hints(symbol);CREATE INDEX ON shield_hints(key);
CREATE TEMP TABLE shield_bindings ON COMMIT DROP AS
WITH matches AS(
 SELECT h.observation_id,m.security_id,m.known_from FROM shield_hints h JOIN shield_mapping m ON m.symbol=h.symbol
 UNION ALL
 -- Storage key broadens quarantine scope ONLY; never resolves/merges identities.
 SELECT h.observation_id,m.security_id,m.known_from FROM shield_hints h JOIN shield_mapping m ON m.source_storage_key=h.key
), bound AS(SELECT observation_id,security_id,min(known_from) known_from FROM matches GROUP BY 1,2)
SELECT h.observation_id,h.ex_date,h.original_ex_date,h.action_type,b.security_id,b.known_from,
 CASE WHEN h.reconciliation='MATCHED_OFFICIAL' AND a.security_id IS DISTINCT FROM b.security_id THEN 'UNRESOLVED_HINT' ELSE h.reconciliation END reconciliation,
 h.official_action_id,h.official_first_observed
FROM bound b JOIN shield_hints h USING(observation_id)
LEFT JOIN historical_canonical_corporate_action a ON a.action_id=h.official_action_id;
CREATE UNIQUE INDEX ON shield_bindings(security_id,observation_id);
CREATE INDEX ON shield_bindings(security_id,ex_date);
ANALYZE shield_bindings;

CREATE TEMP TABLE shield_official ON COMMIT DROP AS
SELECT * FROM historical_canonical_corporate_action WHERE canonical_status='CONFIRMED' AND security_id IS NOT NULL;
CREATE INDEX ON shield_official(security_id,ex_date);
CREATE INDEX ON shield_official(symbol,ex_date);
ANALYZE shield_official;
CREATE TEMP TABLE shield_history ON COMMIT DROP AS
SELECT security_id,trade_date,min(trade_date) OVER(PARTITION BY security_id ORDER BY trade_date ROWS BETWEEN 252 PRECEDING AND CURRENT ROW) history_start
FROM shield_prices WHERE history_observation_count>0;
CREATE UNIQUE INDEX ON shield_history(security_id,trade_date);

CREATE TEMP TABLE shield_result ON COMMIT DROP AS
WITH evidence AS(
 SELECT p.security_id,p.trade_date,p.symbol,p.isin,p.eligible base_eligible,p.source_artifact_id,p.source_row_number,
 coalesce(h.history_start,p.trade_date) history_start,
 CASE WHEN p.excluded_etf THEN 'ETF' WHEN p.excluded_sme OR EXISTS(SELECT 1 FROM shield_sme x WHERE x.symbol=p.symbol AND x.isin=p.isin AND x.observed_on BETWEEN coalesce(h.history_start,p.trade_date) AND p.trade_date) THEN 'SME'
 ELSE ty.instrument_type END instrument_type,
 CASE WHEN p.excluded_etf OR p.excluded_sme THEN 'OFFICIAL_INSTRUMENT_OBSERVATION'
 WHEN EXISTS(SELECT 1 FROM shield_sme x WHERE x.symbol=p.symbol AND x.isin=p.isin AND x.observed_on BETWEEN coalesce(h.history_start,p.trade_date) AND p.trade_date) THEN 'DATED_RAW_SME_OBSERVATION'
 ELSE ty.evidence END instrument_evidence_quality,
 EXISTS(SELECT 1 FROM historical_shield_protected_range r WHERE r.policy_version='RESERVED-DATES-AND-LOOKBACK-ISOLATION-V1'
 AND coalesce(h.history_start,p.trade_date)<=r.end_date AND p.trade_date>=r.start_date) protected_window,
 EXISTS(SELECT 1 FROM shield_bindings b WHERE b.security_id=p.security_id AND b.known_from<=p.trade_date
 AND (b.ex_date IS NULL OR b.ex_date BETWEEN coalesce(h.history_start,p.trade_date) AND p.trade_date
 OR b.original_ex_date BETWEEN coalesce(h.history_start,p.trade_date) AND p.trade_date)
 AND b.reconciliation<>'PRICE_INFERRED_DIAGNOSTIC_ONLY' AND (b.reconciliation<>'MATCHED_OFFICIAL' OR b.official_first_observed>p.trade_date OR b.official_first_observed IS NULL)) action_quarantined,
 EXISTS(SELECT 1 FROM shield_bindings b WHERE b.security_id=p.security_id AND b.known_from<=p.trade_date
 AND b.reconciliation='SOURCE_CONFLICT' AND (b.ex_date IS NULL OR b.ex_date BETWEEN coalesce(h.history_start,p.trade_date) AND p.trade_date OR b.original_ex_date BETWEEN coalesce(h.history_start,p.trade_date) AND p.trade_date)) source_conflict,
 EXISTS(SELECT 1 FROM shield_official a WHERE a.security_id=p.security_id AND a.canonical_status='CONFIRMED'
 AND a.first_observed_session<=p.trade_date AND a.ex_date BETWEEN coalesce(h.history_start,p.trade_date) AND p.trade_date) official_confirmed
 FROM shield_prices p LEFT JOIN shield_history h USING(security_id,trade_date)
 JOIN shield_types ty ON ty.symbol=p.symbol AND ty.isin=p.isin AND ty.series=p.series
), flags AS(
 SELECT *,instrument_type<>'ORDINARY_EQUITY_CANDIDATE' instrument_excluded,
 base_eligible AND instrument_type='ORDINARY_EQUITY_CANDIDATE' AND NOT action_quarantined AND NOT source_conflict quality_eligible
 FROM evidence
)
SELECT security_id,trade_date,symbol,isin,base_eligible,
 CASE WHEN action_quarantined THEN 'THIRD_PARTY_ACTION_HINT' WHEN official_confirmed THEN 'OFFICIAL_PR_CONFIRMED' ELSE 'NO_ACTION_EVIDENCE' END action_evidence_quality,
 instrument_evidence_quality,quality_eligible AND NOT protected_window development_research_eligible,
 CASE WHEN protected_window THEN 'PROTECTED_DATE_OR_LOOKBACK' WHEN source_conflict THEN 'SOURCE_CONFLICT'
 WHEN instrument_excluded THEN 'INSTRUMENT_EXCLUDED_'||instrument_type WHEN action_quarantined THEN 'UNRESOLVED_ACTION_HINT'
 WHEN NOT base_eligible THEN 'BASE_CAUSAL_UNIVERSE_EXCLUDED'
 WHEN NOT official_confirmed THEN 'NO_ACTION_EVIDENCE_UNVERIFIED' ELSE NULL END data_quality_reason,
 quality_eligible,action_quarantined,source_conflict,instrument_excluded,instrument_type,protected_window,history_start,source_artifact_id,source_row_number
FROM flags;
CREATE UNIQUE INDEX ON shield_result(security_id,trade_date);
ANALYZE shield_result;

-- Diagnostics only: neither extreme movement nor a near-ratio excludes a row.
CREATE TEMP TABLE shield_discontinuity ON COMMIT DROP AS
WITH previous AS(
 SELECT security_id,trade_date,symbol,open,close,
 lag(security_id) OVER w prior_security_id,lag(trade_date) OVER w prior_date,lag(close) OVER w prior_close
 FROM shield_prices WHERE series='EQ' AND open>0 AND close>0
 WINDOW w AS(PARTITION BY symbol ORDER BY trade_date,security_id)
), ratios AS(SELECT *,open/prior_close open_ratio,close/prior_close close_ratio FROM previous WHERE prior_close>0),
 suspicious AS(
 SELECT *,CASE
 WHEN abs(open_ratio-.1)<=.005 THEN 'PRICE_RATIO_0.1' WHEN abs(open_ratio-.2)<=.01 THEN 'PRICE_RATIO_0.2'
 WHEN abs(open_ratio-.25)<=.0125 THEN 'PRICE_RATIO_0.25' WHEN abs(open_ratio-1.0/3)<=.016667 THEN 'PRICE_RATIO_1/3'
 WHEN abs(open_ratio-.5)<=.025 THEN 'PRICE_RATIO_0.5' WHEN abs(open_ratio-2.0/3)<=.033334 THEN 'PRICE_RATIO_2/3'
 ELSE NULL END mechanical_ratio_hint
 FROM ratios WHERE open_ratio<=.6 OR close_ratio<=.6 OR open_ratio>=1.8 OR close_ratio>=1.8
 OR abs(open_ratio-2.0/3)<=.033334
)
SELECT security_id,trade_date,symbol,prior_security_id,prior_date,prior_close,open raw_open,close raw_close,open_ratio,close_ratio,mechanical_ratio_hint,
 CASE WHEN EXISTS(SELECT 1 FROM shield_official a WHERE a.symbol=s.symbol AND a.ex_date BETWEEN s.trade_date-3 AND s.trade_date+3 AND a.first_observed_session<=s.trade_date AND a.canonical_status='CONFIRMED') THEN 'OFFICIAL_ACTION'
 WHEN EXISTS(SELECT 1 FROM shield_bindings b WHERE b.security_id=s.security_id AND b.reconciliation<>'PRICE_INFERRED_DIAGNOSTIC_ONLY' AND (b.ex_date BETWEEN s.trade_date-3 AND s.trade_date+3 OR b.original_ex_date BETWEEN s.trade_date-3 AND s.trade_date+3)) THEN 'THIRD_PARTY_ACTION_HINT'
 ELSE 'UNEXPLAINED' END evidence_class
FROM suspicious s;
