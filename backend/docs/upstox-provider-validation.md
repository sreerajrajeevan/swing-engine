# Upstox read-only provider validation

This adapter is deliberately isolated from Angel One, `DailyPriceService`, the application database, strategy execution, and paper trading. It issues only GET requests to Upstox Historical Candle V3 and returns the provider's daily OHLCV fields. It never creates or updates `DailyPrice` rows.

## BASELINE_V1 data needs

The current BASELINE_V1 analysis consumes daily open/high/low/close and volume. Indicators such as EMA, RSI, MACD, ADX, ATR, relative volume and OBV are recalculated inside the engine. The production price entity does not carry turnover or total-trade count; the Upstox adapter intentionally does not synthesize these fields or corporate actions.

The existing strategy/risk path also expects causally complete history, valid bars, a safe latest completed session, and known corporate-action/discontinuity handling. Upstox's public V3 candle contract provides timestamp, OHLC, volume and open interest, but its documentation does not define whether daily OHLC is adjusted for corporate actions or expose a finality marker. Therefore returned bars are not approved as raw production prices by this validation.

## Manual GitHub Actions run

The workflow is manual-only and restricted to `build-with-ai`. It has no schedule and no database credentials. Choose a historical range at least one year long and ending before today's Asia/Kolkata date. The probe tests five current NSE equities by ISIN-based instrument key (RELIANCE, TCS, INFY, HDFCBANK, SBIN), reports returned date coverage, and requires successful response parsing. This is a representative sample, not proof of coverage for every stock or historical symbol.

Add the token to repository Actions secrets as `UPSTOX_ANALYTICS_TOKEN`. The workflow never prints it. It runs `./gradlew test check` and then `./gradlew validateUpstoxProvider -PfromDate=YYYY-MM-DD -PtoDate=YYYY-MM-DD`. The task runs as a plain Java process; it does not start Spring Boot, read Neon configuration, access the database, refresh market data, or trade.

## Constraints and remaining validation

- V3 documents daily history from January 2000 with a maximum ten-year range per request. One request is made for each sample instrument.
- The Analytics Token is read-only for supported GET endpoints; historical-data access does not require a static IP. It is a sensitive credential with a documented one-year validity.
- Upstox documents its standard historical-candle limit as 50 requests/second, 500/minute and 2,000/30 minutes. This probe makes five sequential requests.
- Its current BOD instrument list excludes delisted securities. Historical access for discontinued names and historical symbol/ISIN resolution remain unproven.
- The API docs do not promise unadjusted prices or finalized daily candles. Validate raw/adjustment behavior against official NSE bhavcopies around known actions, and repeat reads after completion, before considering production use.
- No turnover, trade count, or corporate-action values are returned or manufactured by this adapter.
- No automatic source switch or fallback is implemented. Angel One remains the production provider.
