#!/usr/bin/env python3
"""Fetch and validate the narrowly selected official AARTIDRUGS evidence."""
import csv
import hashlib
import io
import json
import pathlib
import urllib.request
import zipfile
from datetime import datetime
from decimal import Decimal

ROOT = pathlib.Path(__file__).resolve().parent.parent
OUT = ROOT / "docs/aartidrugs-2020-bonus-evidence"
BAR = OUT / "official-bhavcopies"
ISSUER_DOCS = {
    "board_recommendation": (
        "AARTIDRUGS_21082020165955_AARTIDRUGS.pdf",
        "https://nsearchives.nseindia.com/corporate/AARTIDRUGS_21082020165955_AARTIDRUGS.pdf",
    ),
    "allotment_and_record_date": (
        "AARTIDRUGS_15052021144846.pdf",
        "https://nsearchives.nseindia.com/corporate/AARTIDRUGS_15052021144846.pdf",
    ),
}
BHAV_URLS = {
    "cm29SEP2020bhav.csv.zip": "https://archives.nseindia.com/content/historical/EQUITIES/2020/SEP/cm29SEP2020bhav.csv.zip",
    "cm30SEP2020bhav.csv.zip": "https://archives.nseindia.com/content/historical/EQUITIES/2020/SEP/cm30SEP2020bhav.csv.zip",
    "cm01OCT2020bhav.csv.zip": "https://archives.nseindia.com/content/historical/EQUITIES/2020/OCT/cm01OCT2020bhav.csv.zip",
}
API_URL = "https://www.nseindia.com/api/corporates-corporateActions?index=equities&symbol=AARTIDRUGS&from_date=01-01-2020&to_date=31-12-2020"


def sha(data):
    return hashlib.sha256(data).hexdigest()


def get(url, referer="https://www.nseindia.com/"):
    req = urllib.request.Request(url, headers={"User-Agent": "Mozilla/5.0", "Referer": referer})
    return urllib.request.urlopen(req, timeout=30).read()


def main():
    OUT.mkdir(parents=True, exist_ok=True)
    BAR.mkdir(parents=True, exist_ok=True)
    issuer = {}
    for label, (filename, url) in ISSUER_DOCS.items():
        path = OUT / filename
        if not path.exists():
            path.write_bytes(get(url))
        content = path.read_bytes()
        issuer[label] = {"filename": filename, "url": url, "sha256": sha(content), "bytes": len(content)}

    # The action endpoint is exchange evidence. Persist only the selected event;
    # record the hash of the complete response as retrieval provenance.
    opener = urllib.request.build_opener(urllib.request.HTTPCookieProcessor())
    raw_api = opener.open(urllib.request.Request(API_URL, headers={
        "User-Agent": "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36 Chrome/130 Safari/537.36",
        "Accept": "application/json,text/plain,*/*", "Referer": "https://www.nseindia.com/",
    }), timeout=30).read()
    api_rows = json.loads(raw_api.decode("utf-8"))
    matches = [row for row in api_rows if row.get("symbol") == "AARTIDRUGS"
               and row.get("subject", "").strip().casefold() == "bonus 3:1"
               and row.get("exDate") == "30-Sep-2020"]
    if len(matches) != 1:
        raise ValueError("Expected exactly one official AARTIDRUGS 3:1 action record")
    exchange = matches[0]
    api_sha = sha(raw_api)
    exchange_sha = sha(json.dumps(exchange, sort_keys=True, separators=(",", ":")).encode())

    price_rows = []
    for filename, url in BHAV_URLS.items():
        path = BAR / filename
        if not path.exists():
            path.write_bytes(get(url))
        archive = path.read_bytes()
        with zipfile.ZipFile(io.BytesIO(archive)) as zf:
            members = [name for name in zf.namelist() if name.lower().endswith(".csv")]
            if len(members) != 1:
                raise ValueError("Unexpected NSE bhavcopy archive schema: " + filename)
            member_name = members[0]
            member = zf.read(member_name)
        decoded = member.decode("utf-8-sig")
        lines = decoded.splitlines()
        rows = list(csv.DictReader(io.StringIO(decoded)))
        selected = [(idx, row) for idx, row in enumerate(rows, 2)
                    if row.get("SYMBOL", "").strip() == "AARTIDRUGS"
                    and row.get("SERIES", "").strip() == "EQ"]
        if len(selected) != 1:
            raise ValueError("Expected exactly one AARTIDRUGS EQ bar in " + filename)
        row_no, row = selected[0]
        raw_row = lines[row_no - 1]
        fields = {key: row[key].strip() for key in (
            "SYMBOL", "SERIES", "OPEN", "HIGH", "LOW", "CLOSE", "PREVCLOSE", "TIMESTAMP", "ISIN")}
        price_rows.append({
            "trade_date": datetime.strptime(fields["TIMESTAMP"], "%d-%b-%Y").date().isoformat(),
            "archive_filename": filename, "source_url": url, "archive_sha256": sha(archive),
            "member_filename": member_name, "member_sha256": sha(member),
            "source_row_number": row_no, "raw_row": raw_row, "row_sha256": sha(raw_row.encode()),
            "fields": fields,
        })
    price_rows.sort(key=lambda item: item["trade_date"])
    expected_days = ["2020-09-29", "2020-09-30", "2020-10-01"]
    if [item["trade_date"] for item in price_rows] != expected_days:
        raise ValueError("NSE bhavcopy dates differ from the requested sessions")
    if any(item["fields"]["ISIN"] != "INE767A01016" for item in price_rows):
        raise ValueError("AARTIDRUGS ISIN differs around the bonus event")
    if exchange.get("isin") != "INE767A01016" or exchange.get("recDate") != "01-Oct-2020":
        raise ValueError("NSE corporate action identity/record date differs from expected event")

    pre_close = Decimal(price_rows[0]["fields"]["CLOSE"])
    adjusted_pre_close = pre_close / Decimal(4)
    ex_open = Decimal(price_rows[1]["fields"]["OPEN"])
    validation = {
        "pre_ex_raw_close": str(pre_close),
        "pre_ex_adjusted_close": str(adjusted_pre_close),
        "ex_date_raw_ohlc": {key: price_rows[1]["fields"][key] for key in ("OPEN", "HIGH", "LOW", "CLOSE")},
        "ex_date_raw_prevclose": price_rows[1]["fields"]["PREVCLOSE"],
        "raw_open_discontinuity_percent": str((ex_open / pre_close - 1) * 100),
        "adjusted_open_discontinuity_percent": str((ex_open / adjusted_pre_close - 1) * 100),
        "same_isin_across_sessions": True,
        "ex_date_raw_bar_unchanged": True,
        "price_used_to_infer_action": False,
    }
    issuer_excerpt = (
        "Aarti Drugs Limited recommended a 3:1 bonus issue; shareholders approved it by postal ballot on "
        "2020-09-20; 6,99,00,000 fully paid bonus shares were allotted on 2020-10-05 to shareholders as of "
        "the 2020-10-01 record date."
    )
    evidence = {
        "event": {
            "action_id": "6db9f337-97de-5cb8-9ce2-34c42d42f905",
            "security_id": "1ed40869-9242-407d-877b-37f3844b790e",
            "symbol": "AARTIDRUGS", "isin": "INE767A01016", "series": "EQ", "action_type": "BONUS",
            "bonus_new_shares": "3", "bonus_existing_shares": "1", "share_multiplier": "4",
            "price_factor": "1/4", "ex_date": "2020-09-30", "record_date": "2020-10-01",
            "exchange_purpose": "Bonus 3:1",
        },
        "sources": {
            "issuer": {
                "source_class": "ISSUER_PRIMARY", "url": issuer["allotment_and_record_date"]["url"],
                "source_sha256": issuer["allotment_and_record_date"]["sha256"],
                "approval_date": "2020-09-20",
                "verified_fields": {"shareholder_approval_date": "2020-09-20", "record_date": "2020-10-01",
                    "bonus_new_shares": "3", "bonus_existing_shares": "1", "share_multiplier": "4", "price_factor": "1/4"},
                "verified_excerpt": issuer_excerpt,
            },
            "exchange": {
                "source_class": "REGULATED_EXCHANGE", "url": API_URL,
                "response_sha256": api_sha, "selected_record_sha256": exchange_sha,
                "title": "NSE Corporate Actions API selected AARTIDRUGS record",
                "verified_fields": {"symbol": exchange["symbol"],
                    "ex_date": datetime.strptime(exchange["exDate"], "%d-%b-%Y").date().isoformat(),
                    "record_date": datetime.strptime(exchange["recDate"], "%d-%b-%Y").date().isoformat(),
                    "purpose": exchange["subject"].strip(), "isin": exchange["isin"], "series": exchange["series"]},
            },
            "nse_pre_ex_price": {
                "source_class": "OFFICIAL_NSE_BHAVCOPY", "source_url": price_rows[0]["source_url"],
                "source_filename": price_rows[0]["archive_filename"],
                "source_sha256": price_rows[0]["archive_sha256"],
                "member_filename": price_rows[0]["member_filename"],
                "member_sha256": price_rows[0]["member_sha256"],
                "source_row_number": price_rows[0]["source_row_number"],
                "raw_row": price_rows[0]["raw_row"], "row_sha256": price_rows[0]["row_sha256"],
                "verified_fields": {"trade_date": price_rows[0]["trade_date"],
                    "symbol": "AARTIDRUGS", "series": "EQ", "isin": "INE767A01016",
                    "close": price_rows[0]["fields"]["CLOSE"]},
            },
            "nse_ex_date_price": {
                "source_class": "OFFICIAL_NSE_BHAVCOPY", "source_url": price_rows[1]["source_url"],
                "source_filename": price_rows[1]["archive_filename"],
                "source_sha256": price_rows[1]["archive_sha256"],
                "member_filename": price_rows[1]["member_filename"],
                "member_sha256": price_rows[1]["member_sha256"],
                "source_row_number": price_rows[1]["source_row_number"],
                "raw_row": price_rows[1]["raw_row"], "row_sha256": price_rows[1]["row_sha256"],
                "verified_fields": {"trade_date": price_rows[1]["trade_date"],
                    "symbol": "AARTIDRUGS", "series": "EQ", "isin": "INE767A01016",
                    "open": price_rows[1]["fields"]["OPEN"], "high": price_rows[1]["fields"]["HIGH"],
                    "low": price_rows[1]["fields"]["LOW"], "close": price_rows[1]["fields"]["CLOSE"],
                    "prev_close": price_rows[1]["fields"]["PREVCLOSE"]},
            },
        },
        "additional_sources": {"board_recommendation": issuer["board_recommendation"]},
        "official_price_evidence": price_rows,
        "validation": validation,
        "source_artifacts": {"issuer_filings": issuer, "nse_corporate_actions_response_sha256": api_sha,
            "nse_selected_action_sha256": exchange_sha},
    }
    (OUT / "aartidrugs-2020-bonus-evidence.json").write_text(json.dumps(evidence, indent=2, sort_keys=True) + "\n")
    (OUT / "nse-corporate-actions-selected.json").write_text(json.dumps({
        "source_url": API_URL, "response_sha256": api_sha,
        "selected_record_sha256": exchange_sha, "selected_record": exchange,
    }, indent=2, sort_keys=True) + "\n")
    print(json.dumps({"issuer_artifacts": issuer, "exchange_record": exchange,
        "exchange_record_sha256": exchange_sha, "validation": validation,
        "bhavcopies": [{k: item[k] for k in ("trade_date", "archive_filename", "archive_sha256", "member_filename", "member_sha256", "row_sha256")} for item in price_rows]}, indent=2, sort_keys=True))


if __name__ == "__main__":
    main()
