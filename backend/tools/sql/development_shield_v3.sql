-- V2 instrument/protected masks are copied exactly. Only hint severity changes.
CREATE TEMP TABLE severity_base ON COMMIT DROP AS
SELECT s.*,p.source_storage_key FROM historical_shield_eligibility s JOIN historical_daily_price p
 ON p.source_artifact_id=s.source_artifact_id AND p.source_row_number=s.source_row_number
WHERE s.dataset_version='NSE-FREE-DEV-2015-2026-V2';
CREATE UNIQUE INDEX ON severity_base(security_id,trade_date);
CREATE INDEX ON severity_base(source_storage_key,trade_date);
ANALYZE severity_base;

CREATE TEMP TABLE severity_mapping ON COMMIT DROP AS
SELECT security_id,symbol,source_storage_key,min(trade_date) known_from FROM severity_base GROUP BY 1,2,3;
CREATE INDEX ON severity_mapping(security_id);
ANALYZE severity_mapping;

CREATE TEMP TABLE severity_bindings ON COMMIT DROP AS
SELECT b.*,b.status reconciliation,k.known_from,o.ex_date,o.original_ex_date,o.storage_key,o.symbol,h.severity,h.category,h.price_affecting_wording,h.diagnostic_only,
 CASE WHEN f.security_id=b.security_id THEN greatest(f.ex_date,f.first_observed_session) END official_safe_from
FROM historical_shield_reconciliation b JOIN historical_third_party_action_observation o USING(observation_id)
JOIN historical_severity_observation h USING(observation_id)
LEFT JOIN historical_severity_official_factor f ON f.action_id=b.official_action_id
LEFT JOIN LATERAL(SELECT min(m.known_from) known_from FROM severity_mapping m WHERE m.security_id=b.security_id AND (m.symbol=o.symbol OR m.source_storage_key=o.storage_key)) k ON true
WHERE b.dataset_version='NSE-FREE-DEV-2015-2026-V2';
CREATE UNIQUE INDEX ON severity_bindings(security_id,observation_id);
ANALYZE severity_bindings;

-- Continuity requires observed rows on both sides, same internal identity/ISIN.
-- Future observations never resolve an earlier window; keys never merge identities.
CREATE TEMP TABLE severity_continuity ON COMMIT DROP AS
SELECT b.security_id,b.observation_id,
 (SELECT min(other.trade_date) FROM severity_base other WHERE other.source_storage_key=b.storage_key AND other.security_id<>b.security_id) conflict_from,
 CASE WHEN pre.isin IS NOT NULL AND pre.isin=post.isin AND NOT EXISTS(
 SELECT 1 FROM severity_base other WHERE other.source_storage_key=b.storage_key AND other.security_id<>b.security_id
 AND other.trade_date<=post.trade_date) THEN post.trade_date END resolved_from
FROM severity_bindings b
LEFT JOIN LATERAL(SELECT p.isin,p.trade_date FROM severity_base p WHERE p.security_id=b.security_id
 AND p.trade_date<coalesce(b.ex_date,b.original_ex_date) ORDER BY p.trade_date DESC LIMIT 1) pre ON true
LEFT JOIN LATERAL(SELECT p.isin,p.trade_date FROM severity_base p WHERE p.security_id=b.security_id
 AND p.trade_date>=coalesce(b.ex_date,b.original_ex_date) AND p.trade_date<=coalesce(b.ex_date,b.original_ex_date)+10
 ORDER BY p.trade_date LIMIT 1) post ON true
WHERE b.severity IN ('IDENTITY_EVENT','UNKNOWN') AND NOT b.diagnostic_only;
CREATE UNIQUE INDEX ON severity_continuity(security_id,observation_id);

CREATE TEMP TABLE severity_identity_transitions ON COMMIT DROP AS
WITH prior AS(SELECT security_id,trade_date,isin,source_storage_key,
 lag(security_id) OVER w prior_identity,lag(isin) OVER w prior_isin
 FROM severity_base WINDOW w AS(PARTITION BY coalesce(source_storage_key,symbol) ORDER BY trade_date,security_id))
SELECT * FROM prior WHERE prior_identity IS NOT NULL AND (prior_identity<>security_id OR prior_isin IS DISTINCT FROM isin);
CREATE INDEX ON severity_identity_transitions(source_storage_key,trade_date);

CREATE TEMP TABLE severity_effects ON COMMIT DROP AS
SELECT p.security_id,p.trade_date,b.observation_id,b.severity,b.category,
 b.reconciliation='SOURCE_CONFLICT' AND NOT b.diagnostic_only source_conflict,
 b.severity='UNKNOWN' AND NOT b.price_affecting_wording low_confidence,
 b.severity='MECHANICAL_PRICE_EVENT' AND b.reconciliation='MATCHED_OFFICIAL' AND b.official_safe_from<=p.trade_date official_adjustment,
 CASE WHEN b.diagnostic_only THEN false
 WHEN b.reconciliation='SOURCE_CONFLICT' THEN true
 WHEN b.severity='NON_PRICE_CONTAMINATING' THEN false
 WHEN b.severity='MECHANICAL_PRICE_EVENT' THEN NOT(coalesce(b.reconciliation='MATCHED_OFFICIAL' AND b.official_safe_from<=p.trade_date,false))
 WHEN b.severity='COMPLEX_PRICE_EVENT' THEN true
 WHEN b.severity='IDENTITY_EVENT' THEN c.resolved_from IS NULL OR c.resolved_from>p.trade_date OR c.conflict_from<=p.trade_date
 ELSE b.price_affecting_wording OR EXISTS(
  SELECT 1 FROM historical_shield_discontinuity d WHERE d.dataset_version='NSE-FREE-DEV-2015-2026-V2'
  AND d.security_id=p.security_id AND d.trade_date<=p.trade_date
  AND (d.trade_date BETWEEN b.ex_date-3 AND b.ex_date+3 OR d.trade_date BETWEEN b.original_ex_date-3 AND b.original_ex_date+3))
 OR EXISTS(SELECT 1 FROM severity_identity_transitions tr WHERE tr.source_storage_key=b.storage_key AND tr.trade_date<=p.trade_date
 AND (tr.trade_date BETWEEN b.ex_date-3 AND b.ex_date+3 OR tr.trade_date BETWEEN b.original_ex_date-3 AND b.original_ex_date+3)) END quarantined,
 b.diagnostic_only
FROM severity_bindings b JOIN severity_base p ON p.security_id=b.security_id
 AND (b.ex_date IS NULL OR b.ex_date BETWEEN p.history_start AND p.trade_date OR b.original_ex_date BETWEEN p.history_start AND p.trade_date)
 AND b.known_from<=p.trade_date
LEFT JOIN severity_continuity c ON c.security_id=b.security_id AND c.observation_id=b.observation_id;
CREATE INDEX ON severity_effects(security_id,trade_date);
ANALYZE severity_effects;

CREATE TEMP TABLE severity_flags ON COMMIT DROP AS
SELECT security_id,trade_date,bool_or(quarantined) action_quarantined,bool_or(source_conflict) source_conflict,
 bool_or(official_adjustment) official_adjustment_required,bool_or(low_confidence AND NOT diagnostic_only) low_confidence_action_evidence,
 array_agg(DISTINCT severity ORDER BY severity) FILTER(WHERE quarantined) quarantine_severities,
 array_agg(DISTINCT category ORDER BY category) FILTER(WHERE NOT diagnostic_only) action_categories,
 bool_or(NOT diagnostic_only) has_hint
FROM severity_effects GROUP BY 1,2;
CREATE UNIQUE INDEX ON severity_flags(security_id,trade_date);

CREATE TEMP TABLE severity_result ON COMMIT DROP AS
WITH flags AS(SELECT p.*,coalesce(f.action_quarantined,false) refined_quarantine,coalesce(f.source_conflict,false) refined_conflict,
 (coalesce(f.official_adjustment_required,false) OR EXISTS(SELECT 1 FROM historical_severity_official_factor ofac WHERE ofac.security_id=p.security_id AND ofac.first_observed_session<=p.trade_date AND ofac.ex_date BETWEEN p.history_start AND p.trade_date)) official_adjustment_required,coalesce(f.low_confidence_action_evidence,false) low_confidence_action_evidence,
 coalesce(f.quarantine_severities,ARRAY[]::text[]) quarantine_severities,
 CASE WHEN f.source_conflict THEN array_append(coalesce(f.action_categories,ARRAY[]::text[]),'SOURCE_CONFLICT') ELSE coalesce(f.action_categories,ARRAY[]::text[]) END action_categories,
 coalesce(f.has_hint,false) has_hint
FROM severity_base p LEFT JOIN severity_flags f USING(security_id,trade_date)),
 eligible AS(SELECT *,base_eligible AND NOT instrument_excluded AND NOT refined_quarantine AND NOT refined_conflict refined_quality FROM flags)
SELECT security_id,trade_date,symbol,isin,base_eligible,
 CASE WHEN refined_conflict THEN 'SOURCE_CONFLICT' WHEN refined_quarantine THEN 'THIRD_PARTY_ACTION_HINT'
 WHEN official_adjustment_required OR action_evidence_quality='OFFICIAL_PR_CONFIRMED' THEN 'OFFICIAL_PR_CONFIRMED'
 WHEN low_confidence_action_evidence THEN 'LOW_CONFIDENCE_ACTION_HINT' WHEN has_hint THEN 'NON_CONTAMINATING_ACTION_EVIDENCE' ELSE 'NO_ACTION_EVIDENCE' END action_evidence_quality,
 instrument_evidence_quality,refined_quality AND NOT protected_window development_research_eligible,
 CASE WHEN protected_window THEN 'PROTECTED_DATE_OR_LOOKBACK' WHEN refined_conflict THEN 'SOURCE_CONFLICT'
 WHEN instrument_excluded THEN 'INSTRUMENT_EXCLUDED_'||instrument_type WHEN refined_quarantine THEN 'DATA_QUALITY_QUARANTINE_'||array_to_string(quarantine_severities,'+')
 WHEN NOT base_eligible THEN 'BASE_CAUSAL_UNIVERSE_EXCLUDED' WHEN low_confidence_action_evidence THEN 'LOW_CONFIDENCE_UNKNOWN_RETAINED'
 WHEN NOT has_hint AND action_evidence_quality<>'OFFICIAL_PR_CONFIRMED' THEN 'NO_ACTION_EVIDENCE_UNVERIFIED' ELSE NULL END data_quality_reason,
 refined_quality quality_eligible,refined_quarantine action_quarantined,refined_conflict source_conflict,instrument_excluded,instrument_type,protected_window,history_start,source_artifact_id,source_row_number,
 quarantine_severities,action_categories,official_adjustment_required,low_confidence_action_evidence
FROM eligible;
CREATE UNIQUE INDEX ON severity_result(security_id,trade_date);
ANALYZE severity_result;
