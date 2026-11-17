#!/usr/bin/env python3
"""Call the scheduler's atomic per-session claim endpoint without logging secrets."""
from __future__ import annotations

import argparse
import json
import os
import sys
from urllib.error import HTTPError, URLError
from urllib.parse import urlsplit
from urllib.request import Request, urlopen


def endpoint(base: str, action: str) -> str:
    parsed = urlsplit(base)
    if (parsed.scheme != "https" or not parsed.hostname or parsed.username or parsed.password
            or parsed.query or parsed.fragment or parsed.path not in ("", "/")):
        raise ValueError("scheduler endpoint must be a clean HTTPS base URL")
    return base.rstrip("/") + "/" + action


def call(action: str, session: str, run_id: str, status: str | None = None) -> dict:
    base = os.environ.get("PAPER_SCHEDULER_URL", "")
    token = os.environ.get("PAPER_SCHEDULER_CALLBACK_TOKEN", "")
    if not base or not token:
        raise ValueError("scheduler callback is not configured")
    payload = {"evaluation_session": session, "run_id": run_id}
    if status:
        payload["status"] = status
    request = Request(endpoint(base, action), data=json.dumps(payload).encode("utf-8"),
                      headers={"Authorization": "Bearer " + token, "Content-Type": "application/json"},
                      method="POST")
    try:
        with urlopen(request, timeout=10) as response:
            body = json.loads(response.read(4096).decode("utf-8"))
            if not isinstance(body, dict):
                raise ValueError("invalid scheduler response")
            return body
    except (HTTPError, URLError, TimeoutError, json.JSONDecodeError, UnicodeDecodeError):
        raise RuntimeError("scheduler callback failed; operation is blocked") from None


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("action", choices=("claim", "complete"))
    args = parser.parse_args()
    session = os.environ.get("INPUT_EVALUATION_SESSION", "")
    run_id = os.environ.get("GITHUB_RUN_ID", "")
    output_path = os.environ.get("GITHUB_OUTPUT")
    try:
        if args.action == "claim":
            result = call("claim", session, run_id)
            allowed = result.get("allowed") is True
            if output_path:
                with open(output_path, "a", encoding="utf-8") as output:
                    output.write(f"allowed={'true' if allowed else 'false'}\n")
            print("PAPER_SESSION_CLAIM=" + ("GRANTED" if allowed else "DENIED"))
            return 0
        result = call("complete", session, run_id,
                      "COMPLETED" if os.environ.get("PAPER_CYCLE_RESULT") == "success" else "FAILED_AFTER_CLAIM")
        if result.get("updated") is not True:
            print("PAPER_SESSION_CLAIM_STATUS=UPDATE_FAILED", file=sys.stderr)
            return 2
        print("PAPER_SESSION_CLAIM_STATUS=RECORDED")
        return 0
    except (ValueError, RuntimeError):
        print("PAPER_SESSION_CLAIM=BLOCKED (configuration or callback failure)", file=sys.stderr)
        return 2


if __name__ == "__main__":
    raise SystemExit(main())
