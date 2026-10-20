"""Admit exact-symbol official 2022 bars only when the 2023 seam is verified."""
import csv
import hashlib
import json
from collections import Counter, defaultdict
from decimal import Decimal
from pathlib import Path

ROOT = Path("build/reports/historical-2022")
NSE = ROOT / "nse-official"
OUT = ROOT / "verified"
OUT.mkdir(parents=True, exist_ok=True)
FIELDS = ["OPEN_PRICE", "HIGH_PRICE", "LOW_PRICE", "CLOSE_PRICE", "TTL_TRD_QNTY"]

official = defaultdict(dict)
for path in sorted(NSE.glob("*.csv")):
    for source in csv.DictReader(path.open()):
        row = {k.strip(): v.strip() for k, v in source.items()}
        if row["SERIES"] not in ("EQ", "BE", "BZ"):
            continue
        official[row["SYMBOL"]].setdefault(path.stem, []).append(row)

jan2023 = defaultdict(list)
seam_path = Path("build/reports/historical-2023/nse-official/2023-01-02.csv")
for source in csv.DictReader(seam_path.open()):
    row = {k.strip(): v.strip() for k, v in source.items()}
    if row["SERIES"] in ("EQ", "BE", "BZ"):
        jan2023[row["SYMBOL"]].append(row)

stored = defaultdict(list)
for row in csv.DictReader((ROOT / "stored-seams.csv").open()):
    stored[row["symbol"]].append(row)
universe = json.loads((ROOT / "universe.json").read_text())
approved_2023 = {line.split("\t")[0] for line in
                 Path("docs/historical-2023/official-approved-symbols.tsv").read_text().splitlines() if line}
source_urls = {row["date"]: row["url"] for row in
               json.loads((ROOT / "official-source-manifest.json").read_text())}

accepted, report, events = [], [], []
for symbol in universe:
    reason, data = "", []
    rows = official.get(symbol, {})
    if symbol not in approved_2023:
        reason = "NO_CLEAN_2023_CONTINUATION"
    days = sorted(rows)
    if not reason and not days:
        reason = "NO_2022_EXACT_SYMBOL"
    elif not reason and any(len(rows[date]) != 1 for date in days):
        reason = "AMBIGUOUS_SERIES"
    elif not reason and days[-1] != "2022-12-30":
        reason = "INCOMPLETE_YEAR_END_CONTINUITY"
    elif not reason and len(jan2023.get(symbol, [])) != 1:
        reason = "NO_UNIQUE_2023_SEAM"
    elif not reason and Decimal(rows[days[-1]][0]["CLOSE_PRICE"]) != Decimal(jan2023[symbol][0]["PREV_CLOSE"]):
        reason = "YEAR_BOUNDARY_PREVIOUS_CLOSE_MISMATCH"
    if not reason:
        for date in days:
            row = rows[date][0]
            data.append([date + "T00:00:00+05:30"] + [row[k] for k in FIELDS])
        existing = {r["date"]: r for r in stored[symbol]}
        for candle in data:
            date = candle[0][:10]
            if date in existing:
                old = existing[date]
                if [Decimal(old[k]) for k in ("open", "high", "low", "close", "volume")] != [Decimal(str(v)) for v in candle[1:]]:
                    reason = "EXISTING_PREFIX_CONFLICT"
                    break
    status = "EXCLUDED" if reason else "APPROVED"
    if not reason:
        path = OUT / f"{symbol}-2022.json"
        path.write_text(json.dumps({"status": True,
                                    "message": "Official NSE full daily security reports, exact raw fields",
                                    "data": data}))
        accepted.append(symbol + "\t" + hashlib.sha256(path.read_bytes()).hexdigest())
        for previous, candle in zip(data, data[1:]):
            prior_close, open_price, close_price = Decimal(previous[4]), Decimal(candle[1]), Decimal(candle[4])
            date = candle[0][:10]
            if abs(open_price - prior_close) >= prior_close * Decimal(".10") or abs(close_price - prior_close) >= prior_close * Decimal(".20"):
                events.append([symbol, date, "UNVERIFIED", "", "Official raw OHLCV verified; event cause not established",
                               source_urls[date],
                               "2026-10-03", "Quarantine retained; official raw bars do not establish corporate-action cause"])
    report.append({"symbol": symbol, "status": status, "reason": reason, "rows": len(data) if not reason else 0,
                   "first": data[0][0][:10] if not reason else None, "last": data[-1][0][:10] if not reason else None})

(ROOT / "official-approved-symbols.tsv").write_text("\n".join(accepted) + "\n")
(ROOT / "official-verification.json").write_text(json.dumps(report, indent=2) + "\n")
with (ROOT / "discontinuity-classifications-2022.csv").open("w", newline="") as output:
    writer = csv.writer(output)
    writer.writerow(["symbol", "event_date", "classification", "action_type", "evidence", "source_reference", "retrieved_date", "notes"])
    writer.writerows(events)
summary = {"symbols": len(report), "approved": len(accepted), "rows": sum(r["rows"] for r in report),
           "full_248_session_symbols": sum(r["rows"] == 248 for r in report),
           "excluded_reasons": dict(Counter(r["reason"] for r in report if r["status"] != "APPROVED")),
           "discontinuities": len(events)}
(ROOT / "official-summary.json").write_text(json.dumps(summary, indent=2) + "\n")
print(json.dumps(summary, indent=2))
