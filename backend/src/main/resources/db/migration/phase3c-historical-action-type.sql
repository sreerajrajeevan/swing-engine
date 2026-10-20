-- Widen only the historical canonical action type check.
ALTER TABLE historical_canonical_corporate_action DROP CONSTRAINT IF EXISTS historical_canonical_corporate_action_action_type_check;
ALTER TABLE historical_canonical_corporate_action ADD CONSTRAINT historical_canonical_corporate_action_action_type_check CHECK (action_type IN ('SPLIT','REVERSE_SPLIT','BONUS','COMBINED_MECHANICAL','DIVIDEND','RIGHTS','MERGER','DEMERGER','CAPITAL_REDUCTION','NAME_OR_SYMBOL_CHANGE','AGM','INTEREST','OTHER','UNKNOWN'));
