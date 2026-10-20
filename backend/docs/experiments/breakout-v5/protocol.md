# Breakout V5 — locked before outcomes

Dataset: NSE-RESEARCH-2023PREFIX-V1, manifest SHA-256 d47f50a9844f3c65b117a7fd03d58007b6744fb6459813fb77408303ca9ec6c3.

Calendar split uses floor(307 * 2 / 3): DEV-A 2024-01-04..2024-10-29, 204 sessions; DEV-B 2024-10-30..2025-03-27, 103 sessions. Histories and outcome simulation are truncated at each fold end. Pre-fold prices are warmup only; no positions cross folds. Incomplete trades are censored, not forcibly closed. DEV-B is internally reserved, not claimed to be historically untouched: its 2025 portion overlaps earlier research. Neither NEW FORWARD nor NEW HISTORICAL HOLDOUT may be used.

Only the pinned DEVELOPMENT payload and frozen per-session eligibility may supply research inputs. No database, paper service, external price provider or other payload is opened for strategy research. Snapshot integrity verification may hash sealed bytes without analyzing them. Baseline uses the unchanged production pipeline and simulator, keeping only eligible actionable BREAKOUT plans. Pullback is not simulated. Each signal is simulated independently as in the existing research engine; these are not portfolio returns.

## Two concepts, no threshold search

Both concepts start from the same eligible actionable Baseline BREAKOUT signal. Resistance is the prior 20-session maximum high. Require a trailing base of at least five bars whose total high-low width is at most three signal ATR, with at least two separated touch episodes within 0.25 ATR of resistance inside that base. These are fixed inherited structural definitions, not fitted thresholds.

HOLD: T+1 completed close strictly above frozen resistance.
CONTINUATION: T+1 completed close strictly above T signal high.

Both require eligibility at T+1 (known before entry), then T+2 actual open strictly above resistance. There is no resting limit, same-day retest assumption, or favorable cap on an opening gap. Entry decisions never use T+2 high/low/close/volume or later data. An invalid outcome bar is unavailable, never silently treated as a successful nontrade.

Reuse the existing experimental daily-open mechanics: stop below min(resistance, T low, T+1 low) by 0.25 signal ATR, at least 1 ATR below entry, reject risk over 3 ATR. Target1 2R, target2 3R capped by nearest prior-60-session overhead high above entry; reject target1 reward/risk below 1.5. Full exit at target1, maximum 20 holding sessions; entry/exit slippage 5/5 bps and fees 10 bps per side. Adverse-first for same-bar stop/target ambiguity. These are experimental rules; production Baseline remains unchanged. No indicator or numeric threshold optimization.

## Selection gates fixed before DEV-A diagnosis

A concept must have at least 40 completed trades, 20 completed-trade symbols, and entries across at least six distinct calendar months. No symbol may account for more than 15% of completed trades. Require positive net expectancy, PF at least 1.10, expectancy at least 0.10R above Baseline, and first-three-session stop rate no worse than Baseline. Expectancy must remain positive after separately removing the five best trades and the two best contributing symbols. These are minimum evidence checks, not statistical significance. If neither passes, select NONE and keep DEV-B locked. If both pass, choose higher expectancy after excluding the five best trades; HOLD wins an exact tie. No third concept or revisions after results.

Before any DEV-B read for analysis, freeze the one selection plus dataset, protocol and executable source hashes. DEV-B permits one claimed run only with the unchanged selection. Confirmation requires at least 20 completions, 12 symbols, three entry months, no symbol over 20%, positive expectancy/PF >=1.10, expectancy above Baseline, and positive expectancy after separately excluding the best three trades and top two symbols. Below breadth/sample gates: INCONCLUSIVE. Adequate sample but failed performance: REJECTED. Passing all: READY_FOR_NEW_FORWARD. With no DEV-A candidate: INCONCLUSIVE if concepts fail sample/breadth gates; otherwise REJECTED.

Report signals/fills/completions/censoring, distinct symbols, wins/losses, win rate, average win/loss, expectancy/mean/median R, PF, stop/target/timeout, holding, first-three-session stops, never +0.5R bounds, fill reduction and concentration. Full-bar highs give a lower bound on never reaching +0.5R; intraday entry/exit ordering remains ambiguous. Outcomes and MFE are diagnosis only. Post-entry failure conditions must never be used as signal-time filters.
