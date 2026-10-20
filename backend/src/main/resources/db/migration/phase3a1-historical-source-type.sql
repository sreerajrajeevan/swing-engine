-- Explicit PostgreSQL historical-only migration. Hibernate update does not widen existing enum checks.
ALTER TABLE historical_source_artifact DROP CONSTRAINT IF EXISTS historical_source_artifact_source_type_check;
ALTER TABLE historical_source_artifact ADD CONSTRAINT historical_source_artifact_source_type_check
 CHECK (source_type IN ('NSE_CM_BHAVCOPY', 'PR_ZIP'));
