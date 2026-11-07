-- Run once as the Neon database owner after operational bootstrap.
-- The application login must be a separate role; never use an owner credential
-- in GitHub Actions. This script intentionally refuses a runtime role that
-- inherits any group role (including neon_superuser).
--
-- Runtime access is limited to the existing production application tables.
-- No historical_*, research_*, frozen_*, or universe_eligibility tables are
-- granted. Raw historical data and protected research datasets stay isolated.

BEGIN;

DO $guard$
BEGIN
  IF EXISTS (
    SELECT 1
    FROM pg_auth_members membership
    WHERE membership.member = (
      SELECT oid FROM pg_roles WHERE rolname = 'swing_paper_runtime'
    )
  ) THEN
    RAISE EXCEPTION 'swing_paper_runtime has a role membership; remove it before granting runtime access'
      USING ERRCODE = '42501';
  END IF;
END
$guard$;

ALTER ROLE swing_paper_runtime
  LOGIN INHERIT NOSUPERUSER NOCREATEDB NOCREATEROLE NOREPLICATION NOBYPASSRLS;

REVOKE ALL PRIVILEGES ON DATABASE neondb FROM swing_paper_runtime;
GRANT CONNECT ON DATABASE neondb TO swing_paper_runtime;

REVOKE ALL PRIVILEGES ON SCHEMA public FROM swing_paper_runtime;
GRANT USAGE ON SCHEMA public TO swing_paper_runtime;

REVOKE ALL PRIVILEGES ON ALL TABLES IN SCHEMA public FROM swing_paper_runtime;
REVOKE ALL PRIVILEGES ON ALL SEQUENCES IN SCHEMA public FROM swing_paper_runtime;

GRANT SELECT ON TABLE public.stocks TO swing_paper_runtime;
GRANT SELECT, INSERT ON TABLE public.daily_price, public.daily_indicator TO swing_paper_runtime;
GRANT SELECT, INSERT, UPDATE ON TABLE
  public.paper_journal,
  public.paper_signal,
  public.paper_trade,
  public.paper_portfolio,
  public.paper_position
TO swing_paper_runtime;
GRANT SELECT, INSERT ON TABLE public.paper_portfolio_ledger TO swing_paper_runtime;

DO $sequences$
DECLARE
  table_name text;
  sequence_name text;
BEGIN
  FOREACH table_name IN ARRAY ARRAY[
    'daily_price', 'daily_indicator', 'paper_journal', 'paper_signal',
    'paper_trade', 'paper_portfolio', 'paper_position', 'paper_portfolio_ledger'
  ] LOOP
    sequence_name := pg_get_serial_sequence(format('public.%I', table_name), 'id');
    IF sequence_name IS NOT NULL THEN
      EXECUTE format('GRANT USAGE ON SEQUENCE %s TO swing_paper_runtime', sequence_name);
    END IF;
  END LOOP;
END
$sequences$;

COMMIT;
