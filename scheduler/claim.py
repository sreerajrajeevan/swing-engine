#!/usr/bin/env python3
"""Call scheduler callbacks with bounded, credential-safe diagnostics."""
from __future__ import annotations

import argparse
import json
import os
import re
import socket
import ssl
import sys
from urllib.error import HTTPError, URLError
from urllib.parse import urlsplit
from urllib.request import Request, urlopen

SAFE_STAGES = {
    "callback_authorization",
    "github_app_auth",
    "pinned_calendar",
    "d1_claim_schema_read",
    "d1_claim_insert",
    "invalid_request",
    "not_current_preopen_session",
    "edge_forbidden",
}
STAGE_PATTERN = re.compile(r"^[a-z_]{1,40}$")


class CallbackFailure(Exception):
    def __init__(self, stage: str, detail: str = "") -> None:
        self.stage = stage
        self.detail = detail
        super().__init__(stage)


def endpoint(base: str, action: str) -> str:
    parsed = urlsplit(base)
    if (parsed.scheme != "https" or not parsed.hostname or parsed.username or parsed.password
            or parsed.query or parsed.fragment or parsed.path not in ("", "/")):
        raise ValueError("scheduler endpoint must be a clean HTTPS base URL")
    return base.rstrip("/") + "/" + action


def _response_stage(error: HTTPError) -> str:
    content_type = (error.headers.get("Content-Type", "") if error.headers else "").split(";", 1)[0].strip().lower()
    if error.code == 403 and content_type == "text/html":
        return "edge_forbidden"
    try:
        body = json.loads(error.read(4096).decode("utf-8"))
        stage = body.get("stage") if isinstance(body, dict) else None
        if isinstance(stage, str) and STAGE_PATTERN.fullmatch(stage) and stage in SAFE_STAGES:
            return stage
    except (OSError, UnicodeDecodeError, json.JSONDecodeError):
        pass
    return "http_status"


def _network_stage(error: URLError) -> str:
    reason = error.reason
    if isinstance(reason, ssl.SSLError):
        return "tls"
    if isinstance(reason, socket.gaierror):
        return "dns"
    if isinstance(reason, TimeoutError):
        return "timeout"
    return "network"


def call(action: str, session: str = "", run_id: str = "", status: str | None = None) -> dict:
    base = os.environ.get("PAPER_SCHEDULER_URL", "")
    token = os.environ.get("PAPER_SCHEDULER_CALLBACK_TOKEN", "")
    if not base or not token:
        raise CallbackFailure("configuration")
    route = "claim-check" if action == "diagnose" else action
    payload = {} if action == "diagnose" else {"evaluation_session": session, "run_id": run_id}
    if status:
        payload["status"] = status
    request = Request(
        endpoint(base, route),
        data=json.dumps(payload).encode("utf-8"),
        headers={
            "Authorization": "Bearer " + token,
            "Content-Type": "application/json",
            "User-Agent": "swing-engine-paper-scheduler/1.0",
        },
        method="POST",
    )
    try:
        with urlopen(request, timeout=15) as response:
            raw = response.read(4096)
            body = json.loads(raw.decode("utf-8"))
            if not isinstance(body, dict):
                raise CallbackFailure("invalid_response")
            return body
    except HTTPError as error:
        raise CallbackFailure(_response_stage(error), str(error.code)) from None
    except TimeoutError:
        raise CallbackFailure("timeout") from None
    except URLError as error:
        raise CallbackFailure(_network_stage(error)) from None
    except (json.JSONDecodeError, UnicodeDecodeError):
        raise CallbackFailure("invalid_response") from None


def failure_line(action: str, failure: CallbackFailure) -> str:
    label = "PAPER_CALLBACK_DIAGNOSTIC" if action == "diagnose" else "PAPER_SESSION_CLAIM"
    detail = f" status={failure.detail}" if failure.detail.isdigit() else ""
    return f"{label}=BLOCKED stage={failure.stage}{detail}"


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("action", choices=("claim", "complete", "diagnose"))
    args = parser.parse_args()
    action = args.action
    session = os.environ.get("INPUT_EVALUATION_SESSION", "")
    run_id = os.environ.get("GITHUB_RUN_ID", "")
    output_path = os.environ.get("GITHUB_OUTPUT")
    try:
        if action != "diagnose" and (not re.fullmatch(r"\d{4}-\d{2}-\d{2}", session)
                                     or not re.fullmatch(r"\d+", run_id)):
            raise CallbackFailure("request_configuration")
        if action == "diagnose":
            result = call("diagnose")
            passed = (
                result.get("ok") is True
                and result.get("callback_authorization") == "PASS"
                and result.get("github_app") == "PASS"
                and result.get("pinned_calendar") == "PASS"
                and result.get("d1_claim_schema_read") == "PASS"
                and result.get("writes") == "NONE"
            )
            if not passed:
                stage = result.get("stage")
                stage = stage if isinstance(stage, str) and STAGE_PATTERN.fullmatch(stage) else "diagnostic_response"
                print(f"PAPER_CALLBACK_DIAGNOSTIC=FAIL stage={stage}", file=sys.stderr)
                return 2
            print("PAPER_CALLBACK_DIAGNOSTIC=PASS callback_auth=PASS github_app=PASS "
                  "pinned_calendar=PASS d1_schema_read=PASS writes=NONE")
            return 0
        if action == "claim":
            result = call("claim", session, run_id)
            allowed = result.get("allowed") is True
            if output_path:
                with open(output_path, "a", encoding="utf-8") as output:
                    output.write(f"allowed={'true' if allowed else 'false'}\n")
            print("PAPER_SESSION_CLAIM=" + ("GRANTED" if allowed else "DENIED"))
            return 0
        result = call(
            "complete",
            session,
            run_id,
            "COMPLETED" if os.environ.get("PAPER_CYCLE_RESULT") == "success" else "FAILED_AFTER_CLAIM",
        )
        if result.get("updated") is not True:
            print("PAPER_SESSION_CLAIM_STATUS=UPDATE_FAILED", file=sys.stderr)
            return 2
        print("PAPER_SESSION_CLAIM_STATUS=RECORDED")
        return 0
    except CallbackFailure as failure:
        print(failure_line(action, failure), file=sys.stderr)
        return 2
    except ValueError:
        print(failure_line(action, CallbackFailure("configuration")), file=sys.stderr)
        return 2


if __name__ == "__main__":
    raise SystemExit(main())
