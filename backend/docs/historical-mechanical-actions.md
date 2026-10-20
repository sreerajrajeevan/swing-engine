# Phase 3C: exact mechanical components

Only anchored, fully parsed PURPOSE text is eligible. Supported forms are `BONUS a:b`, `FV SPLT FRM RS old TO RS new`, `FV SPLT FRM RS old TO RE 1`, and the short `FV SPL old TO new`. Slash-separated components belong to a single PURPOSE; every component must parse or the entire event is quarantined. Independent canonical events sharing an ex-date remain separate.

`historical_canonical_action_component` stores action_id, component_index, component_type, operand_a and operand_b. Exact reduced rational price/share factors are derived from these immutable source operands: bonus b/(a+b), split new/old; share multiplier is the reciprocal. Products use BigInteger rational arithmetic; DECIMAL128 is used only to present/apply a decimal result for nonterminating fractions, never to estimate operands or multiply rounded factors.

Raw prices/observations are untouched. Eligibility still requires CONFIRMED, a resolved security, exact operands, observed evidence by evaluation date, and evaluation on/after ex-date. Only dates strictly before ex-date are projected with factors. The historical-only SQL migration widens the canonical action enum check on existing PostgreSQL databases; Hibernate creates the new component table.

## Existing PR020115 validation (no downloads)

119 raw observations, 102 canonical actions; 17 cross-series collapses; 0 repeated-day collapses. Confirmed 8, ambiguous 90, unresolved identities 4; six parsed mechanical actions, zero unparsed mechanical actions; 97 quarantine-required actions. Canonicalization rerun preserved IDs/counts, acceptance gate passed.

- BERGEPAINT: ex-date 2015-01-08, observed 2015-01-02, resolved security b6f26b7b-3f3a-4870-a804-f9778c4ffa38; split 2→1, factor 1/2, multiplier 2. Now CONFIRMED.
- MINDACORP: ex-date 2015-01-05, observed 2015-01-02; bonus 1:1 and split 10→2; combined factor 1/10, multiplier 10. UNRESOLVED_IDENTITY / NO_PRICE_EVIDENCE; QUARANTINE. No identity inferred.
- GODREJIND: ex-date 2015-01-05, observed 2015-01-02, resolved security ea7b5122-8084-4546-8bb3-97ad3bec2fc1; bonus 1:1250, factor 1250/1251, multiplier 1.0008. CONFIRMED; best available resolved bonus candidate, though its tiny adjustment makes it a weaker numerical demonstration than a 1:1 bonus.

GODREJIND real-price validation needs the existing 2015-01-02 pre-ex row and 2015-01-05 ex-date row. The latter CSV already exists in `/tmp/nse-phase3b/cm05JAN2015bhav.csv`; no additional download is required. Price validation has not been claimed in this phase. BERGEPAINT would need 2015-01-07 and 2015-01-08 CSVs. MINDACORP needs actual causal identity evidence first; downloading dates alone does not authorize identity inference.
