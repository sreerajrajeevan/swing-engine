#!/usr/bin/env python3
"""Read-only supplementary source-coverage/growth audit of the frozen V2."""
import argparse,json,pathlib
from DevelopmentShield import VERSION,BASE,RANGES
from DevelopmentUniverse import rows,digest
from NsedataSeedImport import connect

def audit(conn):
 with conn.cursor() as c:
  c.execute('SET TRANSACTION READ ONLY')
  c.execute('SELECT fingerprint,manifest_json FROM historical_shield_dataset WHERE dataset_version=%s',(VERSION,));record=c.fetchone()
  if not record or digest(json.loads(record[1]))!=record[0]:raise ValueError('Frozen V2 manifest failed')
  coverage=rows(c,"""WITH daily AS(SELECT trade_date,count(*) price_rows,count(DISTINCT security_id) identities,
  count(*) FILTER(WHERE source_quality='OFFICIAL_NSE') official_rows FROM historical_universe_eligibility
  WHERE dataset_version='NSE-FREE-DEV-2015-2026-V1' GROUP BY trade_date)
  SELECT extract(year FROM trade_date)::int AS "year",count(*) observed_sessions,
  sum(price_rows) raw_observations,sum(official_rows) official_anchor_rows,
  min(identities) observed_identity_min,percentile_cont(.5) WITHIN GROUP(ORDER BY identities) observed_identity_median,max(identities) observed_identity_max
  FROM daily GROUP BY 1 ORDER BY 1""")
  first=rows(c,"""WITH identities AS(SELECT security_id,min(trade_date) first_observed,
  min(trade_date) FILTER(WHERE eligible) first_eligible,max(trade_date) last_observed
  FROM historical_universe_eligibility WHERE dataset_version='NSE-FREE-DEV-2015-2026-V1' GROUP BY security_id),
  firsts AS(SELECT extract(year FROM first_observed)::int AS "year",count(*) first_observed_identity_segments,
  count(*) FILTER(WHERE first_observed='2015-01-01') snapshot_start_cohort FROM identities GROUP BY 1)
  SELECT * FROM firsts ORDER BY 1""")
  gaps=rows(c,"""WITH previous AS(SELECT trade_date,lag(trade_date) OVER(PARTITION BY security_id ORDER BY trade_date) prior_date
  FROM historical_universe_eligibility WHERE dataset_version='NSE-FREE-DEV-2015-2026-V1')
  SELECT extract(year FROM trade_date)::int AS "year",count(*) gaps_over_30_calendar_days
  FROM previous WHERE trade_date-prior_date>30 GROUP BY 1 ORDER BY 1""")
  c.execute('SELECT report_json FROM historical_shield_dataset WHERE dataset_version=%s',(VERSION,));report=json.loads(c.fetchone()[0])
  hinted=rows(c,"SELECT upstream_source,source_classification,count(*) observations FROM historical_third_party_action_observation GROUP BY 1,2 ORDER BY 1,2")
  diag=rows(c,"""SELECT d.symbol,d.trade_date,d.prior_date,d.prior_close,d.raw_open,d.raw_close,d.open_ratio,d.close_ratio,d.mechanical_ratio_hint,
  d.prior_security_id=d.security_id same_identity
  FROM historical_shield_discontinuity d JOIN historical_shield_eligibility e USING(dataset_version,security_id,trade_date)
  WHERE d.dataset_version='NSE-FREE-DEV-2015-2026-V2' AND d.evidence_class='UNEXPLAINED' AND NOT e.protected_window AND NOT EXISTS(SELECT 1 FROM historical_shield_protected_range rp WHERE rp.policy_version='RESERVED-DATES-AND-LOOKBACK-ISOLATION-V1' AND d.prior_date BETWEEN rp.start_date AND rp.end_date)
  ORDER BY least(d.open_ratio,d.close_ratio),d.trade_date,d.security_id LIMIT 25""")
  earliest=rows(c,"SELECT min(trade_date) first_accessible_eligible_session,max(trade_date) last_accessible_eligible_session FROM historical_shield_eligibility WHERE dataset_version='NSE-FREE-DEV-2015-2026-V2' AND development_research_eligible")
  byyear={x['year']:dict(x) for x in coverage}
  for key,values in [('first_observations',first),('history_maturation',report['growth']),('disappearing_identity_segments',report['disappearing_histories']),('long_raw_gaps',gaps),('universe_comparison',report['yearly'])]:
   for item in values:byyear.setdefault(item['year'],{'year':item['year']})[key]=item
  for y,r in byyear.items():
   r['listing_attribution']='UNVERIFIED: first observations cannot distinguish listings, identity changes and vendor coverage'
   r['coverage_growth_review_required']=bool(r.get('first_observations',{}).get('first_observed_identity_segments',0))
  return {'dataset_version':VERSION,'fingerprint':record[0],'yearly_growth_and_source_coverage':[byyear[y] for y in sorted(byyear)],
  'action_source_classifications':hinted,'unexplained_unprotected_discontinuity_samples':diag,
  'accessible_period':earliest,'notes':['Inactive/disappearing identity segments are not verified delistings.',
  'Coverage gaps are calendar-day diagnostics, not canonical missing-session certification.',
  'No strategy outcomes were queried; protected raw samples are omitted.']}

def main():
 p=argparse.ArgumentParser(description=__doc__);p.add_argument('--db-properties',default='src/main/resources/application.properties');p.add_argument('--report',required=True);a=p.parse_args()
 c=connect(a.db_properties)
 try:r=audit(c)
 finally:c.close()
 pathlib.Path(a.report).write_text(json.dumps(r,indent=2,sort_keys=True,default=str)+'\n')
 print('Supplemental coverage/growth audit saved')
if __name__=='__main__':main()
