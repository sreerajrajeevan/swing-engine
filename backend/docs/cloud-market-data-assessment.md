# Cloud daily market-data provider assessment

Assessment date: 2026-10-28. No provider token was used and no market data was fetched.

## Angel One SmartAPI

The current documentation is not fully consistent. A SmartAPI moderator's recent forum response says static IP is required for all SmartAPI access, while an earlier SmartAPI admin announcement says static IP is not mandatory for APIs other than Orders and GTT. Standard GitHub-hosted runners do not provide a fixed egress IP; GitHub recommends larger runners with static IP or self-hosted runners where allowlisting is needed. Treat Angel One access from the standard free runner as unverified and unreliable until an account-specific market-data call succeeds from the runner or Angel One confirms the requirement in writing.

References:
- https://smartapi.angelone.in/smartapi/forum/topic/5671/asking-for-static-ip-for-getting-api-for-historical-data/7
- https://smartapi.angelone.in/smartapi/forum/topic/5352/static-ip-based-api-keys-now-live-old-flow-still-supported-temporarily/10
- https://docs.github.com/en/actions/reference/runners/github-hosted-runners

## Candidate: Upstox Analytics Token

Upstox currently documents a free, one-year Analytics Token that is read-only and cannot place, modify, or cancel orders. It permits the Market Quote and Historical Data GET APIs from any server without static-IP registration. Its V3 daily candle API documents history from January 2000, but requires one instrument key per request. The published standard API limit is 50 requests/second, 500/minute, and 2,000/30 minutes; a 500-symbol batch is within the documented 30-minute count if spread conservatively.

The candle response documents timestamp, OHLC, volume, and open interest. It does not document turnover, total trades, or a corporate-action event/ratio feed. No uptime/SLA commitment or explicit data-adjustment convention was established in this assessment. Before replacing Angel One, a separate adapter must verify instrument-key coverage, raw/unadjusted price behavior around known actions, completed-session finality, field compatibility, and per-symbol completeness. Keep the existing action evidence pipeline authoritative.

References:
- https://upstox.com/developer/api-documentation/analytics-token/
- https://upstox.com/developer/api-documentation/v3/get-historical-candle-data/
- https://upstox.com/developer/api-documentation/rate-limiting/

## Official NSE UDiFF Common Bhavcopy

NSE publishes CM UDiFF Common Bhavcopy Final through All Reports, and its circulars identify the transition to UDiFF in 2024. The official final bhavcopy is useful evidence for end-of-day OHLCV, identifiers/series, turnover/trade fields present in the report schema, and session validation. It is not itself a full corporate-action ratio feed; PR/issuer evidence is still needed for mechanical adjustments.

However, NSE's current website Terms of Use prohibit systematic or automated data collection and prohibit use of website data for virtual trading/simulation. Therefore this project must not automate downloading UDiFF/All Reports for paper-trading prices unless NSE grants permission or a suitable data license is obtained. A downloadable report is not by itself a grant for automated collection or paper-simulation use.

References:
- https://www.nseindia.com/all-reports?type=-
- https://www.nseindia.com/static/nse-terms-of-use
- https://www.nseindia.com/static/market-data/nse-data-policy
- https://nsearchives.nseindia.com/content/circulars/INVG61787.pdf

## Recommendation and current state

Prefer evaluating the Upstox Analytics Token as the next no-static-IP, read-only candidate. Do not switch providers until a controlled sample matches approved source data, missing/stale/security-change cases are handled, and the account's applicable terms permit this private paper-evaluation use. Do not automate NSE website collection under current published terms. No provider has yet passed a live GitHub-runner authentication, coverage, finality, or corporate-action validation.
