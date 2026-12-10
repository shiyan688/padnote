from __future__ import annotations

import base64
import hashlib
import json
import re
import tempfile
import uuid
import zipfile
from io import BytesIO
from pathlib import Path
from unittest import TestCase, mock

from padnote_assistant.bridge import BridgeService, _split_utf16, _truncate_utf16, _utf16_units
from padnote_assistant.security import ValidationError
from padnote_assistant.state import AuthorizationError


class FakeDsh:
    def __init__(self, workspace: Path):
        self.instance_id = "upstream-dsh-instance"
        self.workspace = str(workspace)
        self.port = 4321
        self.rows = {}
        self.prompts = []
        self.approved = []
        self.revoked = []

    def approve(self, connection_id, name):
        self.approved.append((connection_id, name))

    def revoke(self, connection_id):
        self.revoked.append(connection_id)

    def submit(self, connection_id, body):
        key = connection_id, body["client_task_id"]
        if key not in self.rows:
            task_id = str(uuid.uuid5(uuid.NAMESPACE_URL, connection_id + body["client_task_id"]))
            self.rows[key] = {"task_id": task_id, "client_task_id": body["client_task_id"],
                              "source": body["source"], "status": "queued", "stage": "queued",
                              "output": "", "error": None, "artifacts": [],
                              "delivery": {"status": "pending", "expected": ["image"],
                                           "missing": [], "artifact_count": 0}}
            self.prompts.append(body)
        return self.rows[key]

    def status(self, connection_id, task_id):
        return next(row for (device, _), row in self.rows.items()
                    if device == connection_id and row["task_id"] == task_id)

    def image(self, connection_id, task_id, artifact):
        row = self.status(connection_id, task_id)
        return row["png"]


def _selection_bundle(note_id="note-a", revision=7, byte=1, title="Selected crop"):
    png = b"\x89PNG\r\n\x1a\n" + b"IHDR" + bytes([byte]) * 32 + b"IEND"
    digest = hashlib.sha256(png).hexdigest()
    canonical = f"input/selection.png\0{len(png)}\0{digest}\n"
    request = {"schema_version": "1.0", "task_type": "note.selection.v1",
               "source": {"note_id": note_id, "note_revision": revision, "title": title,
                          "entrypoint": "input/selection.png",
                          "bundle_sha256": hashlib.sha256(canonical.encode()).hexdigest()},
               "brief": {"instruction": "Explain the selected work", "preset_id": "explain"}}
    manifest = {"schema_version": "1.0", "files": [{"path": "input/selection.png",
                "media_type": "image/png", "size_bytes": len(png), "sha256": digest}]}
    files = {"request.json": json.dumps(request).encode(),
             "input/manifest.json": json.dumps(manifest).encode(),
             "input/content.md": b"Selected crop only", "input/selection.png": png,
             "work/.keep": b"", "output/.keep": b""}
    output = BytesIO()
    with zipfile.ZipFile(output, "w", zipfile.ZIP_DEFLATED) as archive:
        for name, data in files.items():
            archive.writestr(name, data)
    raw = output.getvalue()
    return raw, png


def _pair(service, instance_id, device):
    code, _ = service.store.create_pair_code(instance_id, "https://computer.example")
    request = service.store.request_pair(code, device, "Tablet " + device)
    service.store.decide_pair(request["request_id"], True)
    _, claim = service.store.claim_pair(request["request_id"], request["poll_token"])
    token = claim["connections"][0]["token"]
    return token, service.store.authenticate(instance_id, token)


class DshBridgeTests(TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        root = Path(self.tmp.name)
        self.workspace = root / "dsh-workspace"
        self.workspace.mkdir()
        self.service = BridgeService(root / "assistant-state")
        self.instance = self.service.store.add_instance(
            "dsh", "DSH fixture", "http://127.0.0.1:4321",
            instance_id=str(uuid.uuid5(uuid.NAMESPACE_URL, "test-dsh-instance")))
        self.service.store.update_instance_check(
            self.instance["instance_id"], health="ready", detail="ready",
            features={"run_submission": True}, executable=True)
        self.provider = FakeDsh(self.workspace)
        self.service.dsh_providers[self.instance["instance_id"]] = self.provider

    def tearDown(self):
        self.service.close()
        self.tmp.cleanup()

    def _payload(self, client_id, bundle, png):
        return {"client_task_id": client_id, "title": "Explain this crop",
                "input": "Please explain the math in the selected image.",
                "source": {"note_id": "note-a", "note_revision": 7},
                "bundle_base64": base64.b64encode(bundle).decode(),
                "bundle_sha256": hashlib.sha256(bundle).hexdigest(),
                "required_capability": "selection_image_bundle", "expected_outputs": ["image"]}

    def test_auto_dispatch_is_authorized_on_the_computer_for_one_connection(self):
        instance_id = self.instance["instance_id"]
        self.service.store.update_instance_check(instance_id, health="ready", detail="ready",
                features={"dsh_auto_dispatch": True}, executable=True)
        self.provider.auto_dispatch = True
        self.provider.approve = mock.Mock(return_value={"auto_dispatch": True})
        code, _ = self.service.store.create_pair_code(instance_id, "https://computer.example")
        pending = self.service.store.request_pair(code, "research-tablet", "Research tablet")
        self.service.approve_pair(pending["request_id"], True, dsh_auto_dispatch=True)
        _, claim = self.service.claim_pair(pending)
        token = claim["connections"][0]["token"]
        linked = self.service.store.authenticate(instance_id, token)
        self.provider.approve.assert_called_once_with(linked["connection_id"], "Research tablet", auto_dispatch=True)
        self.assertTrue(self.service.capabilities(instance_id, token)["features"]["dsh_auto_dispatch"])

        code, _ = self.service.store.create_pair_code(instance_id, "https://computer.example")
        another = self.service.store.request_pair(code, "other", "Other tablet")
        self.service.approve_pair(another["request_id"], True)
        _, manual = self.service.claim_pair(dict(another, auto_dispatch=True))
        other_token = manual["connections"][0]["token"]
        self.assertFalse(self.service.capabilities(instance_id, other_token)["features"]["dsh_auto_dispatch"])

    def test_pairing_with_an_older_plugin_cannot_authorize_automatic_execution(self):
        from padnote_assistant.state import StateError
        code, _ = self.service.store.create_pair_code(self.instance["instance_id"], "https://computer.example")
        request = self.service.store.request_pair(code, "tablet", "Research tablet")
        with self.assertRaises(StateError):
            self.service.approve_pair(request["request_id"], True, dsh_auto_dispatch=True)
        self.assertEqual(len(self.service.store.list_pending_pairs()), 1)

    def test_unknown_and_registered_instances_require_a_paired_device(self):
        for instance_id in (self.instance["instance_id"], "unknown"):
            with self.subTest(instance_id=instance_id), self.assertRaises(AuthorizationError):
                self.service.submit_run(instance_id, "unpaired", "unpaired-task", {})

    def test_repeat_is_idempotent_and_image_scope_is_per_device(self):
        a_token, a_connection = _pair(self.service, self.instance["instance_id"], "tablet-a")
        b_token, _ = _pair(self.service, self.instance["instance_id"], "tablet-b")
        bundle_a, png_a = _selection_bundle(byte=1)
        bundle_b, png_b = _selection_bundle(byte=2)
        first = self._payload("same-client-id", bundle_a, png_a)
        second = self._payload("same-client-id", bundle_b, png_b)
        status, submitted = self.service.submit_run(self.instance["instance_id"], a_token,
                                                     "same-client-id", first)
        self.assertEqual(202, status)
        repeated = self.service.submit_run(self.instance["instance_id"], a_token,
                                           "same-client-id", first)[1]
        self.assertEqual(submitted["task_id"], repeated["task_id"])
        self.assertEqual(1, len(self.provider.prompts))
        self.service.submit_run(self.instance["instance_id"], b_token, "same-client-id", second)
        # Re-approving the same device creates a new PadNote connection and
        # must get a distinct crop path even when the client task ID repeats.
        reapproved_token, reapproved = _pair(self.service, self.instance["instance_id"], "tablet-a")
        self.service.submit_run(self.instance["instance_id"], reapproved_token,
                                "same-client-id", second)
        paths = [Path(re.search(r"Selected image path \(only user-selected crop\): (.+)",
                                prompt["material"]).group(1)) for prompt in self.provider.prompts]
        self.assertNotEqual(paths[0], paths[1])
        self.assertNotEqual(paths[0], paths[2])
        self.assertEqual(a_connection["device_id"], reapproved["device_id"])
        self.assertNotEqual(a_connection["connection_id"], reapproved["connection_id"])
        self.assertEqual(png_a, paths[0].read_bytes())
        self.assertEqual(png_b, paths[1].read_bytes())
        self.assertEqual(png_b, paths[2].read_bytes())
        self.assertNotIn(str(paths[0]), self.provider.prompts[0]["input"])
        self.assertEqual(3, len(self.provider.prompts))

    def test_generic_status_and_artifact_roundtrip_and_revoke(self):
        token, connection = _pair(self.service, self.instance["instance_id"], "tablet-a")
        caps = self.service.capabilities(self.instance["instance_id"], token)
        self.assertTrue(caps["features"]["delivery_contract_v1"])
        self.assertFalse(caps["features"]["note_context_bundle"])
        bundle, png = _selection_bundle()
        payload = self._payload("roundtrip", bundle, png)
        _, created = self.service.submit_run(self.instance["instance_id"], token, "roundtrip", payload)
        row = self.provider.status(connection["connection_id"], created["task_id"])
        row.update(status="completed", stage="completed", output="Answer", png=png,
                   artifacts=[{"id": "image", "name": "result.png", "media_type": "image/png",
                               "size_bytes": len(png), "sha256": hashlib.sha256(png).hexdigest()}],
                   delivery={"status": "delivered", "expected": ["image"], "missing": [],
                             "artifact_count": 1})
        result = self.service.get_run(self.instance["instance_id"], token, created["task_id"])
        self.assertEqual("completed", result["status"])
        self.assertEqual("Answer", result["output"])
        stream, item = self.service.get_artifact(self.instance["instance_id"], token,
                                                  created["task_id"], "image")
        with stream:
            self.assertEqual(png, stream.read())
        self.assertEqual(hashlib.sha256(png).hexdigest(), item["sha256"])
        self.service.revoke_connection(connection["connection_id"])
        with self.assertRaises(Exception):
            self.service.get_run(self.instance["instance_id"], token, created["task_id"])
        self.assertIn(connection["connection_id"], self.provider.revoked)

    def test_selection_capability_is_rejected_for_hermes(self):
        hermes = self.service.add_instance("hermes", "Hermes", "http://127.0.0.1:8642", "key")
        self.service.store.update_instance_check(hermes["instance_id"], health="ready", detail="ready",
                                                 features={"run_submission": True}, executable=True)
        code, _ = self.service.store.create_pair_code(hermes["instance_id"], "https://computer.example")
        req = self.service.store.request_pair(code, "tablet-h", "Tablet")
        self.service.store.decide_pair(req["request_id"], True)
        _, claim = self.service.store.claim_pair(req["request_id"], req["poll_token"])
        token = claim["connections"][0]["token"]
        bundle, png = _selection_bundle()
        payload = self._payload("hermes-selection", bundle, png)
        with self.assertRaises(ValidationError):
            self.service.submit_run(hermes["instance_id"], token, "hermes-selection", payload)

    def test_selection_bundle_requires_capability_and_matching_revision(self):
        token, _ = _pair(self.service, self.instance["instance_id"], "tablet-a")
        bundle, png = _selection_bundle(revision=7)
        payload = self._payload("selection-contract", bundle, png)
        payload.pop("required_capability")
        with self.assertRaises(ValidationError):
            self.service.submit_run(self.instance["instance_id"], token, "selection-contract", payload)
        payload["required_capability"] = "selection_image_bundle"
        payload["source"]["note_revision"] = 8
        with self.assertRaises(ValidationError):
            self.service.submit_run(self.instance["instance_id"], token, "selection-contract", payload)
        payload["source"]["note_revision"] = 7
        payload["expected_outputs"] = ["pdf"]
        with self.assertRaises(ValidationError):
            self.service.submit_run(self.instance["instance_id"], token, "selection-contract", payload)
        self.assertEqual([], self.provider.prompts)

    def test_failed_atomic_image_publish_can_be_retried_without_partial_file(self):
        token, _ = _pair(self.service, self.instance["instance_id"], "tablet-a")
        bundle, png = _selection_bundle()
        payload = self._payload("retry-image-publish", bundle, png)
        with mock.patch("padnote_assistant.bridge.os.link", side_effect=OSError("simulated publish failure")):
            with self.assertRaises(OSError):
                self.service.submit_run(self.instance["instance_id"], token,
                                        "retry-image-publish", payload)
        self.assertEqual([], self.provider.prompts)
        self.assertEqual([], list(self.workspace.rglob("*.tmp")))
        self.assertEqual(202, self.service.submit_run(self.instance["instance_id"], token,
                                                       "retry-image-publish", payload)[0])
        target = Path(self.provider.prompts[0]["material"].split(": ", 1)[1])
        self.assertEqual(png, target.read_bytes())

    def test_long_prompt_is_preserved_without_adding_path_to_bounded_input(self):
        token, _ = _pair(self.service, self.instance["instance_id"], "tablet-a")
        bundle, png = _selection_bundle()
        payload = self._payload("long-prompt", bundle, png)
        long_prompt = "Explain each step. " + "x" * 16000
        payload["input"] = long_prompt
        self.service.submit_run(self.instance["instance_id"], token, "long-prompt", payload)
        submitted = self.provider.prompts[0]
        self.assertLessEqual(len(submitted["input"].encode("utf-16-le")) // 2, 12000)
        self.assertEqual(long_prompt, submitted["input"] + submitted["material"].split("\n\n", 1)[0])
        self.assertRegex(submitted["material"],
                         r"Selected image path \(only user-selected crop\): .+selection\.png")

    def test_dsh_title_is_safely_bounded_and_complete_source_title_is_kept(self):
        token, _ = _pair(self.service, self.instance["instance_id"], "tablet-a")
        full_note_title = "题目🧮" * 60
        bundle, png = _selection_bundle(title=full_note_title)
        payload = self._payload("long-title", bundle, png)
        payload["title"] = "DSH selection · " + full_note_title
        self.service.submit_run(self.instance["instance_id"], token, "long-title", payload)
        submitted = self.provider.prompts[0]
        self.assertLessEqual(_utf16_units(submitted["title"]), 200)
        self.assertFalse(0xD800 <= ord(submitted["title"][-1]) <= 0xDBFF)
        self.assertIn("Source note title: " + full_note_title, submitted["material"])

    def test_material_limit_fails_actionably_without_losing_or_staging_input(self):
        token, _ = _pair(self.service, self.instance["instance_id"], "tablet-a")
        bundle, png = _selection_bundle()
        payload = self._payload("oversized-material", bundle, png)
        full_prompt = "x" * 76001
        payload["input"] = full_prompt
        with self.assertRaisesRegex(ValidationError, r"12,000 \+ 64,000"):
            self.service.submit_run(self.instance["instance_id"], token, "oversized-material", payload)
        self.assertEqual([], self.provider.prompts)
        self.assertEqual([], list(self.workspace.rglob("selection.png")))

    def test_material_near_limit_uses_both_fields_without_truncation(self):
        token, connection = _pair(self.service, self.instance["instance_id"], "tablet-a")
        bundle, png = _selection_bundle()
        payload = self._payload("near-material-limit", bundle, png)
        scope = hashlib.sha256((self.provider.instance_id + "\0" + connection["connection_id"]
                                + "\0near-material-limit").encode()).hexdigest()
        path = self.workspace.resolve() / ".padnote-tasks" / scope / "selection.png"
        marker = f"Selected image path (only user-selected crop): {path}"
        full_prompt = "x" * (12000 + 64000 - _utf16_units(marker) - 2)
        payload["input"] = full_prompt
        self.service.submit_run(self.instance["instance_id"], token, "near-material-limit", payload)
        submitted = self.provider.prompts[0]
        self.assertEqual(64000, _utf16_units(submitted["material"]))
        self.assertEqual(full_prompt[:12000], submitted["input"])
        self.assertTrue(submitted["material"].startswith(full_prompt[12000:]))
        self.assertLessEqual(_utf16_units(submitted["input"]), 12000)

    def test_utf16_title_truncation_keeps_surrogate_pairs_intact(self):
        title = "a" * 199 + "🧮" + "b"
        bounded = _truncate_utf16(title, 200)
        self.assertEqual("a" * 199, bounded)
        self.assertEqual(199, _utf16_units(bounded))
        left, right = _split_utf16("a" * 11999 + "🧮tail", 12000)
        self.assertEqual("a" * 11999, left)
        self.assertEqual("🧮tail", right)

