"""Local upstream adapter for PadNote Connection Assistant. Only the assistant calls this.

The existing device API owns Wi-Fi pairing, device authorization and bundle validation.

Adapted from shiyan688/dsh-note-to-learn, PR 2 commit
26e52165d6b054c26e5ea0455b43bd539ef07696 (MIT License).
"""
import hashlib
import http.client
import json
import os
from pathlib import Path
from urllib.parse import quote, urlsplit


class DshProviderError(OSError):
    def __init__(self, status):
        self.status = status
        super().__init__(f"DSH provider returned HTTP {status}")


class DshProvider:
    def __init__(self, record):
        url = urlsplit(record["endpoint"])
        if (record.get("protocol") != "padnote-dsh-provider-v1" or url.scheme != "http"
                or url.hostname != "127.0.0.1" or url.username or url.password
                or not url.port or url.path or url.query or url.fragment):
            raise ValueError("Invalid local DSH endpoint")
        self.port = url.port
        self._token = record["token"]
        self.workspace = record["workspace"]
        self.session_id = record["session_id"]
        self.instance_id = record["instance_id"]
        self.auto_dispatch = False

    @classmethod
    def discover(cls, dsh_home=None):
        home = Path(dsh_home or os.environ.get("DSH_HOME") or Path.home() / ".dsh")
        for file in (home / "storages/dsh-note-to-learn/padnote/active").glob("*.json"):
            try:
                item = cls(json.loads(file.read_text(encoding="utf-8")))
                caps = item._call("GET", "/capabilities")
                if caps.get("instance_id") == item.instance_id:
                    item.auto_dispatch = caps.get("auto_dispatch") is True
                    yield item
            except (OSError, ValueError, KeyError, http.client.HTTPException):
                continue

    def _call(self, method, path, body=None, key=None, image=False):
        conn = http.client.HTTPConnection("127.0.0.1", self.port, timeout=6)
        headers = {"Authorization": "Bearer " + self._token}
        data = None
        if body is not None:
            headers["Content-Type"] = "application/json"
            data = json.dumps(body, ensure_ascii=False).encode("utf-8")
        if key:
            headers["Idempotency-Key"] = key
        try:
            conn.request(method, "/v1" + path, data, headers)
            res = conn.getresponse()
            if not 200 <= res.status < 300:
                raise DshProviderError(res.status)
            limit = 12 * 1024 * 1024 if image else 1024 * 1024
            result = res.read(limit + 1)
            if len(result) > limit:
                raise ValueError("DSH response exceeds size limit")
            return result if image else json.loads(result)
        finally:
            conn.close()

    @staticmethod
    def _device(connection_id):
        return "/connections/" + quote(connection_id, safe="")

    def approve(self, connection_id, device_name, *, auto_dispatch=False):
        body = {"device_name": device_name}
        if auto_dispatch:
            if not self.auto_dispatch:
                raise ValueError("The current DSH session does not support automatic dispatch")
            body["auto_dispatch"] = True
        return self._call("PUT", self._device(connection_id), body)

    def revoke(self, connection_id):
        return self._call("DELETE", self._device(connection_id))

    def submit(self, connection_id, body):
        return self._call("POST", self._device(connection_id) + "/runs", body, body["client_task_id"])

    def status(self, connection_id, task_id):
        return self._call("GET", self._device(connection_id) + "/runs/" + quote(task_id, safe=""))

    def image(self, connection_id, task_id, artifact):
        path = self._device(connection_id) + "/runs/" + quote(task_id, safe="") + "/artifacts/"
        data = self._call("GET", path + quote(artifact["id"], safe=""), image=True)
        if len(data) != artifact["size_bytes"] or hashlib.sha256(data).hexdigest() != artifact["sha256"]:
            raise ValueError("Image differs from the task result")
        return data
