#!/usr/bin/env python3
"""Manual, read-only Angel One SmartAPI authentication and one-candle probe.

This module never starts the Spring application, connects to PostgreSQL,
downloads the instrument master, or calls trading/order endpoints.
"""
from __future__ import annotations

import base64
import datetime as dt
import hashlib
import hmac
import ipaddress
import json
import os
import pathlib
import re
import socket
import struct
import sys
import time
from zoneinfo import ZoneInfo
import urllib.error
import urllib.request

API_ROOT = "https://apiconnect.angelone.in"
LOGIN_PATH = "/rest/auth/angelbroking/user/v1/loginByPassword"
CANDLE_PATH = "/rest/secure/angelbroking/historical/v1/getCandleData"
IP_DISCOVERY_URL = "https://api.ipify.org"
SYMBOL = "RELIANCE"
SYMBOL_TOKEN = "2885"
REQUIRED_ENV = ("ANGEL_API_KEY", "ANGEL_CLIENT_CODE", "ANGEL_PIN", "ANGEL_TOTP_SECRET")


class ProbeFailure(Exception):
    def __init__(self, stage: str, category: str):
        super().__init__(f"{stage}:{category}")
        self.stage = stage
        self.category = category


def totp(secret: str, at: int | None = None) -> str:
    cleaned = re.sub(r"\s+", "", secret).upper()
    try:
        key = base64.b32decode(cleaned + "=" * ((8 - len(cleaned) % 8) % 8), casefold=True)
    except (ValueError, base64.binascii.Error) as exc:
        raise ProbeFailure("credential_validation", "invalid_totp_secret_format") from exc
    counter = int((time.time() if at is None else at) // 30)
    digest = hmac.new(key, struct.pack(">Q", counter), hashlib.sha1).digest()
    offset = digest[-1] & 0x0F
    value = (struct.unpack(">I", digest[offset:offset + 4])[0] & 0x7FFFFFFF) % 1_000_000
    return f"{value:06d}"


def required_credentials(env: dict[str, str]) -> dict[str, str]:
    missing = [key for key in REQUIRED_ENV if not env.get(key)]
    if missing:
        raise ProbeFailure("preflight", "missing_secrets:" + ",".join(missing))
    return {key: env[key] for key in REQUIRED_ENV}


def actual_runner_addresses() -> tuple[str, str, str]:
    """Return actual local IPv4, egress IPv4, and default-interface MAC; no fallbacks."""
    try:
        sock = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
        try:
            sock.connect(("1.1.1.1", 53))
            local_ip = sock.getsockname()[0]
        finally:
            sock.close()
        ipaddress.IPv4Address(local_ip)

        default_interface = None
        route_file = pathlib.Path("/proc/net/route")
        if route_file.exists():
            for line in route_file.read_text(encoding="ascii").splitlines()[1:]:
                fields = line.split()
                if len(fields) > 1 and fields[1] == "00000000":
                    default_interface = fields[0]
                    break
        if not default_interface:
            raise ProbeFailure("runner_identity", "default_interface_unavailable")
        mac = pathlib.Path("/sys/class/net", default_interface, "address").read_text(encoding="ascii").strip()
        if not re.fullmatch(r"(?:[0-9a-fA-F]{2}:){5}[0-9a-fA-F]{2}", mac):
            raise ProbeFailure("runner_identity", "interface_mac_unavailable")

        request = urllib.request.Request(IP_DISCOVERY_URL, headers={"Accept": "text/plain"})
        with urllib.request.urlopen(request, timeout=10) as response:
            public_ip = response.read(64).decode("ascii").strip()
        ipaddress.IPv4Address(public_ip)
        return local_ip, public_ip, mac
    except ProbeFailure:
        raise
    except Exception as exc:
        raise ProbeFailure("runner_identity", "actual_network_identity_unavailable") from exc


def _json_request(opener, url: str, headers: dict[str, str], payload: dict, stage: str) -> dict:
    data = json.dumps(payload, separators=(",", ":")).encode("utf-8")
    request = urllib.request.Request(url, data=data, headers=headers, method="POST")
    try:
        with opener(request, timeout=15) as response:
            status = response.status
            raw = response.read()
    except urllib.error.HTTPError as exc:
        raise ProbeFailure(stage, f"http_status_{exc.code}") from None
    except Exception:
        raise ProbeFailure(stage, "transport_error") from None
    if status < 200 or status >= 300:
        raise ProbeFailure(stage, f"http_status_{status}")
    try:
        result = json.loads(raw.decode("utf-8"))
    except Exception:
        raise ProbeFailure(stage, "invalid_json") from None
    if not isinstance(result, dict):
        raise ProbeFailure(stage, "unexpected_response_shape")
    return result


def _common_headers(api_key: str, local_ip: str, public_ip: str, mac: str) -> dict[str, str]:
    return {
        "Content-Type": "application/json",
        "Accept": "application/json",
        "X-UserType": "USER",
        "X-SourceID": "WEB",
        "X-ClientLocalIP": local_ip,
        "X-ClientPublicIP": public_ip,
        "X-MACAddress": mac,
        "X-PrivateKey": api_key,
    }


def run_probe(
    env: dict[str, str],
    candle_date: str,
    *,
    opener=urllib.request.urlopen,
    addresses: tuple[str, str, str] | None = None,
    now: int | None = None,
    today: dt.date | None = None,
) -> dict[str, object]:
    try:
        date = dt.date.fromisoformat(candle_date)
    except ValueError:
        raise ProbeFailure("preflight", "invalid_candle_date") from None
    if date.isoformat() != candle_date:
        raise ProbeFailure("preflight", "invalid_candle_date")
    effective_today = today or dt.datetime.now(ZoneInfo("Asia/Kolkata")).date()
    if date > effective_today:
        raise ProbeFailure("preflight", "future_candle_date")

    credentials = required_credentials(env)
    local_ip, public_ip, mac = addresses if addresses else actual_runner_addresses()
    headers = _common_headers(credentials["ANGEL_API_KEY"], local_ip, public_ip, mac)
    login = _json_request(
        opener,
        API_ROOT + LOGIN_PATH,
        headers,
        {
            "clientcode": credentials["ANGEL_CLIENT_CODE"],
            "password": credentials["ANGEL_PIN"],
            "totp": totp(credentials["ANGEL_TOTP_SECRET"], now),
        },
        "authentication",
    )
    if login.get("status") is not True:
        raise ProbeFailure("authentication", "provider_rejected_login")
    login_data = login.get("data")
    jwt = login_data.get("jwtToken") if isinstance(login_data, dict) else None
    if not isinstance(jwt, str) or not jwt:
        raise ProbeFailure("authentication", "jwt_missing")

    candle_headers = dict(headers)
    candle_headers["Authorization"] = "Bearer " + jwt
    candle = _json_request(
        opener,
        API_ROOT + CANDLE_PATH,
        candle_headers,
        {
            "exchange": "NSE",
            "symboltoken": SYMBOL_TOKEN,
            "interval": "ONE_DAY",
            "fromdate": date.strftime("%Y-%m-%d 00:00"),
            "todate": date.strftime("%Y-%m-%d 23:59"),
        },
        "historical_candle",
    )
    if candle.get("status") is not True:
        raise ProbeFailure("historical_candle", "provider_rejected_request")
    rows = candle.get("data")
    if not isinstance(rows, list):
        raise ProbeFailure("historical_candle", "unexpected_candle_shape")
    dates = []
    for row in rows:
        if isinstance(row, list) and row and isinstance(row[0], str):
            dates.append(row[0][:10])
    return {
        "authentication": "PASS",
        "candle_request": "PASS" if rows else "NO_CANDLE_FOR_DATE",
        "symbol": SYMBOL,
        "requested_date": candle_date,
        "returned_rows": len(rows),
        "returned_session_dates": dates,
        "market_data_requests": 1,
    }


def main(argv: list[str]) -> int:
    if len(argv) != 2:
        print("Usage: angelone_readonly_probe.py YYYY-MM-DD")
        return 2
    try:
        result = run_probe(dict(os.environ), argv[1])
        print(json.dumps(result, sort_keys=True))
        return 0 if result["candle_request"] == "PASS" else 1
    except ProbeFailure as exc:
        print(json.dumps({"status": "FAIL", "stage": exc.stage, "category": exc.category}, sort_keys=True))
        return 2


if __name__ == "__main__":
    raise SystemExit(main(sys.argv))
