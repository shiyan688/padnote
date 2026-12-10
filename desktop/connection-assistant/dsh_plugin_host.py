"""Private stdio controls for the device transport embedded in the Windows DSH plugin."""
import argparse
import ipaddress
import json
from pathlib import Path
import re
import sys
import threading

from padnote_assistant.bridge import BridgeService
from padnote_assistant.dsh_provider import DshProvider
from padnote_assistant.lan import lan_addresses, load_or_create_identity
from padnote_assistant.web import API_PREFIX, ApiHandler, _RateLimiter, _Server, _qr_svg


class SessionDeviceHandler(ApiHandler):
    """Expose only pairing and this session's experiment resources on Wi-Fi."""

    def _dispatch(self, method):
        agent = API_PREFIX + "/agents/" + self.server.instance_id
        if method == "POST":
            allowed = self.path in (API_PREFIX + "/pair/request", API_PREFIX + "/pair/claim", agent + "/runs")
        else:
            allowed = self.path == agent + "/capabilities" or re.fullmatch(
                re.escape(agent) + r"/runs/[A-Za-z0-9_.:-]+(?:/artifacts/image)?", self.path)
        if allowed:
            return super()._dispatch(method)
        self.close_connection = True
        self._json(404, {"error": {"code": "not_found", "message": "Unknown session resource"}})


class TabletHost:
    port = 8768

    def __init__(self, state_dir, descriptor, instance_id):
        if not re.fullmatch(r"[0-9a-f]{32}", instance_id) or descriptor.name != instance_id + ".json":
            raise ValueError("Invalid DSH session")
        provider = DshProvider(json.loads(descriptor.read_text(encoding="utf-8")))
        caps = provider._call("GET", "/capabilities")
        if provider.instance_id != instance_id or caps.get("instance_id") != instance_id:
            raise ValueError("Session is no longer available")
        provider.auto_dispatch = caps.get("auto_dispatch") is True
        self.service = BridgeService(state_dir, async_submission=True, dsh_session=provider)
        self.state_dir = state_dir
        self.instance = next(iter(self.service.dsh_providers))
        self.address = None
        self.listener = None
        self.listen_thread = None
        self.interface_file = state_dir / "tablet-interface.txt"
        if self.interface_file.exists():
            previous = self.interface_file.read_text(encoding="ascii").strip()
            if previous in self.addresses():
                try:
                    self.listen(previous)
                except (OSError, ValueError):
                    pass  # The user can select an available interface in the plugin.

    @staticmethod
    def addresses():
        private = [ipaddress.ip_network(network) for network in ("10.0.0.0/8", "172.16.0.0/12", "192.168.0.0/16")]
        return [address for address in lan_addresses() if any(ipaddress.ip_address(address) in net for net in private)]

    def listen(self, address):
        if address not in self.addresses():
            raise ValueError("请选择电脑当前的局域网地址")
        if address == self.address:
            return
        identity = load_or_create_identity(self.state_dir)
        # Bind only the selected interface. This process has no network management API.
        listener = _Server((address, self.port), SessionDeviceHandler, ssl_context=identity.server_context())
        try:
            listener.service = self.service
            listener.instance_id = self.instance
            listener.pair_limiter = _RateLimiter(20, 60)
            tmp = self.interface_file.with_suffix(".tmp")
            tmp.write_text(address, encoding="ascii")
            tmp.replace(self.interface_file)
            self.stop_listening()
            self.service.lan_identity = identity
            self.service.lan_port = self.port
            self.listen_thread = threading.Thread(target=listener.serve_forever, daemon=True)
            self.listen_thread.start()
            self.listener = listener
            self.address = address
        except BaseException:
            listener.server_close()
            raise

    def stop_listening(self):
        if self.listener:
            self.listener.shutdown()
            self.listener.server_close()
            self.listen_thread.join()
            self.listener = self.address = None

    def status(self):
        store = self.service.store
        requests = [{"id": row["request_id"], "device_name": row["device_name"]}
                    for row in store.list_pending_pairs() if row["instance_id"] == self.instance]
        connections = [{"id": row["connection_id"], "device_name": row["device_name"],
                        "auto_dispatch": row.get("dsh_auto_dispatch") is True}
                       for row in store.list_connections()
                       if row["instance_id"] == self.instance and row.get("revoked_at") is None]
        return {"addresses": self.addresses(), "requests": requests,
                "connections": connections, "active_address": self.address,
                "auto_dispatch": self.service.dsh_providers[self.instance].auto_dispatch}

    def command(self, request):
        action = request["action"]
        if action == "pair":
            self.listen(request.get("address"))
            payload = self.service.create_lan_pair_payload(self.instance, self.address)
            svg = _qr_svg(json.dumps(payload, separators=(",", ":")))
            if not svg:
                raise RuntimeError("QR encoder unavailable")
            return {"payload": payload, "qr_svg": svg.replace("<svg ", '<svg xmlns="http://www.w3.org/2000/svg" ', 1)}
        if action == "approve":
            approved = request.get("approved")
            auto = request.get("auto_dispatch", False)
            if type(approved) is not bool or type(auto) is not bool:
                raise ValueError("选择一种授权方式")
            self.service.approve_pair(request["request_id"], approved, dsh_auto_dispatch=auto)
        elif action == "revoke":
            self.service.revoke_connection(request["connection_id"])
        elif action == "stop":
            self.stop_listening()
            self.interface_file.unlink(missing_ok=True)
        elif action != "status":
            raise ValueError("未知操作")
        return self.status()

    def close(self):
        self.stop_listening()
        self.service.close()


def main():
    cli = argparse.ArgumentParser()
    cli.add_argument("--state-dir", required=True, type=Path)
    cli.add_argument("--descriptor", required=True, type=Path)
    cli.add_argument("--instance-id", required=True)
    args = cli.parse_args()
    host = TabletHost(args.state_dir, args.descriptor, args.instance_id)
    try:
        for line in sys.stdin.buffer:
            request = {}
            try:
                request = json.loads(line)
                result = host.command(request)
                reply = {"ok": True, "result": result}
            except (ValueError, KeyError, OSError, RuntimeError):
                reply = {"ok": False, "error": "操作失败。请检查当前会话、网络地址和端口 8768，然后再试。"}
            reply["id"] = request.get("id") if isinstance(request, dict) else None
            print(json.dumps(reply), flush=True)
            if isinstance(request, dict) and request.get("action") == "stop":
                break
    finally:
        host.close()


if __name__ == "__main__":
    main()
