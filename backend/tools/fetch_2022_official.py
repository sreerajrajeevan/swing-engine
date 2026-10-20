"""Fetch official NSE security-wise daily reports for the locked 2022 calendar."""
import csv
import hashlib
import json
import pathlib
import time
import urllib.request
import concurrent.futures
import io
import zipfile

ROOT = pathlib.Path("build/reports/historical-2022")
OUT = ROOT / "nse-official"
OUT.mkdir(parents=True, exist_ok=True)
CALENDAR = pathlib.Path("src/main/resources/market-data/nse-equity-sessions-2022-2026.csv")
SESSIONS = [r["trading_date"] for r in csv.DictReader(CALENDAR.open()) if r["trading_date"].startswith("2022-")]


def fetch(date):
    out = OUT / f"{date}.csv"
    stamp = date[8:10] + date[5:7] + date[:4]
    url = f"https://archives.nseindia.com/products/content/sec_bhavdata_full_{stamp}.csv"
    if out.exists():
        data = out.read_bytes()
        if data.startswith(b"SYMBOL,"):
            raw = OUT / f"{date}.source.zip"
            if raw.exists():
                names = ["JAN", "FEB", "MAR", "APR", "MAY", "JUN", "JUL", "AUG", "SEP", "OCT", "NOV", "DEC"]
                month = names[int(date[5:7])-1]
                source_url = (f"https://archives.nseindia.com/content/historical/EQUITIES/{date[:4]}/"
                              f"{month}/cm{date[8:10]}{month}{date[:4]}bhav.csv.zip")
                source = raw.read_bytes()
                return {"date": date, "url": source_url, "status": "cached_normalized_official_classic_bhavcopy",
                        "bytes": len(data), "sha256": hashlib.sha256(data).hexdigest(),
                        "source_sha256": hashlib.sha256(source).hexdigest()}
            return {"date": date, "url": url, "status": "cached", "bytes": len(data),
                    "sha256": hashlib.sha256(data).hexdigest(),
                    "source_sha256": hashlib.sha256(data).hexdigest()}
    for attempt in range(3):
        try:
            request = urllib.request.Request(url, headers={"User-Agent": "Mozilla/5.0"})
            data = urllib.request.urlopen(request, timeout=30).read()
            source_url = url
            source_bytes = data
            status = "downloaded"
            if not data.startswith(b"SYMBOL,"):
                month = date[5:7]
                names = ["JAN", "FEB", "MAR", "APR", "MAY", "JUN", "JUL", "AUG", "SEP", "OCT", "NOV", "DEC"]
                classic = (f"https://archives.nseindia.com/content/historical/EQUITIES/{date[:4]}/"
                           f"{names[int(month)-1]}/cm{date[8:10]}{names[int(month)-1]}{date[:4]}bhav.csv.zip")
                source_bytes = urllib.request.urlopen(
                    urllib.request.Request(classic, headers={"User-Agent": "Mozilla/5.0"}), timeout=30).read()
                archive = zipfile.ZipFile(io.BytesIO(source_bytes))
                member = next(n for n in archive.namelist() if n.lower().endswith(".csv"))
                rows = list(csv.DictReader(io.StringIO(archive.read(member).decode("utf-8-sig"))))
                columns = ["SYMBOL", "SERIES", "DATE1", "PREV_CLOSE", "OPEN_PRICE", "HIGH_PRICE",
                           "LOW_PRICE", "LAST_PRICE", "CLOSE_PRICE", "AVG_PRICE", "TTL_TRD_QNTY",
                           "TURNOVER_LACS", "NO_OF_TRADES", "DELIV_QTY", "DELIV_PER"]
                stream = io.StringIO()
                writer = csv.DictWriter(stream, fieldnames=columns, lineterminator="\n")
                writer.writeheader()
                for row in rows:
                    writer.writerow({"SYMBOL": row["SYMBOL"].strip(), "SERIES": row["SERIES"].strip(),
                                     "DATE1": date, "PREV_CLOSE": row["PREVCLOSE"],
                                     "OPEN_PRICE": row["OPEN"], "HIGH_PRICE": row["HIGH"],
                                     "LOW_PRICE": row["LOW"], "LAST_PRICE": row["LAST"],
                                     "CLOSE_PRICE": row["CLOSE"], "TTL_TRD_QNTY": row["TOTTRDQTY"],
                                     "NO_OF_TRADES": row["TOTALTRADES"]})
                data = stream.getvalue().encode()
                (OUT / f"{date}.source.zip").write_bytes(source_bytes)
                source_url = classic
                status = "normalized_from_official_classic_bhavcopy"
            out.write_bytes(data)
            return {"date": date, "url": source_url, "status": status, "bytes": len(data),
                    "sha256": hashlib.sha256(data).hexdigest(),
                    "source_sha256": hashlib.sha256(source_bytes).hexdigest()}
        except Exception as error:
            if attempt == 2:
                return {"date": date, "url": url, "status": "failed", "error": str(error)}
            time.sleep(2)


with concurrent.futures.ThreadPoolExecutor(max_workers=3) as executor:
    RESULTS = list(executor.map(fetch, SESSIONS))
(ROOT / "official-source-manifest.json").write_text(json.dumps(RESULTS, indent=2) + "\n")
failures = [r for r in RESULTS if r["status"] == "failed"]
print(json.dumps({"requested": len(RESULTS), "success": len(RESULTS) - len(failures),
                  "failures": failures}, indent=2))
if failures:
    raise SystemExit(1)
