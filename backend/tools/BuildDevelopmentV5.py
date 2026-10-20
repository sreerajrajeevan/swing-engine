#!/usr/bin/env python3
"""Build the surgically corrected, DEVELOPMENT_ONLY V5 dataset from frozen V3."""
import argparse, csv, hashlib, json, pathlib, re, sys, zipfile
from datetime import date, datetime

sys.path.insert(0, str(pathlib.Path(__file__).parent))
from DevelopmentUniverse import canonical, digest, query_hash, rows
from DevelopmentSeverity import COLS, EXTRA
from DevelopmentShield import RANGES, POLICY
from NsedataSeedImport import connect

V3 = "NSE-FREE-DEV-2015-2026-V3"
V3_FP = "b225b7a77798e3204929131d794c3efa6e7ca791a7a92b55648912ef9c98c37f"
V4_FP = "924ea305f626cb63b8ede8c8d82b3b3c5b0d8d7e63ee5e79b880068fb1c51f32"
V5 = "NSE-FREE-DEV-2015-2026-V5"
JAYA_ID = "0a08b1ba-7c3f-505e-b65d-1467fc5fc503"
JAYA_SECURITY = "2047d6f0-4601-4a43-aeac-140a34e3f713"
JAYA_ISIN = "INE785A01026"
FILES = {
    "2019-10-27": ("cm27OCT2019bhav.csv.zip", "b881a41ca300bb9c91d3e532e85cfa6e4f0b79b52840bfee5b921f19e6b38481"),
    "2020-02-01": ("cm01FEB2020bhav.csv.zip", "ebed0938cc885e7f450c19d751fc70dcb8f905384fc96617bec889b9004ffd90"),
    "2020-11-14": ("cm14NOV2020bhav.csv.zip", "652f8a54ba1481baa92032062aec5d3aa00a9db9e919001fec624d69771f1610"),
    "2022-05-11": ("cm11MAY2022bhav.csv.zip", "836f70fed22fc84dc43c5e1a576ccc771ab4b420c4af1f06b541d70fe05cda30"),
}
PRS = {
    "PR310717.zip": ("3bfdbf2c7d24662a3a31bb1027d33d49442f62b91f21230bcbd3311d0721e3cf", "2017-07-31"),
    "PR010817.zip": ("bddccf39f5c21fe2b58a40491e345a27985541e42c3104ee4c06675ea9c9616b", "2017-08-01"),
}
V3_COLUMNS = COLS + "," + EXTRA
V5_CORE_COLUMNS = "security_id,trade_date,symbol,series,isin,eligible,classification,history_observation_count,avg_turnover126,turnover_percentile,source_quality,corporate_action_clean,exclusion_reason,excluded_etf,excluded_sme,identity_conflict,action_quarantine,source_artifact_id,source_row_number"


def sha(data):
    return hashlib.sha256(data).hexdigest()


def parse_targeted_bc_payload(filename, archive_session, member, payload, archive_sha):
    """Return only matching JAYAGROGN bonus rows from one BC member."""
    member_hash = sha(payload)
    selected = []
    for line_number, raw_line in enumerate(payload.splitlines(keepends=True), 1):
        if line_number == 1:
            continue
        cells = next(csv.reader([raw_line.decode("utf-8-sig").rstrip("\r\n")]))
        if len(cells) != 10 or cells[1].strip().upper() != "JAYAGROGN":
            continue
        row = dict(zip(("series", "symbol", "security_name", "record_date", "book_start",
                        "book_end", "ex_date", "no_delivery_start", "no_delivery_end", "purpose_raw"), cells))
        if row["ex_date"].strip() != "01/08/2017" or row["purpose_raw"].strip().upper() != "BONUS 1:1":
            continue
        row.update(archive_filename=filename, archive_sha256=archive_sha, archive_session_date=archive_session,
                   member_filename=pathlib.PurePosixPath(member).name, member_sha256=member_hash,
                   source_row_number=line_number - 1, raw_row=raw_line.decode("utf-8"), row_sha256=sha(raw_line),
                   observation_fingerprint=sha((archive_sha + "\x1f" + member_hash + "\x1f" + sha(raw_line)).encode()))
        if row["series"].strip().upper() not in ("EQ", "BE") or row["record_date"].strip() != "02/08/2017":
            raise ValueError("Targeted JAYAGROGN row does not match the verified action")
        selected.append(row)
    return selected


def targeted_pr_rows(evidence_dir):
    """Extract only the four explicitly authorized BC rows; never parse other members."""
    selected = []
    for filename, (expected_archive_sha, archive_session) in PRS.items():
        path = pathlib.Path(evidence_dir) / filename
        archive = path.read_bytes()
        if sha(archive) != expected_archive_sha:
            raise ValueError(f"Pinned PR archive hash mismatch: {filename}")
        with zipfile.ZipFile(path) as zf:
            members = [n for n in zf.namelist() if pathlib.PurePosixPath(n).name.lower() ==
                       ("bc" + filename[2:8] + ".csv").lower()]
            if len(members) != 1:
                raise ValueError(f"Expected exactly one BC member in {filename}")
            member = members[0]
            selected.extend(parse_targeted_bc_payload(filename, archive_session, member, zf.read(member), expected_archive_sha))
    if len(selected) != 4 or {r["series"].strip() for r in selected} != {"EQ", "BE"}:
        raise ValueError("Expected exactly four selected JAYAGROGN BC observations")
    if len({r["row_sha256"] for r in selected}) != 2:
        raise ValueError("Expected the same two series rows repeated once across the two PR archives")
    return selected


def verify_inputs(q, selected):
    q.execute("SELECT fingerprint,manifest_json FROM historical_severity_dataset WHERE dataset_version=%s", (V3,))
    rec = q.fetchone()
    if not rec or rec[0] != V3_FP or digest(json.loads(rec[1])) != V3_FP:
        raise ValueError("Frozen V3 manifest/fingerprint mismatch")
    manifest = json.loads(rec[1])
    actual = query_hash(q, f"SELECT {V3_COLUMNS} FROM historical_severity_eligibility WHERE dataset_version='{V3}' ORDER BY trade_date,security_id")
    if actual != manifest["eligibility_sha256"]:
        raise ValueError("Frozen V3 materialized rows changed")
    for table, sql, key in [
        ("severity", "SELECT * FROM historical_severity_observation ORDER BY observation_id", "severity_sha256"),
        ("factors", "SELECT * FROM historical_severity_official_factor ORDER BY action_id", "factors_sha256"),
        ("bindings", f"SELECT * FROM historical_shield_reconciliation WHERE dataset_version='NSE-FREE-DEV-2015-2026-V2' ORDER BY observation_id,security_id", "bindings_sha256"),
    ]:
        if query_hash(q, sql) != manifest[key]:
            raise ValueError(f"Frozen V3 {table} evidence changed")
    # V4 is metadata-only audit/supersession evidence; its rows are never inputs.
    q.execute("SELECT fingerprint,manifest_json FROM historical_v4_severity_dataset WHERE dataset_version='NSE-FREE-DEV-2015-2026-V4'")
    v4 = q.fetchone()
    if not v4 or v4[0] != V4_FP or digest(json.loads(v4[1])) != V4_FP:
        raise ValueError("V4 immutable audit fingerprint mismatch")
    q.execute("SELECT source_filename,sha256 FROM historical_source_artifact WHERE source_filename=ANY(%s)",
              ([v[0] for v in FILES.values()] + list(PRS),))
    artifact_hashes = dict(q.fetchall())
    for filename, expected in [(v[0], v[1]) for v in FILES.values()] + [(k, v[0]) for k, v in PRS.items()]:
        if artifact_hashes.get(filename) != expected:
            raise ValueError(f"SourceArtifact hash mismatch: {filename}")
    # There must be exactly these four raw JAYAGROGN observations linked to the canonical action.
    q.execute("""SELECT a.source_filename,o.archive_session_date,o.series,o.source_row_number,o.purpose_raw,o.ex_date,o.record_date,o.id
        FROM historical_corporate_action_observation o JOIN historical_source_artifact a ON a.id=o.source_artifact_id
        WHERE a.source_filename=ANY(%s) AND o.symbol='JAYAGROGN' AND o.ex_date='2017-08-01' ORDER BY 1,2,3""",
        (list(PRS),))
    db_obs = q.fetchall()
    raw_keys = {(r["archive_filename"], r["archive_session_date"], r["series"].strip(), r["source_row_number"],
                 r["purpose_raw"], "2017-08-01", "2017-08-02") for r in selected}
    db_keys = {(r[0], str(r[1]), r[2], r[3], r[4], str(r[5]), str(r[6])) for r in db_obs}
    if len(db_obs) != 4 or db_keys != raw_keys:
        raise ValueError("Database PR observations do not exactly match the four selected raw rows")
    obs_ids = {(r[0], str(r[1]), r[2].strip(), r[3]): str(r[7]) for r in db_obs}
    for row in selected:
        key = (row["archive_filename"], row["archive_session_date"], row["series"].strip(), row["source_row_number"])
        if key not in obs_ids:
            raise ValueError("A selected raw BC row has no imported raw-observation identity")
        row["observation_id"] = obs_ids[key]
    q.execute("""SELECT ca.security_id,ca.action_type,ca.ex_date,ca.first_observed_session,ca.canonical_status,
        ca.source_observation_count,ca.bonus_new_shares,ca.bonus_existing_shares,
        count(DISTINCT e.observation_id)
        FROM historical_canonical_corporate_action ca LEFT JOIN historical_canonical_action_evidence e USING(action_id)
        WHERE ca.action_id=%s GROUP BY ca.action_id""", (JAYA_ID,))
    action = q.fetchone()
    if not action or (str(action[0]), action[1], str(action[2]), str(action[3]), action[4], action[5],
                      action[6], action[7], action[8]) != (JAYA_SECURITY, "BONUS", "2017-08-01", "2017-07-31",
                                                            "CONFIRMED", 4, 1, 1, 4):
        raise ValueError("The requested existing canonical JAYAGROGN action/evidence links are incomplete")
    q.execute("SELECT count(*) FROM historical_canonical_corporate_action WHERE symbol='JAYAGROGN' AND ex_date BETWEEN '2016-01-01' AND '2016-12-31'")
    if q.fetchone()[0] != 0:
        raise ValueError("A JAYAGROGN 2016 canonical action exists; refusing to create V5")
    q.execute("""SELECT a.source_filename,a.sha256,count(p.id),count(DISTINCT p.trade_date),min(p.trade_date),max(p.trade_date)
        FROM historical_source_artifact a LEFT JOIN historical_daily_price p ON p.source_artifact_id=a.id
        WHERE a.source_filename=ANY(%s) GROUP BY 1,2 ORDER BY 1""", ([v[0] for v in FILES.values()],))
    price_sources = q.fetchall()
    if len(price_sources) != 4 or any(r[2] == 0 or r[3] != 1 or str(r[4]) != str(r[5]) for r in price_sources):
        raise ValueError("The four official source sessions are not completely and uniquely imported")
    return manifest, db_obs, price_sources


def build_sql(q):
    q.execute("SET LOCAL work_mem='192MB'")
    q.execute("""CREATE TEMP TABLE v5_raw ON COMMIT DROP AS
      SELECT p.*,a.source_type,false AS restored_session,
        b.excluded_etf,b.excluded_sme,b.identity_conflict,b.action_quarantine,
        s.instrument_excluded,s.instrument_type,s.instrument_evidence_quality,s.action_evidence_quality AS prior_action_evidence_quality
      FROM historical_severity_eligibility s
      JOIN historical_universe_eligibility b ON b.dataset_version='NSE-FREE-DEV-2015-2026-V1' AND b.security_id=s.security_id AND b.trade_date=s.trade_date
      JOIN historical_daily_price p ON p.source_artifact_id=s.source_artifact_id AND p.source_row_number=s.source_row_number
      JOIN historical_source_artifact a ON a.id=p.source_artifact_id
      WHERE s.dataset_version='NSE-FREE-DEV-2015-2026-V3'
      UNION ALL
      SELECT p.*,a.source_type,true,
        coalesce(prior.excluded_etf,false),coalesce(prior.excluded_sme,false),coalesce(prior.identity_conflict,false),coalesce(prior.action_quarantine,false),
        coalesce(priorv3.instrument_excluded,false),coalesce(priorv3.instrument_type,CASE WHEN p.series='EQ' THEN 'ORDINARY_EQUITY_CANDIDATE' ELSE 'UNKNOWN' END),
        coalesce(priorv3.instrument_evidence_quality,CASE WHEN p.series='EQ' THEN 'CANDIDATE_RAW_EQ_ONLY' ELSE 'UNKNOWN' END),
        coalesce(priorv3.action_evidence_quality,'NO_ACTION_EVIDENCE')
      FROM historical_daily_price p JOIN historical_source_artifact a ON a.id=p.source_artifact_id
      LEFT JOIN LATERAL(SELECT excluded_etf,excluded_sme,identity_conflict,action_quarantine FROM historical_universe_eligibility x
        WHERE x.dataset_version='NSE-FREE-DEV-2015-2026-V1' AND x.security_id=p.security_id AND x.trade_date<p.trade_date ORDER BY x.trade_date DESC LIMIT 1) prior ON true
      LEFT JOIN LATERAL(SELECT instrument_excluded,instrument_type,instrument_evidence_quality,action_evidence_quality FROM historical_severity_eligibility x
        WHERE x.dataset_version='NSE-FREE-DEV-2015-2026-V3' AND x.security_id=p.security_id AND x.trade_date<p.trade_date ORDER BY x.trade_date DESC LIMIT 1) priorv3 ON true
      WHERE a.source_filename=ANY(%s)
      """, ([v[0] for v in FILES.values()],))
    q.execute("CREATE UNIQUE INDEX ON v5_raw(security_id,trade_date)")
    q.execute("CREATE INDEX ON v5_raw(symbol,trade_date)")
    q.execute("ANALYZE v5_raw")
    # Recompute only raw discontinuity diagnostics whose lag can change because
    # one of the four sessions was restored; all other V3 diagnostic rows remain frozen.
    q.execute("""CREATE TEMP TABLE v5_affected_dates ON COMMIT DROP AS
      SELECT security_id,trade_date,symbol FROM v5_raw WHERE restored_session AND series='EQ'
      UNION
      SELECT nxt.security_id,nxt.trade_date,nxt.symbol FROM v5_raw restored
      JOIN LATERAL(SELECT p.security_id,p.trade_date,p.symbol FROM v5_raw p
        WHERE p.symbol=restored.symbol AND p.trade_date>restored.trade_date AND p.series='EQ' AND p.open>0 AND p.close>0
        ORDER BY p.trade_date,p.security_id LIMIT 1)nxt ON true
      WHERE restored.restored_session AND restored.series='EQ'
      """)
    q.execute("CREATE UNIQUE INDEX ON v5_affected_dates(security_id,trade_date)")
    q.execute("""CREATE TEMP TABLE historical_shield_discontinuity ON COMMIT DROP AS
      SELECT d.* FROM public.historical_shield_discontinuity d
      WHERE d.dataset_version='NSE-FREE-DEV-2015-2026-V2'
        AND NOT EXISTS(SELECT 1 FROM v5_affected_dates x WHERE x.security_id=d.security_id AND x.trade_date=d.trade_date)
      """)
    q.execute("""INSERT INTO historical_shield_discontinuity
      WITH raw AS(SELECT p.security_id,p.trade_date,p.symbol,p.open,p.close,prior.security_id prior_security_id,
          prior.trade_date prior_date,prior.close prior_close
        FROM v5_affected_dates x JOIN v5_raw p USING(security_id,trade_date)
        LEFT JOIN LATERAL(SELECT z.security_id,z.trade_date,z.close FROM v5_raw z
          WHERE z.symbol=p.symbol AND z.series='EQ' AND z.open>0 AND z.close>0 AND z.trade_date<p.trade_date
          ORDER BY z.trade_date DESC,z.security_id DESC LIMIT 1)prior ON true
        WHERE p.series='EQ' AND p.open>0 AND p.close>0), ratios AS(SELECT *,open/prior_close open_ratio,close/prior_close close_ratio
          FROM raw WHERE prior_close>0), suspicious AS(SELECT *,CASE
          WHEN abs(open_ratio-.1)<=.005 THEN 'PRICE_RATIO_0.1' WHEN abs(open_ratio-.2)<=.01 THEN 'PRICE_RATIO_0.2'
          WHEN abs(open_ratio-.25)<=.0125 THEN 'PRICE_RATIO_0.25' WHEN abs(open_ratio-1.0/3)<=.016667 THEN 'PRICE_RATIO_1/3'
          WHEN abs(open_ratio-.5)<=.025 THEN 'PRICE_RATIO_0.5' WHEN abs(open_ratio-2.0/3)<=.033334 THEN 'PRICE_RATIO_2/3' ELSE NULL END ratio_hint
          FROM ratios WHERE open_ratio<=.6 OR close_ratio<=.6 OR open_ratio>=1.8 OR close_ratio>=1.8 OR abs(open_ratio-2.0/3)<=.033334)
      SELECT 'NSE-FREE-DEV-2015-2026-V2',s.security_id,s.trade_date,s.symbol,s.prior_security_id,s.prior_date,s.prior_close,
        s.open,s.close,s.open_ratio,s.close_ratio,s.ratio_hint,
        CASE WHEN EXISTS(SELECT 1 FROM historical_severity_official_factor f WHERE f.security_id=s.security_id
              AND f.ex_date BETWEEN s.trade_date-3 AND s.trade_date+3 AND f.first_observed_session<=s.trade_date) THEN 'OFFICIAL_ACTION'
          WHEN EXISTS(SELECT 1 FROM historical_shield_reconciliation b JOIN historical_third_party_action_observation o USING(observation_id)
              WHERE b.dataset_version='NSE-FREE-DEV-2015-2026-V2' AND b.security_id=s.security_id
                AND b.status<>'PRICE_INFERRED_DIAGNOSTIC_ONLY'
                AND (o.ex_date BETWEEN s.trade_date-3 AND s.trade_date+3 OR o.original_ex_date BETWEEN s.trade_date-3 AND s.trade_date+3)) THEN 'THIRD_PARTY_ACTION_HINT'
          ELSE 'UNEXPLAINED' END
      FROM suspicious s
      """)
    q.execute("CREATE INDEX ON historical_shield_discontinuity(security_id,trade_date)")
    q.execute("""CREATE TEMP TABLE v5_valid_history ON COMMIT DROP AS
      SELECT security_id,trade_date,
        count(*) OVER(PARTITION BY security_id ORDER BY trade_date ROWS BETWEEN UNBOUNDED PRECEDING AND CURRENT ROW) history_count,
        count(*) OVER w126 turnover_count,avg(traded_value) OVER w126 avg_turnover,
        min(trade_date) OVER w253 history_start
      FROM v5_raw
      WHERE series='EQ' AND security_id IS NOT NULL AND nullif(trim(isin),'') IS NOT NULL
        AND open>0 AND high>0 AND low>0 AND close>0 AND low<=least(open,close)
        AND high>=greatest(open,close) AND low<=high AND traded_quantity>=0 AND traded_value>=0 AND total_trades>=0
      WINDOW w126 AS(PARTITION BY security_id ORDER BY trade_date ROWS BETWEEN 125 PRECEDING AND CURRENT ROW),
            w253 AS(PARTITION BY security_id ORDER BY trade_date ROWS BETWEEN 252 PRECEDING AND CURRENT ROW)
      """)
    q.execute("CREATE UNIQUE INDEX ON v5_valid_history(security_id,trade_date)")
    q.execute("ANALYZE v5_valid_history")
    q.execute("""CREATE TEMP TABLE v5_windows ON COMMIT DROP AS
      WITH base AS(SELECT p.*, (p.series='EQ' AND p.security_id IS NOT NULL AND nullif(trim(p.isin),'') IS NOT NULL
          AND p.open>0 AND p.high>0 AND p.low>0 AND p.close>0 AND p.low<=least(p.open,p.close)
          AND p.high>=greatest(p.open,p.close) AND p.low<=p.high AND p.traded_quantity>=0 AND p.traded_value>=0 AND p.total_trades>=0) valid,
        coalesce(h.history_count,0)::bigint history_count,h.turnover_count,h.avg_turnover,coalesce(h.history_start,p.trade_date) history_start
        FROM v5_raw p LEFT JOIN v5_valid_history h USING(security_id,trade_date)), excluded AS(SELECT *,CASE
          WHEN security_id IS NULL OR identity_conflict THEN 'IDENTITY_CONFLICT'
          WHEN series<>'EQ' THEN 'NON_EQ' WHEN NOT valid THEN 'INVALID_RAW_OHLCV'
          WHEN excluded_etf THEN 'ETF' WHEN excluded_sme THEN 'SME'
          WHEN history_count<253 OR turnover_count<126 THEN 'INSUFFICIENT_HISTORY'
          WHEN action_quarantine THEN 'DATA_QUALITY_QUARANTINE' ELSE NULL END initial_exclusion FROM base)
      SELECT * FROM excluded
      """)
    q.execute("CREATE INDEX ON v5_windows(trade_date,security_id)")
    q.execute("""CREATE TEMP TABLE v5_ranked ON COMMIT DROP AS
      SELECT security_id,trade_date,
        (rank() OVER(PARTITION BY trade_date ORDER BY avg_turnover)-1
         +count(*) OVER(PARTITION BY trade_date,avg_turnover)/2.0)
        /count(*) OVER(PARTITION BY trade_date) turnover_percentile
      FROM v5_windows WHERE initial_exclusion IS NULL
      """)
    q.execute("CREATE UNIQUE INDEX ON v5_ranked(security_id,trade_date)")
    q.execute("""CREATE TEMP TABLE v5_universe ON COMMIT DROP AS
      SELECT w.security_id,w.trade_date,w.symbol,w.series,w.isin,
        (w.initial_exclusion IS NULL AND r.turnover_percentile>0.10) base_eligible,
        CASE WHEN w.excluded_etf THEN 'ETF' WHEN w.excluded_sme THEN 'SME'
          WHEN w.series='EQ' AND w.valid AND NOT w.identity_conflict THEN 'ORDINARY_EQUITY_CANDIDATE' ELSE 'UNKNOWN' END classification,
        w.history_count history_observation_count,CASE WHEN w.turnover_count=126 THEN w.avg_turnover END avg_turnover126,
        r.turnover_percentile,CASE w.source_type WHEN 'NSE_CM_BHAVCOPY' THEN 'OFFICIAL_NSE' ELSE 'THIRD_PARTY_DEVELOPMENT_SEED' END source_quality,
        NOT w.action_quarantine corporate_action_clean,
        coalesce(w.initial_exclusion,CASE WHEN r.turnover_percentile<=0.10 THEN 'BOTTOM_LIQUIDITY_DECILE' END) exclusion_reason,
        w.excluded_etf,w.excluded_sme,w.identity_conflict,w.action_quarantine,w.source_artifact_id,w.source_row_number,
        w.history_start,w.restored_session,w.instrument_excluded,w.instrument_type,w.instrument_evidence_quality,w.prior_action_evidence_quality,
        w.source_storage_key
      FROM v5_windows w LEFT JOIN v5_ranked r USING(security_id,trade_date)
      """)
    q.execute("CREATE UNIQUE INDEX ON v5_universe(security_id,trade_date)")
    q.execute("ANALYZE v5_universe")
    # The sole no-prior restored identity is AGI, a valid EQ candidate with one row.
    q.execute("SELECT count(*),min(symbol),min(series),min(isin) FROM v5_universe WHERE restored_session AND NOT EXISTS(SELECT 1 FROM historical_severity_eligibility old WHERE old.dataset_version=%s AND old.security_id=v5_universe.security_id AND old.trade_date<v5_universe.trade_date)", (V3,))
    first = q.fetchone()
    if first != (1, "AGI", "EQ", "INE415A01038"):
        raise ValueError(f"Unexpected no-prior restored identity: {first}")
    q.execute("""CREATE TEMP TABLE v5_base ON COMMIT DROP AS
      SELECT u.security_id,u.trade_date,u.symbol,u.isin,u.base_eligible,u.source_artifact_id,u.source_row_number,u.source_storage_key,
        u.instrument_excluded,u.instrument_type,u.instrument_evidence_quality,
        EXISTS(SELECT 1 FROM historical_shield_protected_range r WHERE r.policy_version=%s
          AND u.history_start<=r.end_date AND u.trade_date>=r.start_date) protected_window,
        u.history_start,u.prior_action_evidence_quality action_evidence_quality
      FROM v5_universe u
      """, (POLICY,))
    # Seed exact V3 official factors plus only the user-authorized JAYAGROGN factor.
    q.execute("CREATE TEMP TABLE v5_official_factor AS SELECT action_id,security_id,ex_date,first_observed_session,numerator,denominator FROM historical_severity_official_factor")
    q.execute("INSERT INTO v5_official_factor VALUES(%s,%s,'2017-08-01','2017-07-31',1,2)", (JAYA_ID, JAYA_SECURITY))
    q.execute("CREATE UNIQUE INDEX ON v5_official_factor(action_id)")
    # V3's exact severity SQL is reused. Only the base rows, action-factor view, and the one verified
    # JAYAGROGN reconciliation are overridden; all V3 hints/bindings remain the frozen inputs.
    v3_sql = (pathlib.Path(__file__).parent / "sql/development_shield_v3.sql").read_text()
    old_start = """CREATE TEMP TABLE severity_base ON COMMIT DROP AS
SELECT s.*,p.source_storage_key FROM historical_shield_eligibility s JOIN historical_daily_price p
 ON p.source_artifact_id=s.source_artifact_id AND p.source_row_number=s.source_row_number
WHERE s.dataset_version='NSE-FREE-DEV-2015-2026-V2';"""
    new_start = """CREATE TEMP TABLE severity_base ON COMMIT DROP AS SELECT * FROM v5_base;"""
    if old_start not in v3_sql:
        raise ValueError("Could not isolate V3 severity SQL base")
    v3_sql = v3_sql.replace(old_start, new_start, 1)
    v3_sql = v3_sql.replace("historical_severity_official_factor", "v5_official_factor")
    v3_sql = v3_sql.replace("SELECT b.*,b.status reconciliation,k.known_from,o.ex_date", "SELECT b.*,CASE WHEN o.symbol='JAYAGROGN' AND o.ex_date=DATE '2017-08-01' AND upper(trim(o.purpose_raw))='BONUS 1:1' AND h.category='MECHANICAL' THEN 'MATCHED_OFFICIAL' ELSE b.status END reconciliation,k.known_from,o.ex_date")
    v3_sql = v3_sql.replace("LEFT JOIN v5_official_factor f ON f.action_id=b.official_action_id", "LEFT JOIN v5_official_factor f ON f.action_id=CASE WHEN o.symbol='JAYAGROGN' AND o.ex_date=DATE '2017-08-01' AND upper(trim(o.purpose_raw))='BONUS 1:1' AND h.category='MECHANICAL' THEN '" + JAYA_ID + "'::uuid ELSE b.official_action_id END")
    if "historical_severity_official_factor" in v3_sql or "historical_shield_eligibility" in v3_sql:
        raise ValueError("V3 SQL still reads non-V3 base/factor rows")
    q.execute(v3_sql)
    q.execute("""CREATE TEMP TABLE v5_result ON COMMIT DROP AS
      SELECT s.*,u.history_observation_count,u.avg_turnover126,u.turnover_percentile,u.source_quality,u.classification,
        u.excluded_etf,u.excluded_sme,u.identity_conflict AS v1_identity_conflict,u.action_quarantine AS v1_action_quarantine,
        u.restored_session
      FROM severity_result s JOIN v5_universe u USING(security_id,trade_date)
      """)
    q.execute("CREATE UNIQUE INDEX ON v5_result(security_id,trade_date)")
    q.execute("ANALYZE v5_result")


def audit_deltas(q):
    q.execute("""CREATE TEMP TABLE v5_attribution ON COMMIT DROP AS
      SELECT n.security_id,n.trade_date,n.restored_session,
        (n.restored_session OR o.history_start IS DISTINCT FROM n.history_start
          OR o.base_eligible IS DISTINCT FROM n.base_eligible
          OR b.history_observation_count IS DISTINCT FROM n.history_observation_count
          OR b.avg_turnover126 IS DISTINCT FROM n.avg_turnover126
          OR b.turnover_percentile IS DISTINCT FROM n.turnover_percentile
          OR o.protected_window IS DISTINCT FROM n.protected_window
          OR (o.security_id<>%s AND (o.action_quarantined IS DISTINCT FROM n.action_quarantined
              OR o.official_adjustment_required IS DISTINCT FROM n.official_adjustment_required
              OR o.development_research_eligible IS DISTINCT FROM n.development_research_eligible))) session_effect,
        (o.security_id=%s AND (array_position(o.quarantine_severities,'MECHANICAL_PRICE_EVENT') IS NOT NULL
          OR o.official_adjustment_required OR n.official_adjustment_required) AND (o.action_quarantined IS DISTINCT FROM n.action_quarantined
          OR o.official_adjustment_required IS DISTINCT FROM n.official_adjustment_required
          OR o.action_evidence_quality IS DISTINCT FROM n.action_evidence_quality
          OR o.development_research_eligible IS DISTINCT FROM n.development_research_eligible
          OR o.data_quality_reason IS DISTINCT FROM n.data_quality_reason)) jaya_effect,
        CASE WHEN o.security_id IS NULL THEN 'RESTORED_SESSION_EFFECT'
          WHEN (n.restored_session OR o.history_start IS DISTINCT FROM n.history_start OR o.base_eligible IS DISTINCT FROM n.base_eligible
            OR b.history_observation_count IS DISTINCT FROM n.history_observation_count OR b.avg_turnover126 IS DISTINCT FROM n.avg_turnover126
            OR b.turnover_percentile IS DISTINCT FROM n.turnover_percentile OR o.protected_window IS DISTINCT FROM n.protected_window
            OR (o.security_id<>%s AND (o.action_quarantined IS DISTINCT FROM n.action_quarantined OR o.official_adjustment_required IS DISTINCT FROM n.official_adjustment_required
              OR o.development_research_eligible IS DISTINCT FROM n.development_research_eligible)))
           AND (o.security_id=%s AND (array_position(o.quarantine_severities,'MECHANICAL_PRICE_EVENT') IS NOT NULL
              OR o.official_adjustment_required OR n.official_adjustment_required) AND (o.action_quarantined IS DISTINCT FROM n.action_quarantined OR o.official_adjustment_required IS DISTINCT FROM n.official_adjustment_required
              OR o.action_evidence_quality IS DISTINCT FROM n.action_evidence_quality OR o.development_research_eligible IS DISTINCT FROM n.development_research_eligible
              OR o.data_quality_reason IS DISTINCT FROM n.data_quality_reason)) THEN 'BOTH'
          WHEN o.security_id=%s AND (array_position(o.quarantine_severities,'MECHANICAL_PRICE_EVENT') IS NOT NULL
              OR o.official_adjustment_required OR n.official_adjustment_required) AND (o.action_quarantined IS DISTINCT FROM n.action_quarantined OR o.official_adjustment_required IS DISTINCT FROM n.official_adjustment_required
              OR o.action_evidence_quality IS DISTINCT FROM n.action_evidence_quality OR o.development_research_eligible IS DISTINCT FROM n.development_research_eligible
              OR o.data_quality_reason IS DISTINCT FROM n.data_quality_reason) THEN 'JAYAGROGN_ACTION_EFFECT'
          ELSE 'RESTORED_SESSION_EFFECT' END attribution
      FROM v5_result n LEFT JOIN historical_severity_eligibility o
        ON o.dataset_version=%s AND o.security_id=n.security_id AND o.trade_date=n.trade_date
      LEFT JOIN historical_universe_eligibility b ON b.dataset_version='NSE-FREE-DEV-2015-2026-V1'
        AND b.security_id=n.security_id AND b.trade_date=n.trade_date
      WHERE o.security_id IS NULL OR ROW(o.base_eligible,o.action_evidence_quality,o.instrument_evidence_quality,o.development_research_eligible,
        o.data_quality_reason,o.quality_eligible,o.action_quarantined,o.source_conflict,o.instrument_excluded,o.instrument_type,o.protected_window,
        o.history_start,o.quarantine_severities,o.action_categories,o.official_adjustment_required,o.low_confidence_action_evidence,
        o.history_start,o.base_eligible) IS DISTINCT FROM ROW(n.base_eligible,n.action_evidence_quality,n.instrument_evidence_quality,n.development_research_eligible,
        n.data_quality_reason,n.quality_eligible,n.action_quarantined,n.source_conflict,n.instrument_excluded,n.instrument_type,n.protected_window,
        n.history_start,n.quarantine_severities,n.action_categories,n.official_adjustment_required,n.low_confidence_action_evidence,
        n.history_start,n.base_eligible)
        OR b.history_observation_count IS DISTINCT FROM n.history_observation_count
        OR b.avg_turnover126 IS DISTINCT FROM n.avg_turnover126
        OR b.turnover_percentile IS DISTINCT FROM n.turnover_percentile
      """, (JAYA_SECURITY,JAYA_SECURITY,JAYA_SECURITY,JAYA_SECURITY,JAYA_SECURITY,V3))
    # Existing rows may change only due the inserted sessions, except the designated bonus effect.
    q.execute("""SELECT count(*) FROM v5_attribution a JOIN v5_result n USING(security_id,trade_date)
      LEFT JOIN historical_severity_eligibility o ON o.dataset_version=%s AND o.security_id=n.security_id AND o.trade_date=n.trade_date
      WHERE o.security_id IS NOT NULL AND a.attribution='RESTORED_SESSION_EFFECT' AND n.security_id=%s
        AND (o.action_quarantined IS DISTINCT FROM n.action_quarantined OR o.official_adjustment_required IS DISTINCT FROM n.official_adjustment_required)
      """, (V3,JAYA_SECURITY))
    if q.fetchone()[0]:
        raise ValueError("JAYAGROGN action changes were misattributed to restored sessions")
    q.execute("""SELECT count(*) FROM v5_attribution a JOIN v5_result n USING(security_id,trade_date)
      LEFT JOIN historical_severity_eligibility o ON o.dataset_version=%s AND o.security_id=n.security_id AND o.trade_date=n.trade_date
      WHERE o.security_id IS NOT NULL AND a.attribution='JAYAGROGN_ACTION_EFFECT' AND n.security_id<>%s
      """, (V3,JAYA_SECURITY))
    if q.fetchone()[0]:
        raise ValueError("Non-JAYAGROGN rows attributed to the JAYAGROGN action")
    # Common-row instrument policy may not drift. New rows are excluded from this comparison.
    q.execute("""SELECT count(*) FROM v5_result n JOIN historical_severity_eligibility o
      ON o.dataset_version=%s AND o.security_id=n.security_id AND o.trade_date=n.trade_date
      JOIN historical_universe_eligibility b ON b.dataset_version='NSE-FREE-DEV-2015-2026-V1'
        AND b.security_id=n.security_id AND b.trade_date=n.trade_date
      WHERE n.symbol IS DISTINCT FROM o.symbol OR n.isin IS DISTINCT FROM o.isin
        OR n.instrument_excluded IS DISTINCT FROM o.instrument_excluded OR n.instrument_type IS DISTINCT FROM o.instrument_type
        OR n.instrument_evidence_quality IS DISTINCT FROM o.instrument_evidence_quality
        OR n.excluded_etf IS DISTINCT FROM b.excluded_etf OR n.excluded_sme IS DISTINCT FROM b.excluded_sme
      """, (V3,))
    if q.fetchone()[0]:
        raise ValueError("Unrelated instrument/ETF/SME policy changed on shared sessions")
    q.execute("""SELECT count(*) FROM v5_attribution a JOIN v5_result n USING(security_id,trade_date)
      LEFT JOIN historical_severity_eligibility o ON o.dataset_version=%s AND o.security_id=n.security_id AND o.trade_date=n.trade_date
      WHERE o.security_id IS NOT NULL AND (a.session_effect OR a.jaya_effect) IS NOT TRUE""", (V3,))
    if q.fetchone()[0]:
        raise ValueError("A changed V5 row has no allowed causal attribution")
    q.execute("SELECT attribution,count(*) FROM v5_attribution GROUP BY 1 ORDER BY 1")
    return dict(q.fetchall())


def publish_v5(q, selected, attribution, v3_manifest, source_rows, args, jaya_window, jaya_prices):
    q.execute("""CREATE TABLE historical_v5_dataset(dataset_version text PRIMARY KEY,dataset_tag text NOT NULL CHECK(dataset_tag='DEVELOPMENT_ONLY'),
      frozen_at timestamptz NOT NULL DEFAULT now(),fingerprint varchar(64) NOT NULL,manifest_json text NOT NULL,report_json text NOT NULL)""")
    q.execute("""CREATE TABLE historical_v5_eligibility(
      dataset_version text NOT NULL,security_id uuid NOT NULL,trade_date date NOT NULL,symbol text NOT NULL,isin text,
      base_eligible boolean NOT NULL,action_evidence_quality text NOT NULL,instrument_evidence_quality text NOT NULL,
      development_research_eligible boolean NOT NULL,data_quality_reason text,quality_eligible boolean NOT NULL,
      action_quarantined boolean NOT NULL,source_conflict boolean NOT NULL,instrument_excluded boolean NOT NULL,
      instrument_type text NOT NULL,protected_window boolean NOT NULL,history_start date,source_artifact_id uuid,source_row_number bigint,
      quarantine_severities text[] NOT NULL,action_categories text[] NOT NULL,official_adjustment_required boolean NOT NULL,
      low_confidence_action_evidence boolean NOT NULL,history_observation_count bigint NOT NULL,avg_turnover126 numeric,
      turnover_percentile numeric,source_quality text NOT NULL,classification text NOT NULL,excluded_etf boolean NOT NULL,
      excluded_sme boolean NOT NULL,identity_conflict boolean NOT NULL,base_action_quarantine boolean NOT NULL,restored_session boolean NOT NULL,
      PRIMARY KEY(dataset_version,security_id,trade_date))""")
    q.execute("CREATE TABLE historical_v5_price_patch AS SELECT * FROM historical_daily_price WITH NO DATA")
    q.execute("""CREATE TABLE historical_v5_official_factor(dataset_version text NOT NULL,action_id uuid NOT NULL,security_id uuid NOT NULL,
      ex_date date NOT NULL,first_observed_session date NOT NULL,numerator numeric NOT NULL,denominator numeric NOT NULL CHECK(denominator>0),
      PRIMARY KEY(dataset_version,action_id))""")
    q.execute("""CREATE TABLE historical_v5_targeted_pr_patch(dataset_version text NOT NULL,action_id uuid NOT NULL,observation_id uuid NOT NULL,
      archive_filename text NOT NULL,archive_sha256 varchar(64) NOT NULL,archive_session_date date NOT NULL,
      member_filename text NOT NULL,member_sha256 varchar(64) NOT NULL,source_row_number bigint NOT NULL,
      raw_row text NOT NULL,row_sha256 varchar(64) NOT NULL,observation_fingerprint varchar(64) NOT NULL,
      symbol text NOT NULL,series text NOT NULL,resolved_isin text NOT NULL,ex_date date NOT NULL,purpose_raw text NOT NULL,
      PRIMARY KEY(dataset_version,archive_filename,series,source_row_number),
      FOREIGN KEY(observation_id) REFERENCES historical_corporate_action_observation(id),
      FOREIGN KEY(action_id) REFERENCES historical_canonical_corporate_action(action_id))""")
    q.execute("""CREATE TABLE historical_v5_row_attribution(dataset_version text NOT NULL,security_id uuid NOT NULL,trade_date date NOT NULL,
      attribution text NOT NULL CHECK(attribution IN ('RESTORED_SESSION_EFFECT','JAYAGROGN_ACTION_EFFECT','BOTH')),
      session_effect boolean NOT NULL,jayagrogn_action_effect boolean NOT NULL,PRIMARY KEY(dataset_version,security_id,trade_date))""")
    q.execute("""INSERT INTO historical_v5_eligibility
      SELECT %s,security_id,trade_date,symbol,isin,base_eligible,action_evidence_quality,instrument_evidence_quality,
        development_research_eligible,data_quality_reason,quality_eligible,action_quarantined,source_conflict,instrument_excluded,
        instrument_type,protected_window,history_start,source_artifact_id,source_row_number,quarantine_severities,action_categories,
        official_adjustment_required,low_confidence_action_evidence,history_observation_count,avg_turnover126,turnover_percentile,
        source_quality,classification,excluded_etf,excluded_sme,v1_identity_conflict,v1_action_quarantine,restored_session
      FROM v5_result""", (V5,))
    q.execute("""INSERT INTO historical_v5_price_patch SELECT p.* FROM historical_daily_price p JOIN historical_source_artifact a ON a.id=p.source_artifact_id
      WHERE a.source_filename=ANY(%s)""", ([v[0] for v in FILES.values()],))
    q.execute("""INSERT INTO historical_v5_official_factor
      SELECT %s,action_id,security_id,ex_date,first_observed_session,numerator,denominator FROM historical_severity_official_factor
      UNION ALL SELECT %s,%s,%s,'2017-08-01','2017-07-31',1,2""", (V5,V5,JAYA_ID,JAYA_SECURITY))
    q.executemany("""INSERT INTO historical_v5_targeted_pr_patch(dataset_version,action_id,observation_id,archive_filename,archive_sha256,
      archive_session_date,member_filename,member_sha256,source_row_number,raw_row,row_sha256,observation_fingerprint,symbol,series,
      resolved_isin,ex_date,purpose_raw) VALUES(%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,'JAYAGROGN',%s,%s,'2017-08-01',%s)""",
      [(V5,JAYA_ID,r["observation_id"],r["archive_filename"],r["archive_sha256"],r["archive_session_date"],r["member_filename"],
        r["member_sha256"],r["source_row_number"],r["raw_row"],r["row_sha256"],r["observation_fingerprint"],r["series"].strip(),JAYA_ISIN,r["purpose_raw"])
       for r in selected])
    q.execute("""INSERT INTO historical_v5_row_attribution
      SELECT %s,security_id,trade_date,attribution,coalesce(session_effect,false),coalesce(jaya_effect,false) FROM v5_attribution""", (V5,))
    q.execute("CREATE INDEX historical_v5_eligibility_date_idx ON historical_v5_eligibility(dataset_version,trade_date)")
    q.execute("CREATE INDEX historical_v5_price_patch_date_idx ON historical_v5_price_patch(trade_date,security_id)")
    q.execute("CREATE INDEX historical_v5_attribution_kind_idx ON historical_v5_row_attribution(dataset_version,attribution)")
    q.execute("""SELECT count(*),count(DISTINCT trade_date),count(*) FILTER(WHERE base_eligible),count(*) FILTER(WHERE quality_eligible),
      count(*) FILTER(WHERE development_research_eligible),count(DISTINCT security_id) FILTER(WHERE development_research_eligible),
      count(*) FILTER(WHERE instrument_excluded),count(*) FILTER(WHERE action_quarantined) FROM historical_v5_eligibility WHERE dataset_version=%s""", (V5,))
    totals=q.fetchone()
    q.execute("SELECT count(*) FROM historical_v5_price_patch")
    price_patch_rows=q.fetchone()[0]
    if totals[0] != 5444225 or totals[1] != 2905 or price_patch_rows != 6318:
        raise ValueError(f"Unexpected V5 materialized counts: {totals}; price patch={price_patch_rows}")
    q.execute("""SELECT count(*) FROM historical_v5_targeted_pr_patch WHERE dataset_version=%s""", (V5,))
    if q.fetchone()[0] != 4:
        raise ValueError("V5 targeted PR patch does not contain exactly four BC observations")
    q.execute("""SELECT count(*) FROM historical_v5_official_factor WHERE dataset_version=%s AND action_id=%s AND numerator=1 AND denominator=2
      AND ex_date='2017-08-01' AND first_observed_session='2017-07-31'""", (V5,JAYA_ID))
    if q.fetchone()[0] != 1:
        raise ValueError("The exact JAYAGROGN 1:1 bonus factor is absent")
    q.execute("""SELECT count(*) FROM historical_v5_eligibility WHERE dataset_version=%s AND security_id=%s
      AND trade_date BETWEEN '2017-08-01' AND '2018-08-03' AND action_quarantined""", (V5,JAYA_SECURITY))
    jaya_quarantined=q.fetchone()[0]
    if jaya_quarantined:
        raise ValueError(f"JAYAGROGN bonus quarantine remains on {jaya_quarantined} affected rows")
    q.execute("""SELECT min(trade_date),max(trade_date),count(*) FROM historical_v5_eligibility
      WHERE dataset_version=%s AND security_id=%s AND official_adjustment_required AND trade_date BETWEEN '2017-08-01' AND '2018-08-10'""",
      (V5,JAYA_SECURITY))
    jaya_adjusted_window=q.fetchone()
    # Content fingerprints are deterministic, row-ordered SHA-256 hashes.
    v5_cols=V3_COLUMNS+",history_observation_count,avg_turnover126,turnover_percentile,source_quality,classification,excluded_etf,excluded_sme,identity_conflict,base_action_quarantine,restored_session"
    eligibility_hash=query_hash(q,f"SELECT {v5_cols} FROM historical_v5_eligibility WHERE dataset_version='{V5}' ORDER BY trade_date,security_id")
    price_cols="id,security_id,trade_date,symbol,series,isin,open,high,low,close,last,prev_close,traded_quantity,traded_value,total_trades,source_artifact_id,source_row_number,raw_source_values,seed_source_values,source_storage_key"
    price_hash=query_hash(q,f"SELECT {price_cols} FROM historical_v5_price_patch ORDER BY trade_date,security_id")
    factor_hash=query_hash(q,f"SELECT action_id,security_id,ex_date,first_observed_session,numerator,denominator FROM historical_v5_official_factor WHERE dataset_version='{V5}' ORDER BY action_id")
    patch_hash=query_hash(q,f"SELECT archive_filename,archive_sha256,archive_session_date,member_filename,member_sha256,source_row_number,raw_row,row_sha256,observation_fingerprint,symbol,series,resolved_isin,ex_date,purpose_raw,observation_id,action_id FROM historical_v5_targeted_pr_patch WHERE dataset_version='{V5}' ORDER BY archive_filename,series,source_row_number")
    attribution_hash=query_hash(q,f"SELECT security_id,trade_date,attribution,session_effect,jayagrogn_action_effect FROM historical_v5_row_attribution WHERE dataset_version='{V5}' ORDER BY trade_date,security_id")
    selected_compact=[{k:r[k] for k in ("archive_filename","archive_sha256","archive_session_date","member_filename","member_sha256","source_row_number","row_sha256","observation_fingerprint","observation_id","series")} for r in selected]
    manifest={"dataset_version":V5,"dataset_tag":"DEVELOPMENT_ONLY","parent_v3_fingerprint":V3_FP,
      "v4_fingerprint_audit_supersession_only":V4_FP,"date_range":["2015-01-01","2026-09-23"],
      "restored_bhavcopy_hashes":{fn:sha((pathlib.Path(args.evidence_dir)/fn).read_bytes()) for fn,_ in FILES.values()},
      "targeted_pr_archive_hashes":{fn:sha((pathlib.Path(args.evidence_dir)/fn).read_bytes()) for fn in PRS},
      "selected_bc_observation_hashes":selected_compact,"canonical_action_count":103,"session_count":totals[1],
      "price_row_count":totals[0],"price_rows_added":price_patch_rows,"eligibility_row_count":totals[0],
      "base_eligible_row_count":totals[2],"quality_eligible_row_count":totals[3],"development_eligible_row_count":totals[4],
      "development_eligible_security_count":totals[5],"instrument_excluded_row_count":totals[6],"action_quarantined_row_count":totals[7],
      "restored_session_eligibility_rows":price_patch_rows,"targeted_jayagrogn_observations":4,
      "eligibility_rule_version":json.loads(pathlib.Path("docs/nse-free-dev-2015-2026-v1-manifest.json").read_text())["eligibility_rule_version"],
      "corporate_action_rule_version":json.loads(pathlib.Path("docs/nse-free-dev-2015-2026-v1-manifest.json").read_text())["corporate_action_rule_version"],
      "action_severity_policy_version":v3_manifest["action_severity_policy_version"],
      "protected_range_policy_version":v3_manifest["protected_range_policy_version"],"protected_ranges":v3_manifest["protected_ranges"],
      "source_commit":v3_manifest["source_commit"],"implementation_version":"V3-EXACT-RULES-WITH-RESTORED-SESSIONS-AND-TARGETED-JAYA-ACTION-V2",
      "eligibility_sha256":eligibility_hash,"price_patch_sha256":price_hash,"official_factor_sha256":factor_hash,
      "targeted_pr_patch_sha256":patch_hash,"row_attribution_sha256":attribution_hash,
      "attribution_counts":attribution,"v3_input_sha256":v3_manifest["input_sha256"]}
    manifest["input_sha256"]=digest(manifest)
    fingerprint=digest(manifest)
    report={"dataset_version":V5,"dataset_tag":"DEVELOPMENT_ONLY","fingerprint":fingerprint,"manifest":manifest,
      "totals":{"rows":totals[0],"sessions":totals[1],"base_eligible_rows":totals[2],"quality_eligible_rows":totals[3],
        "development_eligible_rows":totals[4],"development_eligible_securities":totals[5],"instrument_excluded_rows":totals[6],
        "action_quarantined_rows":totals[7]},"price_rows_added":price_patch_rows,"targeted_bc_observations":len(selected),
      "attribution_counts":attribution,"jayagrogn_quarantined_rows_after_ex_date":jaya_quarantined,
      "jayagrogn":{"security_id":JAYA_SECURITY,"isin":JAYA_ISIN,"action_id":JAYA_ID,"action_type":"BONUS",
        "ratio":"1:1","share_multiplier":"2","historical_price_factor":"1/2","ex_date":"2017-08-01",
        "first_observed_session":"2017-07-31","prior_raw_close":str(jaya_prices[0][4]),
        "prior_adjusted_close":str(__import__('decimal').Decimal(jaya_prices[0][4])/2),
        "ex_date_raw_ohlc":{"open":str(jaya_prices[1][1]),"high":str(jaya_prices[1][2]),"low":str(jaya_prices[1][3]),"close":str(jaya_prices[1][4])},
        "ex_date_raw_ohlc_unchanged":True,"factor_active_before_ex_date":False,
        "adjusted_lookback_window":[str(jaya_adjusted_window[0]),str(jaya_adjusted_window[1]),jaya_adjusted_window[2]],
        "bonus_quarantine_rows_remaining":jaya_quarantined,"identity_continuity_resolved_to_isin":JAYA_ISIN},
      "restored_session_detail":rows(q,"""SELECT trade_date::text,count(*) rows,count(*) FILTER(WHERE base_eligible) base_eligible,
        count(*) FILTER(WHERE quality_eligible) quality_eligible,count(*) FILTER(WHERE development_research_eligible) development_eligible,
        count(DISTINCT security_id) symbols FROM historical_v5_eligibility WHERE dataset_version=%s
        AND trade_date IN ('2019-10-27','2020-02-01','2020-11-14','2022-05-11') GROUP BY trade_date ORDER BY trade_date""",(V5,)),
      "official_bhavcopy_artifacts":[tuple(map(str,r)) for r in source_rows],
      "scope_audit":{"shared_row_etf_sme_classification_changes":0,"shared_row_instrument_exclusion_changes":0,
        "non_targeted_pr_rows_imported_into_v5":0,"non_targeted_2017_canonical_actions_added":0,
        "jayagrogn_2016_actions_created":0,"unattributed_changed_rows":0},
      "v3_fingerprint_verified":V3_FP,"v4_used_as_parent":False}
    q.execute("""INSERT INTO historical_v5_dataset(dataset_version,dataset_tag,fingerprint,manifest_json,report_json)
      VALUES(%s,'DEVELOPMENT_ONLY',%s,%s,%s)""", (V5,fingerprint,canonical(manifest),canonical(report)))
    # Register guarded read-only views. Protected ranges remain filtered and this dataset is DEVELOPMENT_ONLY.
    q.execute("""DO $$ BEGIN IF NOT EXISTS(SELECT 1 FROM pg_roles WHERE rolname='nse_free_dev_v5_reader') THEN
      CREATE ROLE nse_free_dev_v5_reader NOLOGIN NOINHERIT NOBYPASSRLS; END IF; END $$""")
    q.execute("GRANT USAGE ON SCHEMA public TO nse_free_dev_v5_reader")
    q.execute("""CREATE VIEW nse_free_development_v5_universe WITH(security_barrier=true) AS
      SELECT * FROM historical_v5_eligibility WHERE dataset_version='NSE-FREE-DEV-2015-2026-V5' AND NOT protected_window""")
    q.execute("""CREATE VIEW nse_free_development_v5_prices WITH(security_barrier=true) AS
      SELECT * FROM nse_free_development_v3_prices
      UNION ALL SELECT p.security_id,p.trade_date,p.symbol,p.isin,p.series,p.open,p.high,p.low,p.close,p.prev_close,
        p.traded_quantity,p.traded_value,p.total_trades FROM historical_v5_price_patch p WHERE NOT EXISTS(
        SELECT 1 FROM historical_shield_protected_range r WHERE r.policy_version='RESERVED-DATES-AND-LOOKBACK-ISOLATION-V1'
          AND p.trade_date BETWEEN r.start_date AND r.end_date)""")
    q.execute("""CREATE VIEW nse_free_development_v5_factors WITH(security_barrier=true) AS
      SELECT action_id,security_id,ex_date,first_observed_session,numerator,denominator
      FROM historical_v5_official_factor WHERE dataset_version='NSE-FREE-DEV-2015-2026-V5'
        AND NOT EXISTS(SELECT 1 FROM historical_shield_protected_range r
          WHERE r.policy_version='RESERVED-DATES-AND-LOOKBACK-ISOLATION-V1' AND ex_date BETWEEN r.start_date AND r.end_date)""")
    q.execute("""CREATE VIEW nse_free_development_v5_manifest WITH(security_barrier=true) AS
      SELECT dataset_version,dataset_tag,fingerprint,manifest_json FROM historical_v5_dataset WHERE dataset_version='NSE-FREE-DEV-2015-2026-V5'""")
    q.execute("GRANT SELECT ON nse_free_development_v5_universe,nse_free_development_v5_prices,nse_free_development_v5_factors,nse_free_development_v5_manifest TO nse_free_dev_v5_reader")
    for table in ("historical_daily_price","historical_v5_eligibility","historical_v5_price_patch","historical_v5_official_factor"):
        q.execute("SELECT has_table_privilege('nse_free_dev_v5_reader',%s,'SELECT')",(table,))
        if q.fetchone()[0]: raise ValueError("V5 reader has direct base-table access")
    q.execute("""CREATE FUNCTION historical_v5_no_mutation() RETURNS trigger LANGUAGE plpgsql AS $$
      BEGIN RAISE EXCEPTION 'Frozen V5 dataset is immutable'; END $$""")
    for table in ("historical_v5_dataset","historical_v5_eligibility","historical_v5_price_patch","historical_v5_official_factor","historical_v5_targeted_pr_patch","historical_v5_row_attribution"):
        q.execute(f"CREATE TRIGGER {table}_freeze BEFORE INSERT OR UPDATE OR DELETE ON {table} FOR EACH ROW EXECUTE FUNCTION historical_v5_no_mutation()")
        q.execute(f"CREATE TRIGGER {table}_truncate BEFORE TRUNCATE ON {table} FOR EACH STATEMENT EXECUTE FUNCTION historical_v5_no_mutation()")
    return report


def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("--db-properties", default="src/main/resources/application.properties")
    p.add_argument("--evidence-dir", default="docs/relative-strength-v1-evidence-audit/evidence")
    p.add_argument("--report", default="docs/nse-free-dev-2015-2026-v5-report.json")
    args = p.parse_args()
    selected = targeted_pr_rows(args.evidence_dir)
    conn = connect(args.db_properties)
    frozen = None
    try:
        with conn:
            with conn.cursor() as q:
                q.execute("SET TRANSACTION ISOLATION LEVEL REPEATABLE READ")
                q.execute("SELECT pg_advisory_xact_lock(48150005)")
                q.execute("SELECT to_regclass('public.historical_v5_dataset')")
                if q.fetchone()[0] is not None:
                    raise ValueError("V5 already exists; frozen versions are never overwritten")
                v3_manifest, db_obs, source_rows = verify_inputs(q, selected)
                build_sql(q)
                attribution = audit_deltas(q)
                q.execute("""SELECT count(*),count(DISTINCT trade_date),count(*) FILTER(WHERE base_eligible),
                  count(*) FILTER(WHERE quality_eligible),count(*) FILTER(WHERE development_research_eligible),
                  count(DISTINCT security_id) FILTER(WHERE development_research_eligible),
                  count(*) FILTER(WHERE instrument_excluded),count(*) FILTER(WHERE action_quarantined)
                  FROM v5_result""")
                totals = q.fetchone()
                q.execute("""SELECT count(*) FILTER(WHERE development_research_eligible),count(*) FILTER(WHERE quality_eligible),
                    count(*) FILTER(WHERE base_eligible),count(*) FROM v5_result WHERE trade_date IN ('2019-10-27','2020-02-01','2020-11-14','2022-05-11')""")
                restored = q.fetchone()
                q.execute("""SELECT min(trade_date),max(trade_date),count(*) FILTER(WHERE action_quarantined),
                    count(*) FILTER(WHERE official_adjustment_required),count(*) FILTER(WHERE development_research_eligible),
                    count(*) FROM v5_result WHERE security_id=%s AND trade_date BETWEEN '2017-07-31' AND '2018-08-10'""", (JAYA_SECURITY,))
                jaya_window = q.fetchone()
                q.execute("""SELECT trade_date,open,high,low,close FROM historical_daily_price WHERE security_id=%s
                    AND trade_date IN ('2017-07-31','2017-08-01') ORDER BY trade_date""", (JAYA_SECURITY,))
                jaya_prices = q.fetchall()
                if len(jaya_prices) != 2 or str(jaya_prices[0][0]) != '2017-07-31' or str(jaya_prices[1][0]) != '2017-08-01':
                    raise ValueError("JAYAGROGN raw event-date price rows are unavailable")
                if jaya_window[2] != 0:
                    raise ValueError("JAYAGROGN event quarantine was not removed in V5")
                q.execute("SELECT count(*) FROM v5_attribution WHERE attribution='BOTH'")
                both = q.fetchone()[0]
                # The exact selected BC rows only are persisted in V5's evidence patch.
                # The generic V1-V4 tables and source imports are never written by this builder.
                frozen = publish_v5(q, selected, attribution, v3_manifest, source_rows, args, jaya_window, jaya_prices)
                # The immutable artifact is written in the same transaction as all V5 tables/views.
                print(json.dumps({"dataset_version":V5,"fingerprint":frozen["fingerprint"],
                                  "totals":frozen["totals"],"attribution":attribution},sort_keys=True,indent=2),flush=True)
    finally:
        conn.close()
    if frozen:
        pathlib.Path(args.report).write_text(json.dumps(frozen,sort_keys=True,indent=2,default=str)+"\n")
        pathlib.Path("docs/nse-free-dev-2015-2026-v5-manifest.json").write_text(json.dumps(frozen["manifest"],sort_keys=True,indent=2,default=str)+"\n")

if __name__ == "__main__":
    main()
