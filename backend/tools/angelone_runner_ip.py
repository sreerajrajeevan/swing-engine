#!/usr/bin/env python3
"""Resolve actual GitHub runner egress identity using the proven Angel probe logic."""
from __future__ import annotations

import argparse
import ipaddress
import pathlib
import sys

from angelone_readonly_probe import ProbeFailure, actual_runner_addresses


def write_public_ip(github_env: pathlib.Path, addresses=None) -> None:
    _, public_ip, _ = addresses if addresses is not None else actual_runner_addresses()
    # Validate again at the export boundary, even for test-injected values.
    try:
        ipaddress.IPv4Address(public_ip)
    except ipaddress.AddressValueError:
        raise ProbeFailure("runner_identity", "invalid_public_ip") from None
    if any(ch in public_ip for ch in "\r\n="):
        raise ProbeFailure("runner_identity", "invalid_public_ip")
    with github_env.open("a", encoding="utf-8") as stream:
        stream.write(f"ANGEL_CLIENT_PUBLIC_IP={public_ip}\n")


def main(argv: list[str]) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--github-env", required=True)
    args = parser.parse_args(argv[1:])
    try:
        write_public_ip(pathlib.Path(args.github_env))
        print("Angel runner identity: PASS (egress IP set for later steps; value hidden)")
        return 0
    except (OSError, ProbeFailure):
        print("Angel runner identity: FAIL (address discovery or environment export failed)")
        return 2


if __name__ == "__main__":
    raise SystemExit(main(sys.argv))
