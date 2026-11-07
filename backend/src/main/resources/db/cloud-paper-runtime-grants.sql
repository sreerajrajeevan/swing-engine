-- Apply as the Neon database owner after creating the restricted login with SQL.
-- The login must be created through Neon SQL Editor, not Console/API/CLI, because
-- those role-creation paths grant neon_superuser membership.
--
-- This script does not create or assign a password. It only grants the existing
-- application runtime permissions to swing_paper_runtime_limited.
-- No historical_*, research_*, frozen_*, or universe_eligibility tables are
-- granted. Raw historical data and protected research datasets stay isolated.

BEGIN;

DO $guard$
DECLARE
  runtime_role_oid oid;
BEGIN
  SELECT oid INTO runtime_role_oid
  FROM pg_roles
  WHERE rolname = 'swing_paper_runtime_limited';

  IF runtime_role_oid IS NULL THEN
    RAISE EXCEPTION 'swing_paper_runtime_limited does not exist; create it through Neon SQL Editor first'
      USING ERRCODE = '42704';
  END IF;

  IF NOT EXISTS (
    SELECT 1 FROM pg_roles
    WHERE oid = runtime_role_oid
      AND rolcanlogin
      AND NOT rolinherit
      AND NOT rolsuper
      AND NOT rolcreatedb
      AND NOT rolcreaterole
      AND NOT rolreplication
      AND NOT rolbypassrls
  ) THEN
    RAISE EXCEPTION 'swing_paper_runtime_limited is not a restricted NOINHERIT login'
      USING ERRCODE = '42501';
  END IF;

  IF EXISTS (
    SELECT 1 FROM pg_roles granted
    WHERE granted.oid <> runtime_role_oid
      AND pg_has_role(runtime_role_oid, granted.oid, 'MEMBER')
  ) THEN
    RAISE EXCEPTION 'swing_paper_runtime_limited has a direct or transitive role membership'
      USING ERRCODE = '42501';
  END IF;
END
$guard$;

REVOKE ALL PRIVILEGES ON DATABASE neondb FROM swing_paper_runtime_limited;
GRANT CONNECT ON DATABASE neondb TO swing_paper_runtime_limited;

REVOKE ALL PRIVILEGES ON SCHEMA public FROM swing_paper_runtime_limited;
GRANT USAGE ON SCHEMA public TO swing_paper_runtime_limited;

REVOKE ALL PRIVILEGES ON ALL TABLES IN SCHEMA public FROM swing_paper_runtime_limited;
REVOKE ALL PRIVILEGES ON ALL SEQUENCES IN SCHEMA public FROM swing_paper_runtime_limited;

GRANT SELECT ON TABLE public.stocks TO swing_paper_runtime_limited;
GRANT SELECT, INSERT ON TABLE public.daily_price, public.daily_indicator TO swing_paper_runtime_limited;
GRANT SELECT, INSERT, UPDATE ON TABLE
  public.paper_journal,
  public.paper_signal,
  public.paper_trade,
  public.paper_portfolio,
  public.paper_position
TO swing_paper_runtime_limited;
GRANT SELECT, INSERT ON TABLE public.paper_portfolio_ledger TO swing_paper_runtime_limited;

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
      EXECUTE format('GRANT USAGE ON SEQUENCE %s TO swing_paper_runtime_limited', sequence_name);
    END IF;
  END LOOP;
END
$sequences$;

COMMIT;
