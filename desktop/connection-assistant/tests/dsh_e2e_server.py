#!/usr/bin/env python3
"""Loopback-only test host for the standalone DSH E2E check."""
from __future__ import annotations

import argparse
import json
import sys
from pathlib import Path


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("--stage", type=Path, required=True)
    parser.add_argument("--state", type=Path, required=True)
    parser.add_argument("--admin-port", type=int, required=True)
    parser.add_argument("--api-port", type=int, required=True)
    args = parser.parse_args()
    sys.path.insert(0, str(args.stage.resolve()))

    from padnote_assistant.bridge import BridgeService
    from padnote_assistant.web import ServerGroup

    service = BridgeService(args.state, allow_test_http=True, async_submission=True)
    servers = None
    try:
        providers = [item for item in service.store.list_instances()
                     if item.get("kind") == "dsh" and item.get("executable") is True]
        if len(providers) != 1:
            raise RuntimeError("expected one synthetic DSH provider")
        instance_id = providers[0]["instance_id"]
        service.create_pair_payload(instance_id, f"http://127.0.0.1:{args.api_port}")
        servers = ServerGroup(service, admin_port=args.admin_port, api_port=args.api_port)
        servers.start()
        print(json.dumps({
            "status": "ready",
            "admin_url": servers.admin_url,
            "api_url": servers.api_url,
            "instance_id": instance_id,
        }, separators=(",", ":")), flush=True)
        for line in sys.stdin:
            if line.strip() == "stop":
                break
    finally:
        if servers is not None:
            servers.close()
        service.close()
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
