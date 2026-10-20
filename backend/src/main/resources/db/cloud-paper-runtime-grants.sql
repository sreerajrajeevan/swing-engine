-- Run as the Neon project owner after the one-time paper-bootstrap workflow.
-- First create a separate login role named swing_paper_runtime in the Neon console.
-- Set its password in the console; never put it in Git or SQL history.
-- This grants DML only on live operational tables. historical_* research tables
-- and all frozen/protected research data remain inaccessible to the runner.

DO $$ BEGIN
  EXECUTE format('GRANT CONNECT ON DATABASE %I TO swing_paper_runtime', current_database());
END $$;
GRANT USAGE ON SCHEMA public TO swing_paper_runtime;

GRANT SELECT, INSERT, UPDATE, DELETE ON TABLE
  public.stocks,
  public.daily_price,
  public.daily_indicator,
  public.paper_journal,
  public.paper_signal,
  public.paper_trade,
  public.paper_portfolio,
  public.paper_position,
  public.paper_portfolio_ledger
TO swing_paper_runtime;

DO $$
DECLARE
  table_name text;
  sequence_name text;
BEGIN
  FOREACH table_name IN ARRAY ARRAY[
    'stocks', 'daily_price', 'daily_indicator', 'paper_journal', 'paper_signal',
    'paper_trade', 'paper_portfolio', 'paper_position', 'paper_portfolio_ledger'
  ] LOOP
    sequence_name := pg_get_serial_sequence(format('public.%I', table_name), 'id');
    IF sequence_name IS NOT NULL THEN
      EXECUTE format('GRANT USAGE, SELECT, UPDATE ON SEQUENCE %s TO swing_paper_runtime', sequence_name);
    END IF;
  END LOOP;
END $$;
