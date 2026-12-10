from __future__ import annotations

import hashlib
import io
import os
import stat
import threading
import time
import uuid
from contextlib import ExitStack, contextmanager
import copy
import json
import posixpath
import re
import secrets
import urllib.parse
from pathlib import Path, PurePosixPath
from typing import Any

from . import discovery
from .bundles import (
    collect_artifacts,
    input_snapshot_digest,
    open_artifact,
    open_pinned_builtin_video_artifact,
    prepare_followup_directory,
    prepare_task_directory,
    public_artifacts,
    task_bundle_type,
    MAX_ARTIFACT_DEPTH,
    MAX_BUNDLE_ENTRIES,
    MAX_EXPANDED_BYTES,
    _hash_descriptor,
    _open_relative_regular,
)
from .hermes import CredentialVault, HermesClient, HermesError, normalize_run
from .run_controls import RunControlQueue
from .secure_store import BuiltinCredentialVault, SecureStoreError
from .profiles import read_hermes_profile
from .security import (ValidationError, canonical_json, validate_builtin_video_provider,
                       payload_digest as task_payload_digest, validate_identifier,
                       validate_lan_url, validate_public_url, validate_text)
from .state import AuthorizationError, ConflictError, PairingError, StateStore
from .dsh_provider import DshProvider, DshProviderError
from .video_worker import (VideoWorker, VideoWorkerConfig, VideoWorkerError,
                           not_configured_runtime_diagnostics, _validate_inspection)
from .video_preview import (binding_from_submission, capture_review_snapshot, open_preview,
                            public_review, verify_request_binding)
from .video_scheduler import VideoOperationScheduler
from .video_operations import normalize_parameters, payload_digest
from .video_worker import _MAX_REVISE_FEEDBACK_BYTES, _bounded_feedback_bytes
from .wsl_hermes import WslHermesError, WslHermesManager, WslTaskContext, WslTaskFile


TERMINAL_STATUSES = {"completed", "failed", "cancelled", "interrupted"}


def _utf16_units(value: str) -> int:
    return len(value.encode("utf-16-le")) // 2


def _truncate_utf16(value: str, maximum: int) -> str:
    result: list[str] = []
    used = 0
    for char in value:
        units = 2 if ord(char) > 0xFFFF else 1
        if used + units > maximum:
            break
        result.append(char)
        used += units
    return "".join(result)


def _split_utf16(value: str, maximum: int) -> tuple[str, str]:
    prefix = _truncate_utf16(value, maximum)
    return prefix, value[len(prefix):]


def _valid_cancel_result(result: Any, operation: dict[str, Any]) -> bool:
    return isinstance(result, dict) and set(result) == {
        "ok", "status", "operation_id", "attempt_id", "reason"} \
        and result.get("operation_id") == operation.get("operation_id") \
        and result.get("attempt_id") == operation.get("attempt_id") \
        and ((result.get("status") == "verified_cancelled"
              and result.get("reason") == "cancel_receipt_match" and result.get("ok") is True)
             or (result.get("status") == "unconfirmed"
                 and result.get("reason") == "cancel_pending" and result.get("ok") is True)
             or (result.get("status") == "unconfirmed" and result.get("ok") is False))


def _wsl_input_files(input_root: Path) -> tuple[tuple[WslTaskFile, ...], str]:
    """Return the exact, bounded input file manifest used by input_snapshot_digest."""
    digest_before = input_snapshot_digest(input_root)
    files: list[PurePosixPath] = []
    pending: list[tuple[Path, PurePosixPath]] = [(input_root, PurePosixPath())]
    entries_seen = 0
    try:
        if not stat.S_ISDIR(os.lstat(input_root).st_mode):
            raise ValidationError("source snapshot root is not a regular directory")
        while pending:
            directory, prefix = pending.pop()
            with os.scandir(directory) as entries:
                for entry in entries:
                    relative = prefix / entry.name
                    entries_seen += 1
                    if entries_seen > 32 or len(relative.parts) > MAX_ARTIFACT_DEPTH or entry.is_symlink():
                        raise ValidationError("source snapshot contains an unsafe path")
                    if entry.is_dir(follow_symlinks=False):
                        pending.append((Path(entry.path), relative))
                    elif entry.is_file(follow_symlinks=False):
                        files.append(relative)
                        if len(files) > MAX_BUNDLE_ENTRIES:
                            raise ValidationError("source snapshot contains too many files")
                    else:
                        raise ValidationError("source snapshot contains a non-regular entry")
    except (OSError, ValueError) as error:
        raise ValidationError("source snapshot cannot be safely enumerated") from error

    result: list[WslTaskFile] = []
    total = 0
    for relative in sorted(files, key=lambda item: item.as_posix()):
        descriptor = _open_relative_regular(input_root, relative)
        try:
            size = os.fstat(descriptor).st_size
            total += size
            if size > MAX_EXPANDED_BYTES or total > MAX_EXPANDED_BYTES:
                raise ValidationError("source snapshot is too large")
            digest = _hash_descriptor(descriptor, size)
            result.append(WslTaskFile(relative.as_posix(), size, digest))
        finally:
            os.close(descriptor)
    digest_after = input_snapshot_digest(input_root)
    if digest_after != digest_before:
        raise ValidationError("source snapshot changed while being prepared for WSL")
    return tuple(result), digest_after


def _wsl_projection_matches_context(projected: Any, context: WslTaskContext) -> bool:
    if not isinstance(projected, dict):
        return False
    expected = {
        "task_id": context.task_id,
        "instance_id": context.instance_id,
        "instance_binding_sha256": context.instance_binding_sha256,
        "distro_id": context.distro_id.lower(),
        "profile": context.profile_id,
        "profile_home": context.profile_home,
        "input_digest": context.input_digest,
        "conversation_id": context.conversation_id,
        "parent_digest": context.parent_digest,
        "parent_readonly_enforced": False,
    }
    if any(projected.get(key) != value for key, value in expected.items()) \
            or type(projected.get("uid")) is not int or projected.get("uid") != context.distro_uid:
        return False

    def clean_absolute_path(value: Any) -> bool:
        if not isinstance(value, str) or not value.startswith("/") or "\\" in value:
            return False
        try:
            return len(value.encode("utf-8", "strict")) <= 4096 \
                and not any(ord(char) < 32 or ord(char) == 127 for char in value) \
                and posixpath.normpath(value) == value
        except UnicodeEncodeError:
            return False

    tasks_root = projected.get("tasks_root")
    task_root = projected.get("task_root")
    input_root = projected.get("input_root")
    output_root = projected.get("output_root")
    if not all(clean_absolute_path(path) for path in
               (tasks_root, task_root, input_root, output_root)):
        return False
    if tasks_root == "/" or task_root != posixpath.join(tasks_root, context.task_id) \
            or input_root != posixpath.join(task_root, "input") \
            or output_root != posixpath.join(task_root, "output"):
        return False

    parent_root = projected.get("parent_input_root")
    if context.conversation_id is None:
        return parent_root is None
    return clean_absolute_path(parent_root) and parent_root == posixpath.join(
        tasks_root, context.conversation_id, "input")


class BridgeService:
    def __init__(self, state_dir: Path, *, allow_test_http: bool = False, clock=time.time,
                 video_node: Path | None = None, video_skill_root: Path | None = None,
                 async_submission: bool = False, dsh_session: DshProvider | None = None):
        if (video_node is None) != (video_skill_root is None):
            raise VideoWorkerError(
                "invalid_configuration", "Video worker configuration is invalid")
        self.store = StateStore(state_dir, clock=clock)
        self._closed = False
        try:
            self.vault = CredentialVault()
            self.builtin_vault = BuiltinCredentialVault()
            self.video_worker: VideoWorker | None = None
            if video_node is not None and video_skill_root is not None:
                config = VideoWorkerConfig(
                    Path(video_node), Path(video_skill_root), self.store.tasks_dir)
                self.video_worker = VideoWorker(config)
            self.allow_test_http = allow_test_http
            self.clock = clock
            self._dsh_session = dsh_session
            self.dsh_providers: dict[str, DshProvider] = {}
            self.refresh_discovery()
            self.last_pair_payload: dict[str, Any] | None = None
            self.last_pair_context: dict[str, Any] | None = None
            # Set by the launcher when same-network connection is enabled.
            self.lan_identity = None
            self.lan_port: int | None = None
            self.last_pair_expires_at: int = 0
            self.async_submission = bool(async_submission)
            self._submission_condition = threading.Condition()
            self._submission_workers: set[threading.Thread] = set()
            self._submission_slots = threading.BoundedSemaphore(2)
            self._accepting_submissions = True
            self._operation_locks: dict[str, threading.Lock] = {}
            self._operation_locks_guard = threading.Lock()
            self._health_probe_lock = threading.Lock()
            self._health_probe_inflight: set[str] = set()
            self._health_probe_slots = threading.BoundedSemaphore(2)
            self._video_lifecycle_lock = threading.Lock()
            self._video_lifecycle_condition = threading.Condition(self._video_lifecycle_lock)
            self._active_video_reconciliations = 0
            self._active_video_cancellations = 0
            self._video_cancel_operations: set[str] = set()
            self._video_close_condition = threading.Condition()
            self._video_close_started = False
            self._video_close_finished = False
            self._accepting_video_operations = True
            self._video_scheduler: VideoOperationScheduler | None = None
            self._video_scheduler_healthy = False
            # The plaintext feedback of one queued revision at a time, keyed by
            # operation id. The ledger stores only the digest binding; the bytes
            # ride from the HTTP request to the staging call and are never
            # persisted here -- the Skill's staging directory is the sole
            # durable home for them.
            self._video_revise_feedback: dict[str, str] = {}
            self.wsl_hermes = WslHermesManager()
            if dsh_session is None:
                self._reload_configured_profiles()
            self._run_controls = RunControlQueue(self)
            if self.video_worker is not None:
                self._start_video_scheduler()
        except BaseException:
            scheduler = getattr(self, "_video_scheduler", None)
            if scheduler is not None:
                scheduler.close()
            self.store.close()
            raise

    def close(self) -> None:
        with self._video_close_condition:
            while self._video_close_started and not self._video_close_finished:
                self._video_close_condition.wait()
            if self._video_close_finished:
                return
            self._video_close_started = True
        with self._video_lifecycle_condition:
            self._accepting_video_operations = False
            self._closed = True
            while self._active_video_reconciliations or self._active_video_cancellations:
                self._video_lifecycle_condition.wait()
        try:
            deadline = time.monotonic() + 60.0
            wsl_manager = getattr(self, "wsl_hermes", None)
            if wsl_manager is not None and not wsl_manager.close(timeout=max(0.0, deadline - time.monotonic())):
                raise RuntimeError("WSL operations have not stopped; state owner retained")
            controls = getattr(self, "_run_controls", None)
            if controls is not None and not controls.close(timeout=max(0.0, deadline - time.monotonic())):
                raise RuntimeError("Run control workers have not stopped; state owner retained")
            with self._submission_condition:
                self._accepting_submissions = False
                while self._submission_workers:
                    remaining = deadline - time.monotonic()
                    if remaining <= 0:
                        # Keep the store open and owned so active workers cannot write after close.
                        raise RuntimeError("Submission workers have not stopped; state owner retained")
                    self._submission_condition.wait(timeout=remaining)
            scheduler = self._video_scheduler
            if scheduler is not None:
                if not scheduler.close():
                    raise RuntimeError("video scheduler has not stopped")
            # Every callback has finished; whatever is left is plaintext of
            # reservations that never reached their staging call.
            with self._video_lifecycle_lock:
                self._video_revise_feedback.clear()
            self.vault = CredentialVault()
            # The OS keychain owns persistent keys; replacing the in-memory
            # Hermes vault on close does not remove provider credentials.
            self.store.close()
        except BaseException:
            with self._video_close_condition:
                self._video_close_started = False
                self._video_close_condition.notify_all()
            raise
        else:
            with self._video_close_condition:
                self._video_close_finished = True
                self._video_close_condition.notify_all()

    def _start_video_scheduler(self) -> bool:
        if self.video_worker is None or self._closed:
            return False
        if self._video_scheduler is not None:
            return self._video_scheduler_healthy and not self._video_scheduler.halted
        scheduler = VideoOperationScheduler(
            self.store, self._execute_video_operation, self._video_operation_finished)
        self._video_scheduler = scheduler
        self._video_scheduler_healthy = scheduler.start()
        return self._video_scheduler_healthy

    def __enter__(self) -> BridgeService:
        return self

    def __exit__(self, _type, _value, _traceback) -> None:
        self.close()

    def refresh_discovery(self, *, home: Path | None = None, path_value: str | None = None) -> list[dict]:
        self.discovery_results = [] if self._dsh_session else discovery.discover(home, path_value)
        self.dsh_providers = {}
        for stale in self.store.list_instances():
            if stale.get("kind") == "dsh" and stale.get("executable"):
                self.store.update_instance_check(stale["instance_id"], health="unavailable",
                                                 detail="DSH workspace is not currently active",
                                                 features=stale.get("features", {}), executable=False)
        try:
            providers = [self._dsh_session] if self._dsh_session else list(DshProvider.discover())
        except (OSError, ValueError):
            providers = []
        for provider in providers:
            stable_id = str(uuid.uuid5(uuid.NAMESPACE_URL, "padnote-dsh:" + provider.instance_id))
            self.dsh_providers[stable_id] = provider
            endpoint = f"http://127.0.0.1:{provider.port}"
            current = next((item for item in self.store.list_instances()
                            if item.get("instance_id") == stable_id), None)
            if current is None:
                self.store.add_instance("dsh", "DSH · " + provider.session_id[:8], endpoint,
                                        instance_id=stable_id)
            else:
                self.store.update_dsh_instance(stable_id, endpoint)
            self.store.update_instance_check(stable_id, health="ready", detail="Connected to local DSH workspace",
                                             features={"run_submission": True, "run_status": True,
                                                       "task_bundle": True, "artifacts": True,
                                                       "selection_image_bundle": True,
                                                       "dsh_auto_dispatch": getattr(provider, "auto_dispatch", False) is True}, executable=True)
        return list(self.discovery_results)

    def add_instance(self, kind: str, name: str, base_url: str, api_key: str | None = None,
                     *, provider_model: str | None = None,
                     provider_region: str | None = None,
                     response_mode: str | None = None,
                     tts_model: str | None = None,
                     tts_voice: str | None = None) -> dict:
        if kind == "builtin_video":
            provider_region = provider_region or "international"
            base_url = validate_builtin_video_provider(base_url, provider_region)
            fingerprint = self._key_fingerprint(api_key) if api_key else None
            instance = self.store.add_instance(
                kind, name, base_url, credential_fingerprint=fingerprint,
                provider_model=provider_model, provider_region=provider_region,
                response_mode=response_mode, tts_model=tts_model, tts_voice=tts_voice)
            if api_key:
                try:
                    self.builtin_vault.set(instance["instance_id"], api_key)
                except SecureStoreError as error:
                    # Do not leave a configured-but-unusable public identity.
                    self.store.retire_instance(instance["instance_id"], "Secure storage is unavailable.")
                    raise ValidationError(str(error)) from error
            return instance
        fingerprint = self._key_fingerprint(api_key) if api_key else None
        instance = self.store.add_instance(
            kind, name, base_url, credential_fingerprint=fingerprint)
        if api_key:
            self.vault.set(instance["instance_id"], api_key)
        return instance

    def import_discovered_profile(self, path: str) -> dict:
        allowed = {
            str(Path(item["path"]).expanduser().resolve())
            for item in self.discovery_results
            if item.get("kind") == "hermes" and Path(item.get("path", "")).name == ".env"
        }
        selected = str(Path(path).expanduser().resolve())
        if selected not in allowed:
            raise ValidationError("Selected profile is not a discovered Hermes .env")
        profile = read_hermes_profile(Path(selected))
        profile_lock = "profile:" + hashlib.sha256(profile.path.encode("utf-8")).hexdigest()
        with self._operation_lock(profile_lock):
            matching = [item for item in self.store.list_instances()
                        if item.get("config_ref") == profile.path and not item.get("retired_at")]
            instance = next((item for item in matching
                             if item.get("config_fingerprint") == profile.fingerprint
                             and item.get("base_url") == profile.base_url), None)
            if instance is None:
                for old in matching:
                    with self._operation_lock("instance:" + old["instance_id"]):
                        self.store.retire_instance(
                            old["instance_id"],
                            "Hermes API address or key changed. Pair again with the new instance.")
                        self.vault.clear(old["instance_id"])
                instance = self.store.add_instance(
                    "hermes", f"Hermes · {Path(profile.path).parent.name or 'default'}",
                    profile.base_url, config_ref=profile.path,
                    config_fingerprint=profile.fingerprint,
                    credential_fingerprint=self._key_fingerprint(profile.api_key))
            elif not instance.get("credential_fingerprint"):
                instance = self.store.set_credential_fingerprint(
                    instance["instance_id"], self._key_fingerprint(profile.api_key))
            self.vault.set(instance["instance_id"], profile.api_key)
            return instance

    def wsl_distros(self) -> list[dict[str, str]]:
        return self.wsl_hermes.list_distros()

    def wsl_begin_profiles(self, distro_id: str) -> str:
        return self.wsl_hermes.begin_profile_discovery(distro_id)

    def wsl_operation(self, operation_id: str) -> dict[str, Any]:
        return self.wsl_hermes.operation_status(operation_id)

    def wsl_cancel_wait(self, operation_id: str) -> dict[str, Any]:
        return self.wsl_hermes.cancel_wait(operation_id)

    def wsl_inspect_profile(self, distro_id: str, profile_id: str) -> dict[str, Any]:
        return self.wsl_hermes.create_preview(distro_id, profile_id)

    def wsl_connect_profile(self, preview_token: str) -> str:
        preview = self.wsl_hermes.consume_preview(preview_token)

        def work(_operation):
            distro_id = preview["distro_id"]
            profile_id = preview["profile_id"]
            plan = preview["plan"]
            mode = preview["mode"]
            initial = self.wsl_hermes.inspect(distro_id, profile_id)
            initial_endpoint = self.wsl_hermes.inspect(distro_id, "default") \
                if mode == "shared" and profile_id != "default" else initial
            initial_values = initial_endpoint.get("effective", {})
            initial_host = initial_values.get("host", "127.0.0.1")
            initial_port = initial_values.get("port", 8642)
            if initial_host not in {"127.0.0.1", "::1", "[::1]"} or type(initial_port) is not int:
                raise WslHermesError("api_endpoint_unsafe", "Hermes API 必须监听本机回环地址。")
            initial_url_host = "[::1]" if initial_host in {"::1", "[::1]"} else "127.0.0.1"
            initial_url = f"http://{initial_url_host}:{initial_port}"
            updates_needed = any(bool(item.get("updates")) for item in plan.get("targets", []))
            # Detect an already-live endpoint before changing any guest setting,
            # including when Hermes' private gateway-state file is absent.
            preflight = HermesClient(initial_url, initial_values.get("key"), timeout=2.0).check_capabilities()
            if preflight.health != "not_running":
                if updates_needed:
                    raise WslHermesError("restart_required", "Hermes API 接口似乎已运行。没有修改配置；请先确认并手动重启所选网关，再重新检查。")
                if not preflight.executable:
                    raise WslHermesError("api_check_failed", "已发现本机接口，但未通过 Hermes 能力校验；没有修改配置。")
            self.wsl_hermes.apply_api_updates(distro_id, plan)
            snapshot = self.wsl_hermes.inspect(distro_id, profile_id)
            mode = snapshot.get("mode")
            selected_values = snapshot.get("effective", {})
            endpoint_snapshot = self.wsl_hermes.inspect(distro_id, "default") \
                if mode == "shared" and profile_id != "default" else snapshot
            endpoint_values = endpoint_snapshot.get("effective", {})
            if mode == "shared" and profile_id != "default":
                if not selected_values.get("key") or endpoint_snapshot.get("api_state") != "configured":
                    raise WslHermesError("api_not_configured", "共享网关或所选 profile 的本机 API key 尚未准备好；未注册连接。")
            elif snapshot.get("api_state") != "configured":
                raise WslHermesError("api_not_configured", "Hermes 本机 API 接口尚未准备好；未注册连接。")
            host = endpoint_values.get("host", "127.0.0.1")
            port = endpoint_values.get("port")
            if host not in {"127.0.0.1", "::1", "[::1]"} or type(port) is not int:
                raise WslHermesError("api_endpoint_unsafe", "Hermes API 必须监听本机回环地址。")
            host_url = "[::1]" if host in {"::1", "[::1]"} else "127.0.0.1"
            base_url = f"http://{host_url}:{port}"
            api_prefix = f"/p/{profile_id}" if mode == "shared" and profile_id != "default" else ""
            api_key = selected_values.get("key")
            if not isinstance(api_key, str) or not api_key:
                raise WslHermesError("api_key_missing", "所选 Hermes 配置没有本机 API key。")
            identity_key = f"wsl://{snapshot['distro_id'].strip('{}').lower()}/{snapshot['uid']}/{profile_id}"
            config_ref = identity_key + "?home=" + urllib.parse.quote(snapshot["home"], safe="") \
                + "&mode=" + urllib.parse.quote(mode, safe="") \
                + "&prefix=" + urllib.parse.quote(api_prefix, safe="")
            key_fingerprint = self._key_fingerprint(api_key)
            identity = {"config_ref": config_ref, "base_url": base_url,
                        "api_prefix": api_prefix, "key_fingerprint": key_fingerprint}
            host_key = endpoint_values.get("key")
            if not isinstance(host_key, str) or not host_key:
                raise WslHermesError("api_key_missing", "所选网关没有可用的本机 API key。")
            host_identity = {"distro_id": snapshot["distro_id"], "uid": snapshot["uid"],
                             "home": endpoint_snapshot["home"],
                             "host_profile": "default" if mode == "shared" else profile_id,
                             "mode": mode, "base_url": base_url,
                             "key_fingerprint": self._key_fingerprint(host_key)}
            config_fingerprint = hashlib.sha256(canonical_json(identity)).hexdigest()
            client = HermesClient(base_url, api_key, api_prefix=api_prefix, timeout=2.0)
            capability = client.check_capabilities()
            started = False
            if capability.executable:
                pass
            elif capability.health != "not_running":
                raise WslHermesError("api_check_failed", "已发现本机接口，但身份或能力校验未通过；没有重新启动网关。")
            else:
                start_result = self.wsl_hermes.start_gateway(distro_id, profile_id, mode, host_identity)
                started = bool(start_result.get("started"))
                deadline = time.monotonic() + 30.0
                while time.monotonic() < deadline:
                    capability = HermesClient(base_url, api_key, api_prefix=api_prefix,
                                              timeout=2.0).check_capabilities()
                    if capability.executable:
                        break
                    if capability.health not in {"not_running", "error"}:
                        raise WslHermesError("api_check_failed", "Hermes 网关已响应，但能力校验未通过。")
                    time.sleep(0.7)
                else:
                    raise WslHermesError("gateway_start_unconfirmed", "已请求启动 Hermes 网关，但在限定时间内未确认接口可用。请检查状态后再试，不要重复启动。")
            matching = [item for item in self.store.list_instances()
                        if str(item.get("config_ref", "")).startswith(identity_key + "?")
                        and not item.get("retired_at")]
            instance = next((item for item in matching
                             if item.get("config_fingerprint") == config_fingerprint
                             and item.get("base_url") == base_url), None)
            if instance is None:
                for old in matching:
                    self.store.retire_instance(old["instance_id"],
                        "WSL Hermes profile identity changed; its previous task history remains separate.")
                    self.vault.clear(old["instance_id"])
                instance = self.store.add_instance(
                    "hermes", f"Hermes · WSL {snapshot['distro_name']} · {profile_id}", base_url,
                    config_ref=config_ref, config_fingerprint=config_fingerprint,
                    credential_fingerprint=key_fingerprint)
            with self._operation_lock("instance:" + instance["instance_id"]):
                current_instance = self.store.get_instance(instance["instance_id"])
                if current_instance.get("retired_at") or current_instance.get("config_fingerprint") != config_fingerprint:
                    raise WslHermesError("stale_instance", "WSL profile identity changed during connection; inspect it again")
                self.store.update_instance_check(instance["instance_id"], health=capability.health,
                    detail=capability.detail, features=capability.features,
                    executable=capability.executable, expected_identity=current_instance)
                if capability.executable:
                    self.vault.set(instance["instance_id"], api_key)
                else:
                    self.vault.clear(instance["instance_id"])
                    raise WslHermesError("capability_missing", "Hermes API 未提供 PadNote 所需的任务能力。")
            return {"instance_id": instance["instance_id"], "instance_name": instance["name"],
                    "health": capability.health, "features": capability.features,
                    "message": "Hermes 已连接并通过能力检查。" if not started else "Hermes 网关已启动并连接。"}

        return self.wsl_hermes.submit_operation(preview["distro_id"], "applying_api_settings", work)

    def _wsl_api_prefix(self, config_ref: str | None) -> str:
        if not isinstance(config_ref, str) or not config_ref.startswith("wsl://"):
            return ""
        parsed = urllib.parse.urlsplit(config_ref)
        query = urllib.parse.parse_qs(parsed.query, keep_blank_values=False)
        prefix = query.get("prefix", [""])[0]
        if prefix and not re.fullmatch(r"/p/[a-z0-9][a-z0-9_-]{0,63}", prefix):
            raise ValidationError("Stored WSL API route is invalid; reconnect this profile")
        return prefix

    def _reload_configured_profiles(self) -> None:
        for instance in self.store.list_instances():
            if instance.get("retired_at"):
                self.vault.clear(instance["instance_id"])
                continue
            config_ref = instance.get("config_ref")
            if not config_ref:
                continue
            if config_ref.startswith("wsl://"):
                self.vault.clear(instance["instance_id"])
                self.store.update_instance_check(
                    instance["instance_id"], health="wsl_reconnect_required",
                    detail="WSL 配置引用已保留；请明确选择运行中的发行版并重新连接。不会自动启动 WSL。",
                    features={}, executable=False)
                continue
            try:
                profile = read_hermes_profile(Path(config_ref))
            except ValidationError as error:
                self.vault.clear(instance["instance_id"])
                self.store.update_instance_check(
                    instance["instance_id"], health="profile_unavailable", detail=str(error),
                    features={}, executable=False)
                continue
            if profile.fingerprint != instance.get("config_fingerprint") \
                    or profile.base_url != instance.get("base_url"):
                self.store.retire_instance(
                    instance["instance_id"],
                    "Hermes profile changed; choose Use this profile again and pair with the new instance.")
                self.vault.clear(instance["instance_id"])
                continue
            if not instance.get("credential_fingerprint"):
                self.store.set_credential_fingerprint(
                    instance["instance_id"], self._key_fingerprint(profile.api_key))
            self.vault.set(instance["instance_id"], profile.api_key)

    def configure_key(self, instance_id: str, api_key: str) -> dict[str, Any]:
        fingerprint = self._key_fingerprint(api_key)
        with self._operation_lock("instance:" + instance_id):
            instance = self.store.get_instance(instance_id)
            if instance.get("retired_at"):
                raise ValidationError("This Agent identity is retired; add or import it as a new instance")
            if instance["kind"] == "builtin_video":
                if instance.get("credential_fingerprint") == fingerprint:
                    try:
                        self.builtin_vault.set(instance_id, api_key)
                    except SecureStoreError as error:
                        raise ValidationError(str(error)) from error
                    return instance
                if instance.get("credential_fingerprint") is not None \
                        or self.store.has_instance_history(instance_id):
                    self.store.retire_instance(
                        instance_id,
                        "Provider key changed. Existing device grants require pairing again.")
                    try:
                        self.builtin_vault.clear(instance_id)
                    except SecureStoreError:
                        pass
                    replacement = self.store.add_instance(
                        instance["kind"], instance["name"], instance["base_url"],
                        credential_fingerprint=fingerprint,
                        provider_model=instance.get("provider_model"),
                        provider_region=instance.get("provider_region"),
                        response_mode=instance.get("response_mode"),
                        tts_model=instance.get("tts_model"),
                        tts_voice=instance.get("tts_voice"))
                    try:
                        self.builtin_vault.set(replacement["instance_id"], api_key)
                    except SecureStoreError as error:
                        self.store.retire_instance(replacement["instance_id"], "Secure storage is unavailable.")
                        raise ValidationError(str(error)) from error
                    return replacement
                try:
                    self.builtin_vault.set(instance_id, api_key)
                except SecureStoreError as error:
                    raise ValidationError(str(error)) from error
                try:
                    instance = self.store.set_credential_fingerprint(instance_id, fingerprint)
                except BaseException:
                    self.builtin_vault.clear(instance_id)
                    raise
                return instance
            existing_fingerprint = instance.get("credential_fingerprint")
            if existing_fingerprint == fingerprint:
                if str(instance.get("config_ref", "")).startswith("wsl://"):
                    raise ValidationError("Reconnect this WSL profile from the WSL section; its key is loaded only from the selected guest profile")
                self.vault.set(instance_id, api_key)
                return instance
            if existing_fingerprint is None and not self.store.has_instance_history(instance_id):
                instance = self.store.set_credential_fingerprint(instance_id, fingerprint)
                self.vault.set(instance_id, api_key)
                return instance
            if instance.get("config_ref"):
                raise ValidationError("The selected profile key changed; use this profile again and re-pair")
            self.store.retire_instance(
                instance_id, "Hermes key changed. Existing device grants cannot use the new identity; pair again.")
            self.vault.clear(instance_id)
            replacement = self.store.add_instance(
                instance["kind"], instance["name"], instance["base_url"],
                credential_fingerprint=fingerprint)
            self.vault.set(replacement["instance_id"], api_key)
            return replacement

    def revoke_builtin_credential(self, instance_id: str) -> None:
        with self._operation_lock("instance:" + instance_id):
            instance = self.store.get_instance(instance_id)
            if instance.get("kind") != "builtin_video":
                raise ValidationError("This credential belongs to a different provider")
            # Retire first, then invalidate every paired device before deleting
            # the OS secret. Any storage failure leaves the old identity unusable.
            self.store.retire_instance(instance_id, "Built-in provider credential was revoked.")
            for connection in self.store.list_connections():
                if connection.get("instance_id") == instance_id and not connection.get("revoked_at"):
                    self.revoke_connection(connection["connection_id"])
            try:
                self.builtin_vault.clear(instance_id)
            except SecureStoreError as error:
                raise ValidationError(str(error)) from error

    def check_instance(self, instance_id: str) -> dict:
        initial = self.store.get_instance(instance_id)
        if initial.get("kind") == "hermes":
            return self._check_hermes_live(instance_id)
        with self._operation_lock("instance:" + instance_id):
            instance = self.store.get_instance(instance_id)
            if instance.get("retired_at"):
                raise ValidationError("This Agent identity is retired; pair with its replacement")
            if instance["kind"] == "builtin_video":
                ready = self.video_worker is not None and self._video_scheduler_healthy \
                    and not self._closed
                configured = self.builtin_vault.has(instance_id)
                return self.store.update_instance_check(
                    instance_id,
                    health="ready" if ready and configured else "needs_configuration",
                    detail=(("内置视频引擎与操作系统安全存储已就绪。"
                             if self.builtin_vault.persistent else
                             "内置视频引擎已就绪；API key 仅在本次启动期间有效。")
                            if ready and configured else
                            "请配置安全保存的供应商 API key，并确认本机视频引擎可用。"),
                    features={"task_bundle": ready and configured,
                              "video_operations": ready and configured,
                              "video_production": ready and configured,
                              "video_revision": False},
                    executable=ready and configured,
                )
            if instance["kind"] != "hermes":
                return self.store.update_instance_check(
                    instance_id,
                    health="unsupported",
                    detail="OpenClaw 已发现，但本版尚未接通任务执行。",
                    features={},
                    executable=False,
                )
            client = self._hermes(instance_id, allow_unchecked=True)
            result = client.check_capabilities()
            return self.store.update_instance_check(
                instance_id,
                health=result.health,
                detail=result.detail,
                features=result.features,
                executable=result.executable,
            )

    def _check_hermes_live(self, instance_id: str) -> dict[str, Any]:
        snapshot = self.store.get_instance(instance_id)
        if snapshot.get("kind") != "hermes":
            raise ValidationError("OpenClaw task execution is not implemented")
        if snapshot.get("retired_at"):
            raise ValidationError("This Agent identity is retired; pair with its replacement")
        if not self._health_probe_slots.acquire(blocking=False):
            pending = dict(snapshot)
            pending.update(health="checking", executable=False, _probe_pending=True)
            return pending
        registered = False
        try:
            with self._health_probe_lock:
                if instance_id in self._health_probe_inflight:
                    pending = dict(snapshot)
                    pending.update(health="checking", executable=False, _probe_pending=True)
                    return pending
                self._health_probe_inflight.add(instance_id)
                registered = True
            if self._closed:
                raise ConflictError("Bridge is closing")
            if not self.vault.has(instance_id):
                if self._closed:
                    raise ConflictError("Bridge is closing")
                return self.store.update_instance_check(
                    instance_id, health="credential_missing",
                    detail="Hermes API key is not configured on this computer.",
                    features={}, executable=False, expected_identity=snapshot)
            client = self._hermes(instance_id, allow_unchecked=True, request_timeout=3.0)
            result = client.check_capabilities()
            if self._closed:
                raise ConflictError("Bridge is closing")
            return self.store.update_instance_check(
                instance_id, health=result.health, detail=result.detail,
                features=result.features, executable=result.executable,
                expected_identity=snapshot)
        finally:
            if registered:
                with self._health_probe_lock:
                    self._health_probe_inflight.discard(instance_id)
            self._health_probe_slots.release()

    def create_pair_payload(self, instance_id: str, public_url: str) -> dict[str, Any]:
        url = validate_public_url(public_url, allow_loopback_http=self.allow_test_http)
        _, payload = self.store.create_pair_code(instance_id, url)
        return self._remember_pair(instance_id, payload)

    def create_lan_pair_payload(self, instance_id: str, address: str) -> dict[str, Any]:
        """Pair a tablet on the same network, pinned to this computer's certificate."""
        if self.lan_identity is None or self.lan_port is None:
            raise ValidationError("same-network connection is not enabled")
        url = validate_lan_url(f"https://{address}:{self.lan_port}")
        _, payload = self.store.create_pair_code(instance_id, url, self.lan_identity.sha256)
        return self._remember_pair(instance_id, payload)

    def _remember_pair(self, instance_id: str, payload: dict[str, Any]) -> dict[str, Any]:
        expires_at = int(self.clock()) + self.store.PAIR_TTL_SECONDS
        copied_payload = dict(payload)
        self.last_pair_context = {
            "payload": copied_payload,
            "instance_id": instance_id,
            "expires_at": expires_at,
        }
        self.last_pair_payload = copied_payload
        self.last_pair_expires_at = expires_at
        return dict(payload)

    def request_pair(self, payload: dict[str, Any]) -> tuple[int, dict[str, Any]]:
        return 202, self.store.request_pair(
            validate_text(payload.get("code"), "code", 200),
            payload.get("device_id"),
            payload.get("device_name"),
        )

    def claim_pair(self, payload: dict[str, Any]) -> tuple[int, dict[str, Any]]:
        request_id = validate_identifier(payload.get("request_id"), "request_id")
        poll_token = validate_text(payload.get("poll_token"), "poll_token", 200)
        status, result = self.store.claim_pair(request_id, poll_token)
        for linked in result.get("connections", []):
            if linked.get("kind") != "dsh":
                continue
            instance_id, token = linked.get("instance_id"), linked.get("token")
            connection = self.store.authenticate(instance_id, token)
            provider = self.dsh_providers.get(instance_id)
            if provider is None:
                self.store.revoke_connection(connection["connection_id"])
                raise ConflictError("The DSH workspace is no longer available")
            try:
                with self._operation_lock("connection:" + connection["connection_id"]):
                    self.store.authenticate(instance_id, token)
                    if connection.get("dsh_auto_dispatch") is True:
                        ack = provider.approve(connection["connection_id"], connection["device_name"],
                                               auto_dispatch=True)
                        if not isinstance(ack, dict) or ack.get("auto_dispatch") is not True:
                            raise ConflictError("DSH 未确认自动执行授权，请更新插件后重新配对")
                    else:
                        provider.approve(connection["connection_id"], connection["device_name"])
                    try:
                        self.store.authenticate(instance_id, token)
                    except AuthorizationError:
                        try:
                            provider.revoke(connection["connection_id"])
                        finally:
                            raise
            except Exception:
                self.store.revoke_connection(connection["connection_id"])
                try:
                    provider.revoke(connection["connection_id"])
                except OSError:
                    pass
                raise
        return status, result

    def approve_pair(self, request_id: str, approved: bool, *, dsh_auto_dispatch: bool = False) -> None:
        self.store.decide_pair(request_id, approved, dsh_auto_dispatch=dsh_auto_dispatch)

    def revoke_connection(self, connection_id: str) -> None:
        # Persist the revocation before waiting behind an in-flight operation.
        # Requests already queued on this connection will then fail their
        # second authentication check instead of each reaching Hermes first.
        current = self.store.snapshot().get("connections", {}).get(connection_id, {})
        instance_id = current.get("instance_id")
        provider = self.dsh_providers.get(instance_id)
        self.store.revoke_connection(connection_id)
        if provider is not None and instance_id:
            try:
                provider.revoke(connection_id)
            except OSError:
                pass
        with self._operation_lock("connection:" + connection_id):
            pass

    def capabilities(self, instance_id: str, bearer: str, *, probe_agent: bool = False) -> dict[str, Any]:
        # Built-in production can hold connection/instance locks for a paid render.
        # Capability polling is a read-only snapshot and must stay responsive.
        connection = self.store.authenticate(instance_id, bearer)
        instance = self.store.get_instance(instance_id)
        probe_source = "cached"
        if probe_agent and instance.get("kind") == "hermes":
            instance = self._check_hermes_live(instance_id)
            probe_source = "pending" if instance.get("_probe_pending") else "live"
        readiness = self._readiness_snapshot(instance, key_present=(
            self.vault.has(instance_id) if instance["kind"] == "hermes" else
            self.builtin_vault.has(instance_id) if instance["kind"] == "builtin_video" else False))
        if instance.get("kind") == "dsh":
            features = {"run_submission": instance_id in self.dsh_providers,
                        "run_status": True, "task_bundle": True, "artifacts": True,
                        "selection_image_bundle": True, "note_context_bundle": False,
                        "dsh_auto_dispatch": connection.get("dsh_auto_dispatch") is True and
                            getattr(self.dsh_providers.get(instance_id), "auto_dispatch", False) is True,
                        "delivery_contract_v1": True, "run_stop": False,
                        "run_approval_response": False}
            readiness.update(status="ready" if instance_id in self.dsh_providers else "unavailable",
                             source="cached")
            return {"object": "padnote.agent.capabilities", "protocol_version": 1,
                    "bridge_id": self.store.bridge_id, "instance_id": instance_id,
                    "kind": "dsh", "name": instance["name"], "features": features,
                    "readiness": readiness, "readiness_probe_supported": False}
        if instance["kind"] == "builtin_video":
            operations = self._builtin_video_operations_available(instance_id, instance)
            features = dict(instance.get("features") or {})
            features.update({
                "run_submission": False, "run_stop": False,
                # These authenticated read routes are local projections owned
                # by the paired device. They do not require a provider key,
                # Node worker, or a healthy operation scheduler.
                "run_approval_response": False, "run_status": True,
                "task_bundle": operations, "artifacts": True,
                "video_revision": False, "video_operations": operations,
                "video_production": operations, "video_task_submission": operations,
                "note_context_bundle": False,
                "delivery_contract_v1": False,
            })
            self.store.authenticate(instance_id, bearer)
            readiness["source"] = "cached"
            return {"object": "padnote.agent.capabilities", "protocol_version": 1,
                    "bridge_id": self.store.bridge_id, "instance_id": instance_id,
                    "kind": "builtin_video", "name": instance["name"], "features": features,
                    "readiness": readiness, "readiness_probe_supported": False}
        available = bool(instance.get("executable")) and not instance.get("retired_at") \
            and (self.vault.has(instance_id) if instance["kind"] == "hermes"
                 else self.builtin_vault.has(instance_id))
        features = dict(instance.get("features") or {})
        if not available:
            for key in ("run_submission", "run_stop", "run_approval_response"):
                features[key] = False
        # Status and artifacts are local projections and remain readable without provider health.
        if instance["kind"] == "hermes":
            features["run_status"] = True
        features["task_bundle"] = available
        features["note_context_bundle"] = bool(
            available and instance["kind"] == "hermes"
            and features.get("task_bundle") is True
            and features.get("run_submission") is True)
        features["artifacts"] = True
        features["delivery_contract_v1"] = bool(
            instance["kind"] == "hermes" and features.get("run_submission") is True)
        # Video revision protocol remains disabled.
        features["video_revision"] = False
        scheduler = self._video_scheduler
        features["video_operations"] = bool(
            self.video_worker is not None and self._video_scheduler_healthy
            and scheduler is not None and not scheduler.halted
            and self._accepting_video_operations and not self._closed)
        self.store.authenticate(instance_id, bearer)
        if probe_source == "pending":
            readiness.update(agent_status="checking", fresh=False, age_seconds=None)
        readiness["source"] = probe_source
        return {
                    "object": "padnote.agent.capabilities",
                    "protocol_version": 1,
                    "run_control_receipts_version": 1,
                    "bridge_id": self.store.bridge_id,
                    "instance_id": instance_id,
                    "kind": instance["kind"],
                    "name": instance["name"],
                    "features": features,
                    "readiness": readiness,
                    "readiness_probe_supported": instance["kind"] == "hermes",
                }

    def require_control_receipt(self, instance_id: str, bearer: str, version: str | None) -> None:
        self.store.authenticate(instance_id, bearer)
        if version != "1":
            raise ConflictError(
                "Run controls require a newer PadNote tablet version; update PadNote. "
                "This operation was not sent.")

    def _readiness_snapshot(self, instance: dict[str, Any], *, key_present: bool) -> dict[str, Any]:
        checked_at = instance.get("checked_at")
        now = int(self.clock())
        valid_timestamp = isinstance(checked_at, int) and not isinstance(checked_at, bool) \
            and 0 < checked_at <= now
        age = max(0, now - checked_at) if valid_timestamp else None
        fresh = age is not None and age <= 60
        healthy = bool(fresh and instance.get("health") == "ready"
                       and instance.get("executable") and not instance.get("retired_at")
                       and key_present)
        status = "ready" if healthy else (
            "unavailable" if fresh and (instance.get("health") != "ready"
                or not instance.get("executable") or instance.get("retired_at") or not key_present)
            else "unknown")
        known_health = {"ready", "authentication_failed", "api_not_enabled", "not_running",
                        "unresponsive", "wrong_service", "error", "needs_configuration", "credential_missing",
                        "unsupported"}
        reason = instance.get("health") if instance.get("health") in known_health else None
        return {"bridge_reachable": True, "agent_status": status, "reason": reason,
                "checked_at": checked_at if valid_timestamp else None,
                "age_seconds": age, "fresh": fresh}

    def _builtin_video_operations_available(self, instance_id: str,
                                            instance: dict[str, Any] | None = None) -> bool:
        if instance is None:
            instance = self.store.get_instance(instance_id)
        if instance.get("kind") != "builtin_video" or instance.get("retired_at") \
                or not instance.get("executable"):
            return False
        try:
            if not self.builtin_vault.has(instance_id):
                return False
        except SecureStoreError:
            return False
        scheduler = self._video_scheduler
        return bool(self.video_worker is not None and self._video_scheduler_healthy
                    and scheduler is not None and not scheduler.halted
                    and self._accepting_video_operations and not self._closed)

    def submit_video_operation(self, instance_id: str, bearer: str, task_id: str,
                               idempotency_key: str, payload: dict[str, Any]) -> tuple[int, dict[str, Any]]:
        task_id = validate_identifier(task_id, "task_id")
        client_operation_id = validate_identifier(idempotency_key, "Idempotency-Key")
        if not isinstance(payload, dict) or not isinstance(payload.get("action"), str) \
                or not isinstance(payload.get("parameters"), dict):
            raise ValidationError("Video operation payload is invalid")
        action = payload.get("action")
        # Only a revision carries plaintext feedback, out-of-band from the
        # parameter projection the payload digest commits to. Any other action
        # carrying feedback would let unbound bytes ride past the digest, so it
        # is refused the same way the Skill refuses a feedback digest on a
        # non-revise binding.
        feedback = None
        if action == "revise":
            if set(payload) != {"action", "parameters", "feedback"}:
                raise ValidationError("Video operation payload is invalid")
            feedback = payload["feedback"]
            # Refuse blank, zero-width-only, oversized or unencodable feedback
            # before anything is reserved: a reservation consumes one of the
            # task's bounded operation slots and a retry needs a new key.
            try:
                if len(_bounded_feedback_bytes(feedback)) > _MAX_REVISE_FEEDBACK_BYTES:
                    raise ValidationError("Revision feedback is invalid")
            except VideoWorkerError as error:
                raise ValidationError("Revision feedback is invalid") from error
        elif set(payload) != {"action", "parameters"}:
            raise ValidationError("Video operation payload is invalid")
        try:
            parameters = normalize_parameters(action, payload.get("parameters"))
        except ValueError as error:
            raise ValidationError(str(error)) from error
        if feedback is not None:
            digest = hashlib.sha256(feedback.encode("utf-8")).hexdigest()
            if digest != parameters["feedback_sha256"]:
                raise ValidationError("Revision feedback does not match its digest")
        scheduler = self._video_scheduler
        connection = self.store.authenticate(instance_id, bearer)
        run = self.store.owned_run(connection, task_id)
        existing = self.store.video_operation_by_client_key(
            connection, task_id, client_operation_id)
        if existing is not None:
            if existing.get("action") != action \
                    or existing.get("payload_digest") != payload_digest(action, parameters):
                raise ConflictError("Video operation key was already used with different content")
            if existing.get("source_snapshot_digest") != run.get("source_snapshot_digest") \
                    or existing.get("video_binding") != run.get("video_binding"):
                raise ConflictError("Video operation key is bound to a different source snapshot")
            return 202, self._public_video_operation(existing, task_id)
        if action == "revise":
            # Authenticate ownership, then refuse before reserving a ledger row.
            raise ConflictError("Video revision is not available")
        instance = self.store.get_instance(instance_id)
        if instance.get("kind") == "builtin_video" \
                and not self._builtin_video_operations_available(instance_id, instance):
            raise ConflictError("Video operation worker is unavailable")
        if action == "produce":
            if instance.get("kind") != "builtin_video":
                raise ConflictError("Video production is available only on the built-in video workflow")
            # China-region TTS is the only production path that has been
            # validated end-to-end. Reject before reserving an operation or
            # dispatching any paid provider request.
            if instance.get("provider_region") != "china":
                raise ConflictError("Video production is currently available only in the China region")
            if self.video_worker is None:
                raise ConflictError("Built-in video engine is unavailable")
            try:
                current = self.video_worker.inspect(
                    task_id, run["video_binding"]["worker_task_id"])
            except VideoWorkerError as error:
                raise ConflictError("Approved video state could not be verified") from error
            approval = current.get("approval")
            if current.get("status") != "approved" or current.get("phase") != "approval_pending" \
                    or current.get("revision") != parameters["revision"] \
                    or current.get("review_sha256") != parameters["review_sha256"] \
                    or current.get("lesson_ir_sha256") != parameters["lesson_ir_sha256"] \
                    or current.get("event_cursor") != parameters["event_cursor"] \
                    or not isinstance(approval, dict) or "consumed_at" in approval \
                    or approval.get("revision") != parameters["revision"] \
                    or approval.get("review_sha256") != parameters["review_sha256"] \
                    or approval.get("lesson_ir_sha256") != parameters["lesson_ir_sha256"]:
                raise ConflictError("Video production does not match the current unused approval")
        if self.video_worker is None or scheduler is None or not self._video_scheduler_healthy \
                or scheduler.halted:
            raise ConflictError("Video operation worker is unavailable")
        task_root, binding = self._video_review_source(run)
        try:
            verify_request_binding(task_root, binding)
        except (ValidationError, ConflictError) as error:
            raise ConflictError("Video task request binding is unavailable") from error
        # This brief admission lock makes close atomic with reserve while never
        # blocking close or unrelated operations on worker/task execution locks.
        with self._video_lifecycle_lock:
            if not self._accepting_video_operations or self._closed:
                raise ConflictError("Video operations are shutting down")
            if scheduler is not self._video_scheduler or scheduler.halted \
                    or not self._video_scheduler_healthy:
                raise ConflictError("Video operation worker is unavailable")
            record, _created = self.store.reserve_video_operation(
                connection, task_id, client_operation_id, action, parameters,
                expected_source_snapshot_digest=run["source_snapshot_digest"],
                expected_video_binding=binding)
            if record.get("source_snapshot_digest") != run["source_snapshot_digest"] \
                    or record.get("video_binding") != binding:
                raise ConflictError("Video operation key is bound to a different source snapshot")
            if action == "revise" and record.get("status") == "queued":
                # The digest binding was checked before the reserve; the bytes
                # ride to the staging call under the same admission lock. Only a
                # still-queued record will be claimed and pop them, so a retry of
                # a running or settled revision must not park plaintext here.
                self._video_revise_feedback[record["operation_id"]] = feedback
            scheduler.wake()
        return 202, self._public_video_operation(record, task_id)

    def get_video_operation(self, instance_id: str, bearer: str, task_id: str,
                            operation_id: str) -> dict[str, Any]:
        task_id = validate_identifier(task_id, "task_id")
        operation_id = validate_identifier(operation_id, "operation_id")
        connection = self.store.authenticate(instance_id, bearer)
        record = self.store.owned_video_operation(connection, task_id, operation_id)
        return self._public_video_operation(record, task_id)

    def cancel_video_operation(self, instance_id: str, bearer: str, task_id: str,
                               operation_id: str) -> dict[str, Any]:
        task_id = validate_identifier(task_id, "task_id")
        operation_id = validate_identifier(operation_id, "operation_id")
        connection = self.store.authenticate(instance_id, bearer)
        record = self.store.cancel_queued_video_operation(connection, task_id, operation_id)
        # A cancelled queued revision can never reach its staging call, so its
        # plaintext would otherwise linger until close.
        with self._video_lifecycle_lock:
            self._video_revise_feedback.pop(operation_id, None)
        return self._public_video_operation(record, task_id)

    def cancel_running_video_operation(self, instance_id: str, bearer: str, task_id: str,
                                       operation_id: str) -> dict[str, Any]:
        """Persist a stop request, then ask the Skill to verify and stop its exact lease."""
        task_id = validate_identifier(task_id, "task_id")
        operation_id = validate_identifier(operation_id, "operation_id")
        with self._video_lifecycle_condition:
            if not self._accepting_video_operations or self._closed:
                raise ConflictError("Video cancellation is shutting down")
            if operation_id in self._video_cancel_operations or self._active_video_cancellations >= 1:
                raise ConflictError("A video cancellation control call is already active")
            self._video_cancel_operations.add(operation_id)
            self._active_video_cancellations += 1
        try:
            cancel_attempt_snapshot = None
            if self.video_worker is None:
                raise ConflictError("Video cancellation worker is unavailable")
            connection = self.store.authenticate(instance_id, bearer)
            existing = self.store.owned_video_operation(connection, task_id, operation_id)
            if existing.get("status") in {"cancelled", "succeeded", "failed"} \
                    and existing.get("cancel_request") is not None:
                return self._public_video_cancel_request(existing, task_id)
            operation, _created = self.store.request_running_video_cancel(
                connection, task_id, operation_id)
            if operation.get("status") in {"cancelled", "succeeded", "failed"}:
                return self._public_video_cancel_request(operation, task_id)
            # Re-read authorization and immutable source identity without taking
            # the worker's long execution locks. Skill independently rechecks
            # request/input identity before signaling its isolated process group.
            snapshot = self.store.snapshot()
            current_connection = snapshot.get("connections", {}).get(connection["connection_id"])
            current_instance = snapshot.get("instances", {}).get(instance_id)
            current_run = snapshot.get("runs", {}).get(task_id)
            if not isinstance(current_connection, dict) or current_connection.get("revoked_at") is not None \
                    or current_connection.get("device_id") != connection.get("device_id"):
                raise AuthorizationError("Device connection is invalid or revoked")
            if not isinstance(current_instance, dict) or current_instance.get("retired_at") is not None:
                raise ConflictError("Video task instance is unavailable")
            if not isinstance(current_run, dict) \
                    or current_run.get("owner_connection_id") != connection["connection_id"] \
                    or current_run.get("instance_id") != instance_id \
                    or current_run.get("source_snapshot_digest") != operation.get("source_snapshot_digest") \
                    or current_run.get("video_binding") != operation.get("video_binding"):
                raise ConflictError("Video operation source binding changed")
            task_root, binding = self._video_review_source(current_run)
            verify_request_binding(task_root, binding)
            # Last credential check directly before the bounded fixed-argv call.
            connection = self.store.authenticate(instance_id, bearer)
            current = self.store.owned_video_operation(connection, task_id, operation_id)
            if current.get("attempt_id") != operation.get("attempt_id") \
                    or current.get("cancel_request") != operation.get("cancel_request") \
                    or current.get("status") not in {"running", "unknown"}:
                return self._public_video_cancel_request(current, task_id)
            # Bind the receipt CAS to exactly the record passed to the Skill.
            cancel_attempt_snapshot = current
            if current_instance.get("kind") == "builtin_video":
                parameters = current.get("parameters", {})
                cancel_operation = {
                    "action": current["action"],
                    "operation_id": current["operation_id"],
                    "attempt_id": current["attempt_id"],
                    "payload_digest": current["payload_digest"],
                    "source_snapshot_digest": current["source_snapshot_digest"],
                }
                if current["action"] == "produce":
                    cancel_operation.update({
                        "review_sha256": parameters["review_sha256"],
                        "lesson_ir_sha256": parameters["lesson_ir_sha256"],
                        "allow_cloud_tts": True,
                    })
                cancel_request = {
                    "schema_version": 1, "action": "cancel",
                    "task_root": str(task_root),
                    "task_id": binding["worker_task_id"],
                    "request_sha256": binding["request_sha256"],
                    "revision": parameters["revision"],
                    "event_cursor": parameters["event_cursor"],
                    "operation": cancel_operation,
                }
                receipt = self.video_worker.run_builtin(
                    cancel_request, operation_id=current["operation_id"],
                    attempt_id=current["attempt_id"], timeout_seconds=120)
                if not _valid_cancel_result(receipt, current):
                    receipt = {"status": "unconfirmed", "reason": "invalid_receipt"}
                if receipt.get("status") == "unconfirmed" and receipt.get("reason") == "cancel_pending":
                    # The CLI has durably recorded this exact cancellation before
                    # Python terminates the matching platform-owned process tree.
                    if self.video_worker.terminate_builtin(
                            current["operation_id"], current["attempt_id"]):
                        receipt = self.video_worker.run_builtin(
                            cancel_request, operation_id=current["operation_id"],
                            attempt_id=current["attempt_id"], timeout_seconds=120)
                    else:
                        receipt = {"status": "unconfirmed", "reason": "worker_identity_unavailable"}
            else:
                receipt = self.video_worker.cancel_running_storyboard(
                    task_id, current["video_binding"]["worker_task_id"],
                    current["video_binding"]["request_sha256"], current)
            if receipt.get("status") == "verified_cancelled":
                try:
                    connection = self.store.authenticate(instance_id, bearer)
                    completed = self.store.finish_cancelled_video_operation(
                        connection, cancel_attempt_snapshot)
                    return self._public_video_cancel_request(
                        completed, task_id, control_inflight=False)
                except (ConflictError, AuthorizationError):
                    # A concurrently committed success or revoked credential wins;
                    # re-read only while still authorized and never guess a cancel.
                    connection = self.store.authenticate(instance_id, bearer)
                    try:
                        current = self.store.mark_video_cancel_unconfirmed(
                            connection, cancel_attempt_snapshot)
                    except (ConflictError, AuthorizationError):
                        current = self.store.owned_video_operation(connection, task_id, operation_id)
                    return self._public_video_cancel_request(current, task_id, control_inflight=False)
            try:
                connection = self.store.authenticate(instance_id, bearer)
                latest = self.store.mark_video_cancel_unconfirmed(
                    connection, cancel_attempt_snapshot)
            except (ConflictError, AuthorizationError):
                connection = self.store.authenticate(instance_id, bearer)
                latest = self.store.owned_video_operation(connection, task_id, operation_id)
                return self._public_video_cancel_request(latest, task_id, control_inflight=False)
            return self._public_video_cancel_request(latest, task_id, control_inflight=False)
        except VideoWorkerError:
            # A timeout or malformed worker reply provides no proof. Keep the
            # durable request and allow an explicit later receipt check.
            if not isinstance(cancel_attempt_snapshot, dict):
                raise
            connection = self.store.authenticate(instance_id, bearer)
            latest = self.store.mark_video_cancel_unconfirmed(
                connection, cancel_attempt_snapshot)
            return self._public_video_cancel_request(latest, task_id, control_inflight=False)
        finally:
            with self._video_lifecycle_condition:
                self._video_cancel_operations.discard(operation_id)
                self._active_video_cancellations -= 1
                self._video_lifecycle_condition.notify_all()

    def get_video_cancel_request(self, instance_id: str, bearer: str, task_id: str,
                                 operation_id: str) -> dict[str, Any]:
        connection = self.store.authenticate(instance_id, bearer)
        operation = self.store.owned_video_operation(connection, task_id, operation_id)
        if operation.get("cancel_request") is None:
            raise ConflictError("No running video cancellation has been requested")
        return self._public_video_cancel_request(operation, task_id)

    def _public_video_cancel_request(self, record: dict[str, Any], task_id: str, *,
                                     control_inflight: bool | None = None) -> dict[str, Any]:
        request = record.get("cancel_request")
        if not isinstance(request, dict):
            raise ConflictError("No running video cancellation has been requested")
        status = {
            "running": "requested", "unknown": "unconfirmed", "cancelled": "verified_cancelled",
            "succeeded": "too_late", "failed": "too_late",
        }.get(record.get("status"))
        if record.get("status") == "running":
            if control_inflight is None:
                with self._video_lifecycle_condition:
                    control_inflight = record["operation_id"] in self._video_cancel_operations
            status = "requested" if control_inflight else "unconfirmed"
        if status is None:
            raise ConflictError("Video cancellation status is unavailable")
        return {
            "object": "padnote.video.cancel_request", "protocol_version": 1,
            "operation_id": record["operation_id"], "task_id": task_id,
            "status": status, "requested_at": request["requested_at"],
            "updated_at": record["updated_at"],
        }

    @staticmethod
    def _public_video_operation(record: dict[str, Any], task_id: str) -> dict[str, Any]:
        result = copy.deepcopy(record.get("result"))
        if isinstance(result, dict):
            result["task_id"] = task_id
            if record.get("action") == "produce" and record.get("status") == "succeeded":
                parameters = record.get("parameters")
                binding = record.get("video_binding")
                attempt_id = record.get("attempt_id")
                if not isinstance(parameters, dict) or not isinstance(binding, dict) \
                        or not isinstance(attempt_id, str) \
                        or type(result.get("event_cursor")) is not int:
                    raise VideoWorkerError(
                        "worker_result_invalid", "Verified video receipt is unavailable", unknown=True)
                result["receipt"] = {
                    "operation_id": record["operation_id"],
                    "attempt_id": attempt_id,
                    "action": "produce",
                    "payload_digest": record["payload_digest"],
                    "source_snapshot_digest": record["source_snapshot_digest"],
                    "request_sha256": binding["request_sha256"],
                    "input_event_cursor": parameters["event_cursor"],
                    "result_event_cursor": result["event_cursor"],
                    "revision": parameters["revision"],
                    "review_sha256": parameters["review_sha256"],
                    "lesson_ir_sha256": parameters["lesson_ir_sha256"],
                    "allow_cloud_tts": True,
                }
        return {
            "object": "padnote.video.operation",
            "protocol_version": 1,
            "operation_id": record["operation_id"],
            "task_id": task_id,
            "client_operation_id": record["client_operation_id"],
            "action": record["action"],
            "status": record["status"],
            "created_at": record["created_at"],
            "updated_at": record["updated_at"],
            "result": result,
            "error": record.get("error"),
        }

    def _execute_video_operation(self, operation: dict[str, Any]) -> dict[str, Any]:
        worker = self.video_worker
        if worker is None:
            raise VideoWorkerError("worker_failed", "Video worker is unavailable")
        connection_id = operation.get("owner_connection_id")
        instance_id = operation.get("instance_id")
        task_id = operation.get("task_id")
        with self._operation_lock("connection:" + str(connection_id)):
            with self._operation_lock("instance:" + str(instance_id)):
                with self._operation_lock("task:" + str(task_id)):
                    snapshot = self.store.snapshot()
                    connections = snapshot.get("connections", {})
                    instances = snapshot.get("instances", {})
                    runs = snapshot.get("runs", {})
                    connection = connections.get(connection_id)
                    instance = instances.get(instance_id)
                    run = runs.get(task_id)
                    if not isinstance(connection, dict) or connection.get("revoked_at") is not None \
                            or connection.get("instance_id") != instance_id:
                        raise VideoWorkerError("authorization_revoked", "Video operation authorization is unavailable")
                    if not isinstance(instance, dict) or instance.get("retired_at") is not None:
                        raise VideoWorkerError("instance_retired", "Video task instance is unavailable")
                    if not isinstance(run, dict) or run.get("owner_connection_id") != connection_id \
                            or run.get("instance_id") != instance_id:
                        raise VideoWorkerError("run_unavailable", "Video task is unavailable")
                    if run.get("source_snapshot_digest") != operation.get("source_snapshot_digest"):
                        raise VideoWorkerError("source_changed", "Video task source changed")
                    if run.get("video_binding") != operation.get("video_binding"):
                        raise VideoWorkerError("binding_changed", "Video task binding changed")
                    try:
                        task_root, binding = self._video_review_source(run)
                    except ConflictError as error:
                        raise VideoWorkerError("source_changed", "Video task source changed") from error
                    try:
                        verify_request_binding(task_root, binding)
                    except (ValidationError, ConflictError) as error:
                        raise VideoWorkerError("binding_changed", "Video task request binding changed") from error
                    # Recheck immediately before the external action. A revocation
                    # after this point may race an already-started worker call.
                    latest = self.store.snapshot().get("connections", {}).get(connection_id)
                    if not isinstance(latest, dict) or latest.get("revoked_at") is not None:
                        raise VideoWorkerError("authorization_revoked", "Video operation authorization is unavailable")
                    action = operation.get("action")
                    parameters = operation.get("parameters")
                    if instance.get("kind") == "builtin_video":
                        if action == "revise":
                            raise VideoWorkerError(
                                "worker_failed", "Video revision is not available", unknown=False)
                        if action == "approve":
                            return worker.approve_bound(
                                task_id, binding["worker_task_id"], binding["request_sha256"],
                                parameters["revision"], parameters["event_cursor"],
                                parameters["review_sha256"], parameters["lesson_ir_sha256"],
                                operation_id=operation["operation_id"],
                                attempt_id=operation["attempt_id"],
                                payload_digest=operation["payload_digest"],
                                source_snapshot_sha256=operation["source_snapshot_digest"])
                        if action == "initialize":
                            return worker.initialize_exact(
                                task_id, binding["worker_task_id"], binding["request_sha256"],
                                operation_id=operation["operation_id"],
                                attempt_id=operation["attempt_id"],
                                payload_digest=operation["payload_digest"],
                                source_snapshot_sha256=operation["source_snapshot_digest"])
                        if action not in {"storyboard", "produce"}:
                            raise VideoWorkerError("worker_failed", "Unsupported built-in video action")
                        if action == "produce" and instance.get("provider_region") != "china":
                            raise VideoWorkerError(
                                "configuration_invalid",
                                "Video production is currently available only in the China region",
                                unknown=False)
                        provider_key = self.builtin_vault.get(instance_id)
                        if not provider_key:
                            raise VideoWorkerError(
                                "worker_failed", "Built-in video provider key is unavailable")
                        request = {
                            "schema_version": 1,
                            "action": action,
                            "task_root": str(task_root),
                            "task_id": binding["worker_task_id"],
                            "request_sha256": binding["request_sha256"],
                            "revision": parameters["revision"],
                            "event_cursor": parameters["event_cursor"],
                            "operation": {
                                "action": action,
                                "operation_id": operation["operation_id"],
                                "attempt_id": operation["attempt_id"],
                                "payload_digest": operation["payload_digest"],
                                "source_snapshot_digest": operation["source_snapshot_digest"],
                                **({
                                    "review_sha256": parameters["review_sha256"],
                                    "lesson_ir_sha256": parameters["lesson_ir_sha256"],
                                    "allow_cloud_tts": True,
                                } if action == "produce" else {}),
                            },
                            "provider": {
                                "base_url": instance["base_url"],
                                "model": instance.get("provider_model", "qwen-plus"),
                                "region": instance.get("provider_region", "international"),
                                "response_mode": instance.get("response_mode", "json_object"),
                                "tts_model": instance.get("tts_model", "qwen3-tts-instruct-flash"),
                                "tts_voice": instance.get("tts_voice", "Maia"),
                            },
                            "credential": {"api_key": provider_key},
                        }
                        timeout = 120 if action == "storyboard" else 1800
                        try:
                            result = worker.run_builtin(
                                request, operation_id=operation["operation_id"],
                                attempt_id=operation["attempt_id"], timeout_seconds=timeout)
                        except VideoWorkerError:
                            raise
                        except BaseException as error:
                            raise VideoWorkerError(
                                "worker_unknown", "Built-in video operation could not be confirmed",
                                unknown=True) from error
                        if not isinstance(result, dict):
                            raise VideoWorkerError(
                                "worker_result_invalid", "Built-in video result is invalid", unknown=True)
                        if result.get("ok") is not True:
                            uncertain = result.get("external_effect_possible") is True
                            code = "worker_unknown" if uncertain else "worker_failed"
                            raise VideoWorkerError(
                                code, "Built-in video operation failed", unknown=uncertain)
                        receipt_inspection = self._validate_builtin_receipt(
                            result, operation, binding, parameters)
                        # Read the persisted state back through the existing bounded
                        # inspector; the CLI summary alone never advances client state.
                        persisted = worker.inspect(task_id, binding["worker_task_id"])
                        if receipt_inspection is not None and persisted != receipt_inspection:
                            raise VideoWorkerError(
                                "worker_result_invalid", "Built-in video inspection changed", unknown=True)
                        return persisted
                    if action == "initialize":
                        return worker.initialize_exact(
                            task_id, binding["worker_task_id"], binding["request_sha256"],
                            operation_id=operation["operation_id"],
                            attempt_id=operation["attempt_id"],
                            payload_digest=operation["payload_digest"],
                            source_snapshot_sha256=operation["source_snapshot_digest"])
                    if action == "storyboard":
                        # Historical queued storyboard records have no cursor.
                        # They remain readable but are never guessed/replayed.
                        if not isinstance(parameters, dict) or "event_cursor" not in parameters:
                            raise VideoWorkerError("worker_failed", "Legacy storyboard operation lacks a cursor")
                        return worker.build_storyboard_exact(
                            task_id, binding["worker_task_id"], binding["request_sha256"],
                            parameters["revision"], parameters["event_cursor"],
                            operation_id=operation["operation_id"],
                            attempt_id=operation["attempt_id"],
                            payload_digest=operation["payload_digest"],
                            source_snapshot_sha256=operation["source_snapshot_digest"])
                    if action == "approve":
                        return worker.approve_bound(
                            task_id, binding["worker_task_id"], binding["request_sha256"],
                            parameters["revision"], parameters["event_cursor"],
                            parameters["review_sha256"], parameters["lesson_ir_sha256"],
                            operation_id=operation["operation_id"],
                            attempt_id=operation["attempt_id"],
                            payload_digest=operation["payload_digest"],
                            source_snapshot_sha256=operation["source_snapshot_digest"])
                    if action == "revise":
                        if not isinstance(parameters, dict) or set(parameters) != {
                                "revision", "event_cursor", "review_sha256",
                                "lesson_ir_sha256", "feedback_sha256"}:
                            raise VideoWorkerError("worker_failed",
                                                   "Revision parameters are unavailable")
                        with self._video_lifecycle_lock:
                            feedback = self._video_revise_feedback.pop(
                                operation["operation_id"], None)
                        if not isinstance(feedback, str):
                            # The bytes never survived to this claim (a restart
                            # after reserve, or a store-level claim cancel).
                            # Staging takes no lease and mutates only its own
                            # staging directory, so a failure here is a definite
                            # outcome the caller can retry, never an unknown one.
                            raise VideoWorkerError("worker_failed",
                                                   "Revision feedback is unavailable")
                        return worker.stage_revision(
                            task_id, binding["worker_task_id"], binding["request_sha256"],
                            parameters["revision"], parameters["event_cursor"],
                            parameters["review_sha256"], parameters["lesson_ir_sha256"],
                            feedback, parameters["feedback_sha256"],
                            operation_id=operation["operation_id"],
                            attempt_id=operation["attempt_id"],
                            payload_digest=operation["payload_digest"],
                            source_snapshot_sha256=operation["source_snapshot_digest"])
                    raise VideoWorkerError("worker_failed", "Unsupported queued video action")

    def _video_operation_finished(self, operation: dict[str, Any], record: dict[str, Any],
                                  *, artifact_proof: dict[str, Any] | None = None) -> None:
        instance = self.store.get_instance(operation["instance_id"])
        if instance.get("kind") != "builtin_video":
            return
        task_id = operation["task_id"]
        action = operation["action"]
        status = record.get("status")
        state_by_action = {
            "initialize": "initialized",
            "storyboard": "awaiting_storyboard_review",
            "approve": "approved",
            "produce": "completed",
        }
        updates: dict[str, Any] = {}
        if status == "succeeded":
            updates["video_workflow_state"] = state_by_action.get(action, "running")
            updates["video_workflow_error"] = None
            if action == "produce":
                current_run = self.store.snapshot().get("runs", {}).get(task_id, {})
                # Once the validated descriptors are pinned to this run, later
                # status reads never trust the mutable output directory again.
                if current_run.get("status") == "completed" and current_run.get("artifacts"):
                    return
                try:
                    if artifact_proof is None:
                        worker = self.video_worker
                        if worker is None:
                            raise VideoWorkerError("worker_failed", "Video artifact proof is unavailable")
                        binding = operation.get("video_binding")
                        if not isinstance(binding, dict):
                            raise VideoWorkerError("worker_result_invalid", "Video artifact proof is invalid",
                                                   unknown=True)
                        artifact_proof = worker.reconcile_exact(
                            task_id, binding["worker_task_id"], binding["request_sha256"], operation)
                    if not isinstance(artifact_proof, dict) \
                            or artifact_proof.get("outcome") != "verified_completed" \
                            or artifact_proof.get("result") != record.get("result"):
                        raise VideoWorkerError("worker_result_invalid", "Video artifact proof is invalid",
                                               unknown=True)
                    artifacts = public_artifacts(collect_artifacts(
                        self.store.tasks_dir / task_id, task_id,
                        video_manifest=artifact_proof.get("artifacts"),
                        worker_task_id=operation.get("video_binding", {}).get("worker_task_id"),
                        result_manifest_sha256=artifact_proof.get("result_manifest_sha256")))
                except (ValidationError, VideoWorkerError, KeyError, TypeError):
                    updates["status"] = "failed"
                    updates["video_workflow_state"] = "failed"
                    updates["video_workflow_error"] = "The completed video artifacts could not be verified."
                    updates["error"] = updates["video_workflow_error"]
                    updates["artifacts"] = []
                else:
                    updates["status"] = "completed"
                    updates["output"] = "视频配音与渲染已完成。"
                    updates["artifacts"] = artifacts
                    updates["error"] = None
        elif status == "unknown":
            updates["video_workflow_state"] = "outcome_unknown"
            updates["video_workflow_error"] = "Operation outcome could not be confirmed; inspect before retrying."
        elif status == "cancelled":
            updates.update(status="cancelled", video_workflow_state="cancelled",
                           video_workflow_error=None)
        elif status == "failed":
            updates.update(status="failed", video_workflow_state="failed",
                           video_workflow_error="The video operation failed.",
                           error="The video operation failed.")
        if updates:
            self.store.update_run(task_id, **updates)

    @staticmethod
    def _validate_builtin_receipt(result: dict[str, Any], operation: dict[str, Any],
                                  binding: dict[str, Any], parameters: dict[str, Any]
                                  ) -> dict[str, Any] | None:
        expected = {
            "operation_id", "attempt_id", "action", "payload_digest",
            "source_snapshot_digest", "request_sha256", "input_event_cursor",
            "result_event_cursor", "revision", "review_sha256", "lesson_ir_sha256",
        }
        produce = operation.get("action") == "produce"
        allowed_result = ({"ok", "inspection", "receipt", "artifacts"} if produce else {
            "ok", "task_id", "status", "phase", "event_cursor", "revision",
            "review_sha256", "lesson_ir_sha256", "receipt",
        })
        if set(result) != allowed_result:
            raise VideoWorkerError("worker_result_invalid", "Built-in video receipt is invalid", unknown=True)
        receipt = result.get("receipt")
        if result.get("ok") is not True or not isinstance(receipt, dict) \
                or set(receipt) - (expected | {"allow_cloud_tts"}) \
                or set(receipt) != expected | ({"allow_cloud_tts"} if operation.get("action") == "produce" else set()):
            raise VideoWorkerError("worker_result_invalid", "Built-in video receipt is invalid", unknown=True)
        inspection = result.get("inspection") if produce else result
        expected_task_id = binding.get("worker_task_id")
        if produce:
            if not isinstance(inspection, dict):
                raise VideoWorkerError("worker_result_invalid", "Built-in video inspection is invalid", unknown=True)
            try:
                _validate_inspection(inspection, expected_task_id)
            except Exception as error:
                raise VideoWorkerError("worker_result_invalid", "Built-in video inspection is invalid",
                                       unknown=True) from error
        if receipt.get("operation_id") != operation.get("operation_id") \
                or receipt.get("attempt_id") != operation.get("attempt_id") \
                or receipt.get("action") != operation.get("action") \
                or receipt.get("payload_digest") != operation.get("payload_digest") \
                or receipt.get("source_snapshot_digest") != operation.get("source_snapshot_digest") \
                or receipt.get("request_sha256") != binding.get("request_sha256") \
                or (inspection.get("task_id") if isinstance(inspection, dict)
                    else result.get("task_id")) != expected_task_id:
            raise VideoWorkerError("worker_result_invalid", "Built-in video receipt binding is invalid", unknown=True)
        input_cursor = parameters.get("event_cursor")
        if input_cursor is not None and receipt.get("input_event_cursor") != input_cursor:
            raise VideoWorkerError("worker_result_invalid", "Built-in video receipt cursor is invalid", unknown=True)
        if operation.get("action") == "storyboard":
            if receipt.get("revision") != parameters.get("revision") \
                    or any(not isinstance(receipt.get(name), str)
                           or not re.fullmatch(r"[a-f0-9]{64}", receipt[name])
                           for name in ("review_sha256", "lesson_ir_sha256")) \
                    or result.get("status") != "awaiting_storyboard_review" \
                    or result.get("phase") != "awaiting_approval" \
                    or result.get("revision") != receipt.get("revision") \
                    or result.get("review_sha256") != receipt.get("review_sha256") \
                    or result.get("lesson_ir_sha256") != receipt.get("lesson_ir_sha256"):
                raise VideoWorkerError("worker_result_invalid", "Built-in video receipt review binding is invalid", unknown=True)
        elif operation.get("action") == "produce":
            for name in ("revision", "review_sha256", "lesson_ir_sha256"):
                if receipt.get(name) != parameters.get(name):
                    raise VideoWorkerError("worker_result_invalid", "Built-in video receipt review binding is invalid", unknown=True)
            if inspection.get("status") != "completed" or inspection.get("phase") != "completed":
                raise VideoWorkerError("worker_result_invalid", "Built-in video production is incomplete", unknown=True)
            if type(inspection.get("event_cursor")) is not int \
                    or inspection["event_cursor"] != receipt.get("result_event_cursor"):
                raise VideoWorkerError("worker_result_invalid", "Video production cursor is invalid", unknown=True)
            if inspection.get("revision") != receipt.get("revision") \
                    or inspection.get("review_sha256") != receipt.get("review_sha256") \
                    or inspection.get("lesson_ir_sha256") != receipt.get("lesson_ir_sha256"):
                raise VideoWorkerError("worker_result_invalid", "Video production inspection is invalid", unknown=True)
            approval = inspection.get("approval")
            if not isinstance(approval, dict) or "consumed_at" not in approval \
                    or approval.get("revision") != receipt.get("revision") \
                    or approval.get("review_sha256") != receipt.get("review_sha256") \
                    or approval.get("lesson_ir_sha256") != receipt.get("lesson_ir_sha256"):
                raise VideoWorkerError("worker_result_invalid", "Video production approval is invalid", unknown=True)
            artifacts = result.get("artifacts")
            if not isinstance(artifacts, list) or not artifacts or any(
                    not isinstance(item, dict)
                    or set(item) != {"id", "role", "path", "media_type", "size_bytes", "sha256"}
                    or not isinstance(item.get("path"), str)
                    or type(item.get("size_bytes")) is not int or item["size_bytes"] < 0
                    or not isinstance(item.get("sha256"), str)
                    or not re.fullmatch(r"[a-f0-9]{64}", item["sha256"])
                    for item in artifacts):
                raise VideoWorkerError("worker_result_invalid", "Video production artifacts are invalid", unknown=True)
            if len(artifacts) > 16:
                raise VideoWorkerError("worker_result_invalid", "Video production artifacts are invalid", unknown=True)
            artifact_ids = [item.get("id") for item in artifacts]
            artifact_paths = [item.get("path") for item in artifacts]
            if any(not isinstance(item.get("id"), str) or not item["id"]
                   or not isinstance(item.get("role"), str) or not item["role"]
                   or not isinstance(item.get("media_type"), str) or not item["media_type"]
                   or item["size_bytes"] > 2**40
                   or not item["path"] or item["path"].startswith(("/", "\\"))
                   or ".." in Path(item["path"]).parts
                   or "\\" in item["path"]
                   for item in artifacts) \
                    or len(set(artifact_ids)) != len(artifact_ids) \
                    or len(set(artifact_paths)) != len(artifact_paths):
                raise VideoWorkerError("worker_result_invalid", "Video production artifacts are invalid", unknown=True)
        if operation.get("action") == "produce" and receipt.get("allow_cloud_tts") is not True:
            raise VideoWorkerError("worker_result_invalid", "Video production consent is invalid", unknown=True)
        cursor = receipt.get("result_event_cursor")
        if type(cursor) is not int or cursor < 1 or cursor > 2**53 - 1 \
                or (inspection.get("event_cursor") if isinstance(inspection, dict)
                    else result.get("event_cursor")) != cursor:
            raise VideoWorkerError("worker_result_invalid", "Built-in video receipt cursor is invalid", unknown=True)
        return inspection if produce else None

    def reconcile_video_operation(self, instance_id: str, bearer: str, task_id: str,
                                  operation_id: str) -> dict[str, Any]:
        """Explicitly verify a durable unknown operation without replaying it."""
        task_id = validate_identifier(task_id, "task_id")
        operation_id = validate_identifier(operation_id, "operation_id")
        with self._video_lifecycle_condition:
            if not self._accepting_video_operations or self._closed:
                raise ConflictError("Video operation reconciliation is shutting down")
            self._active_video_reconciliations += 1
        try:
            initial = self.store.authenticate(instance_id, bearer)
            worker = self.video_worker
            with self._operation_lock("connection:" + initial["connection_id"]):
                with self._operation_lock("instance:" + instance_id):
                    with self._operation_lock("task:" + task_id):
                        connection = self.store.authenticate(instance_id, bearer)
                        if connection.get("connection_id") != initial.get("connection_id"):
                            raise AuthorizationError("Device credential identity changed")
                        expected = self.store.owned_video_operation(connection, task_id, operation_id)
                        if expected.get("status") in {"succeeded", "cancelled"}:
                            if expected.get("action") == "produce" and expected.get("status") == "succeeded":
                                self._video_operation_finished(expected, expected)
                                expected = self.store.owned_video_operation(connection, task_id, operation_id)
                            return self._public_video_operation(expected, task_id)
                        if expected.get("status") != "unknown":
                            raise ConflictError("Only unknown video operations can be reconciled")
                        if worker is None:
                            raise ConflictError("Video operation worker is unavailable")

                        snapshot = self.store.snapshot()
                        current_run = snapshot.get("runs", {}).get(task_id)
                        current_connection = snapshot.get("connections", {}).get(connection["connection_id"])
                        current_instance = snapshot.get("instances", {}).get(instance_id)
                        if not isinstance(current_connection, dict) or current_connection.get("revoked_at") is not None:
                            raise AuthorizationError("Device connection is invalid or revoked")
                        if not isinstance(current_instance, dict) or current_instance.get("retired_at") is not None:
                            raise ConflictError("Video task instance is unavailable")
                        if not isinstance(current_run, dict) \
                                or current_run.get("owner_connection_id") != connection["connection_id"] \
                                or current_run.get("instance_id") != instance_id:
                            raise ConflictError("Video task is unavailable")
                        if current_run.get("source_snapshot_digest") != expected.get("source_snapshot_digest") \
                                or current_run.get("video_binding") != expected.get("video_binding"):
                            raise ConflictError("Video operation source binding changed")
                        task_root, binding = self._video_review_source(current_run)
                        try:
                            verify_request_binding(task_root, binding)
                        except (ValidationError, ConflictError) as error:
                            raise ConflictError("Video task request binding is unavailable") from error
                        # Recheck authorization immediately before the read-only Skill call.
                        self.store.authenticate(instance_id, bearer)
                        try:
                            receipt = worker.reconcile_exact(
                                task_id, binding["worker_task_id"], binding["request_sha256"], expected)
                        except VideoWorkerError:
                            # A failed or malformed read-only check is not evidence
                            # of completion; preserve and return the durable unknown.
                            current_connection = self.store.authenticate(instance_id, bearer)
                            unchanged = self.store.owned_video_operation(
                                current_connection, task_id, operation_id)
                            return self._public_video_operation(unchanged, task_id)
                        if receipt.get("outcome") == "verified_cancelled":
                            if expected.get("action") not in {"storyboard", "produce"} \
                                    or expected.get("cancel_request") is None:
                                raise ConflictError("No persisted video stop request matches this receipt")
                            cancelled = self.store.finish_cancelled_video_operation(
                                connection, expected)
                            if cancelled.get("action") == "produce":
                                self._video_operation_finished(cancelled, cancelled)
                            return self._public_video_operation(cancelled, task_id)
                        if receipt.get("outcome") == "verified_completed":
                            # The CLI's receipt is trusted only after its complete
                            # envelope and result projection pass the adapter validators.
                            latest_connection = self.store.authenticate(instance_id, bearer)
                            latest_run = self.store.owned_run(latest_connection, task_id)
                            latest_root, latest_binding = self._video_review_source(latest_run)
                            verify_request_binding(latest_root, latest_binding)
                            if latest_run.get("source_snapshot_digest") != expected["source_snapshot_digest"] \
                                    or latest_binding != expected["video_binding"]:
                                raise ConflictError("Video operation source binding changed")
                            reconciled = self.store.reconcile_unknown_video_operation(
                                latest_connection, expected, receipt["result"])
                            if reconciled.get("action") == "produce":
                                self._video_operation_finished(
                                    reconciled, reconciled, artifact_proof=receipt)
                            return self._public_video_operation(reconciled, task_id)
                        # No evidence is an ordinary unsuccessful check. The
                        # durable unknown operation and its idempotency key remain.
                        latest = self.store.owned_video_operation(
                            connection, task_id, operation_id)
                        return self._public_video_operation(latest, task_id)
        finally:
            with self._video_lifecycle_condition:
                self._active_video_reconciliations -= 1
                self._video_lifecycle_condition.notify_all()

    def get_video_diagnostics(self, instance_id: str, bearer: str) -> dict[str, Any]:
        # Authentication is intentionally complete before configuration lookup
        # or any child process can start. Keep the existing connection ->
        # instance lock order so revocation cannot race a queued probe.
        with self._authorized_connection(instance_id, bearer):
            with self._operation_lock("instance:" + instance_id):
                if self.video_worker is None:
                    return not_configured_runtime_diagnostics()
                return self.video_worker.runtime_diagnostics()

    def _submit_dsh_run(self, instance_id: str, bearer: str, clean: dict[str, Any]) -> tuple[int, dict[str, Any]]:
        from .bundles import prepare_task_directory, task_bundle_type
        with self._authorized_connection(instance_id, bearer) as connection:
            provider = self._get_dsh_provider(instance_id)
            bundle = clean.get("bundle_base64")
            bundle_type = task_bundle_type(bundle, clean.get("bundle_sha256", "")) if bundle is not None else None
            if bundle_type is not None and bundle_type != "note.selection.v1":
                raise ValidationError("DSH accepts only a selection image bundle")
            if bundle_type == "note.selection.v1" and clean.get("required_capability") != "selection_image_bundle":
                raise ValidationError("note.selection.v1 requires selection_image_bundle capability")
            if (bundle_type == "note.selection.v1") != (clean.get("required_capability") == "selection_image_bundle"):
                raise ValidationError("selection_image_bundle requires a note.selection.v1 bundle")
            expected_outputs = clean.get("expected_outputs", [])
            if len(expected_outputs) > 1 or any(value != "image" for value in expected_outputs):
                raise ValidationError("DSH supports text and one PNG image output")
            digest = task_payload_digest(clean)
            existing = self.store.dsh_task(connection["connection_id"], clean["client_task_id"])
            if existing:
                if existing.get("digest") != digest:
                    raise ConflictError("Idempotency key was already used with different content")
                result = self._dsh_call(instance_id, "status", connection["connection_id"],
                                        existing["upstream_task_id"])
                self._validate_dsh_result(existing, result)
                return 202, self._dsh_public_run(existing, result)
            selection_path = None
            selection_source = None
            selection_scope = None
            source_title = clean["title"]
            if bundle is not None:
                temp_id = str(uuid.uuid5(uuid.NAMESPACE_URL, connection["connection_id"] + ":" + clean["client_task_id"]))
                task_dir = prepare_task_directory(self.store.tasks_dir, temp_id, clean, bundle,
                                                   clean.get("bundle_sha256"))
                scope = hashlib.sha256((provider.instance_id + "\0" + connection["connection_id"]
                                        + "\0" + clean["client_task_id"]).encode("utf-8")).hexdigest()
                workspace = Path(provider.workspace)
                if not workspace.is_absolute() or workspace.is_symlink() or not workspace.is_dir():
                    raise ValidationError("DSH workspace path is unsafe")
                selection_scope = scope
                selection_source = task_dir / "input" / "selection.png"
                selection_path = workspace.resolve(strict=True) / ".padnote-tasks" / scope / "selection.png"
                try:
                    request = json.loads((task_dir / "request.json").read_text(encoding="utf-8"))
                    source_title = request["source"]["title"]
                except (OSError, UnicodeDecodeError, json.JSONDecodeError, KeyError, TypeError) as error:
                    raise ValidationError("Selection bundle source title is unavailable") from error
            prompt = clean["input"]
            material_parts: list[str] = []
            if selection_path is not None:
                material_parts.append(f"Selected image path (only user-selected crop): {selection_path}")
            display_title = _truncate_utf16(clean["title"], 200)
            if display_title != clean["title"]:
                material_parts.insert(0, f"Source note title: {source_title}")
            # Use both upstream text fields for longer prompts. The provider
            # concatenates input followed by material in the draft, preserving
            # all text without truncation while respecting each JS-length cap.
            prompt, prompt_remainder = _split_utf16(prompt, 12000)
            if prompt_remainder:
                material_parts.insert(0, prompt_remainder)
            material = "\n\n".join(material_parts)
            if _utf16_units(material) > 64000:
                raise ValidationError(
                    "DSH 的完整请求超过 12,000 + 64,000 个 UTF-16 单元上限；请缩短问题后重试，内容未被截断。")
            if selection_source is not None and selection_scope is not None:
                staged_path = self._stage_dsh_selection(provider.workspace, selection_scope, selection_source)
                if staged_path != selection_path:
                    raise ConflictError("DSH task image path changed during staging")
            upstream_body = {"client_task_id": clean["client_task_id"], "source": clean["source"],
                             "title": display_title, "input": prompt, "material": material,
                             "expected_outputs": clean.get("expected_outputs", [])}
            try:
                upstream = provider.submit(connection["connection_id"], upstream_body)
            except (ConnectionError, TimeoutError, OSError) as first_error:
                if isinstance(first_error, DshProviderError):
                    raise
                provider = self._get_dsh_provider(instance_id, refresh=True)
                upstream = provider.submit(connection["connection_id"], upstream_body)
            record = {"task_id": upstream["task_id"], "upstream_task_id": upstream["task_id"],
                      "instance_id": instance_id, "digest": digest, "source": clean["source"],
                      "client_task_id": clean["client_task_id"], "title": clean["title"],
                      "dsh_dispatch_mode": "auto" if connection.get("dsh_auto_dispatch") is True and
                          getattr(provider, "auto_dispatch", False) is True else "draft"}
            saved = self.store.put_dsh_task(connection["connection_id"], clean["client_task_id"], record)
            self._validate_dsh_result(saved, upstream)
            return 202, self._dsh_public_run(saved, upstream)

    def _get_dsh_provider(self, instance_id: str, *, refresh: bool = False) -> DshProvider:
        provider = self.dsh_providers.get(instance_id)
        if refresh or provider is None:
            self.refresh_discovery()
            provider = self.dsh_providers.get(instance_id)
        if provider is None:
            raise ConflictError("The DSH workspace is no longer available")
        return provider

    def _dsh_call(self, instance_id: str, method: str, connection_id: str, task_id: str,
                  artifact: dict[str, Any] | None = None):
        provider = self._get_dsh_provider(instance_id)
        try:
            if method == "status":
                return provider.status(connection_id, task_id)
            return provider.image(connection_id, task_id, artifact or {})
        except (ConnectionError, TimeoutError, OSError) as error:
            if isinstance(error, DshProviderError):
                raise
            provider = self._get_dsh_provider(instance_id, refresh=True)
            if method == "status":
                return provider.status(connection_id, task_id)
            return provider.image(connection_id, task_id, artifact or {})

    @staticmethod
    def _validate_dsh_result(record: dict[str, Any], result: dict[str, Any]) -> None:
        valid_statuses = {"queued", "running", "completed", "failed", "canceled"}
        if not isinstance(result, dict) or result.get("task_id") != record.get("upstream_task_id") \
                or result.get("client_task_id") != record.get("client_task_id") \
                or result.get("source") != record.get("source") \
                or result.get("status") not in valid_statuses \
                or not isinstance(result.get("output", ""), str) \
                or len(result.get("output", "")) > 512 * 1024:
            raise ConflictError("DSH returned an invalid task result")
        error = result.get("error")
        if error is not None and (not isinstance(error, str) or len(error) > 2000):
            raise ConflictError("DSH returned an invalid task result")
        artifacts = result.get("artifacts")
        if not isinstance(artifacts, list) or len(artifacts) > 1:
            raise ConflictError("DSH returned an invalid task result")
        for artifact in artifacts:
            if not isinstance(artifact, dict) or artifact.get("id") != "image" \
                    or artifact.get("media_type") != "image/png" \
                    or artifact.get("name") != "result.png" \
                    or type(artifact.get("size_bytes")) is not int \
                    or not 45 <= artifact["size_bytes"] <= 12 * 1024 * 1024 \
                    or not isinstance(artifact.get("sha256"), str) \
                    or not re.fullmatch(r"[a-f0-9]{64}", artifact["sha256"]):
                raise ConflictError("DSH returned an invalid task result")
        delivery = result.get("delivery")
        if not isinstance(delivery, dict) or delivery.get("status") not in {
                "pending", "delivered", "missing", "not_requested"} \
                or not isinstance(delivery.get("expected"), list) \
                or not isinstance(delivery.get("missing"), list) \
                or type(delivery.get("artifact_count")) is not int:
            raise ConflictError("DSH returned an invalid task result")

    @staticmethod
    def _stage_dsh_selection(workspace: str, client_task_id: str, source: Path) -> Path:
        root = Path(workspace)
        if not root.is_absolute() or root.is_symlink() or not root.is_dir():
            raise ValidationError("DSH workspace path is unsafe")
        root = root.resolve(strict=True)
        parent = root / ".padnote-tasks"
        if parent.exists() and (parent.is_symlink() or not parent.is_dir() or parent.resolve() != parent):
            raise ConflictError("DSH task directory is unsafe")
        parent.mkdir(mode=0o700, exist_ok=True)
        folder = parent / client_task_id
        if folder.exists() and (folder.is_symlink() or not folder.is_dir() or folder.resolve() != folder):
            raise ConflictError("DSH task directory is unsafe")
        folder.mkdir(mode=0o700, exist_ok=True)
        target = folder / "selection.png"
        data = source.read_bytes()
        if target.exists():
            if target.is_symlink() or not target.is_file() or target.read_bytes() != data:
                raise ConflictError("DSH task image path already contains different data")
            return target
        temp = folder / (".selection-" + secrets.token_hex(12) + ".tmp")
        descriptor = os.open(temp, os.O_WRONLY | os.O_CREAT | os.O_EXCL | getattr(os, "O_NOFOLLOW", 0), 0o600)
        try:
            with os.fdopen(descriptor, "wb") as output:
                output.write(data)
                output.flush()
                os.fsync(output.fileno())
            try:
                os.link(temp, target)
            except FileExistsError:
                if target.is_symlink() or not target.is_file() or target.read_bytes() != data:
                    raise ConflictError("DSH task image path already contains different data")
        finally:
            try: temp.unlink()
            except OSError: pass
        return target

    @staticmethod
    def _dsh_public_run(record: dict[str, Any], result: dict[str, Any]) -> dict[str, Any]:
        status = result.get("status", "queued")
        status = {"canceled": "cancelled"}.get(status, status)
        return {"task_id": record["task_id"], "instance_id": record["instance_id"],
                "dsh_dispatch_mode": record.get("dsh_dispatch_mode", "draft"),
                "status": status, "output": result.get("output", ""),
                "error": result.get("error"), "artifacts": result.get("artifacts", []),
                "source": result.get("source", record.get("source")),
                "delivery": result.get("delivery", {"status": "pending", "expected": [],
                                                       "missing": [], "artifact_count": 0}),
                "followup_available": False, "followup_reason": "DSH tasks do not support follow-up."}

    def submit_run(self, instance_id: str, bearer: str, idempotency_key: str,
                   payload: dict[str, Any]) -> tuple[int, dict[str, Any]]:
        self.store.authenticate(instance_id, bearer)
        clean = self._validate_run_payload(payload, idempotency_key)
        if self.store.get_instance(instance_id).get("kind") == "dsh":
            return self._submit_dsh_run(instance_id, bearer, clean)
        with self._authorized_connection(instance_id, bearer) as connection:
            if clean.get("bundle_base64") is not None:
                bundle_type = task_bundle_type(clean["bundle_base64"], clean["bundle_sha256"])
                if bundle_type == "note.work.v1" and clean.get("required_capability") != "note_context_bundle":
                    raise ValidationError("note.work.v1 requires note_context_bundle capability")
                if bundle_type == "note.selection.v1" and clean.get("required_capability") != "selection_image_bundle":
                    raise ValidationError("note.selection.v1 requires selection_image_bundle capability")
                if (bundle_type == "note.selection.v1") != (clean.get("required_capability") == "selection_image_bundle"):
                    raise ValidationError("selection_image_bundle is valid only for DSH selection tasks")
                if bundle_type not in {"note.work.v1", "note.selection.v1"} and clean.get("required_capability") is not None:
                    raise ValidationError("required_capability is only valid for note work or selection bundles")
            with self._operation_lock("instance:" + instance_id):
                instance = self.store.get_instance(instance_id)
                if clean.get("required_capability") == "selection_image_bundle":
                    raise ValidationError("selection_image_bundle is available only for DSH")
                if instance["kind"] == "hermes":
                    self._hermes(instance_id)
                    if clean.get("required_capability") == "note_context_bundle":
                        self._require_note_context_capability(instance_id, instance)
                elif instance["kind"] == "builtin_video":
                    if clean.get("required_capability") == "note_context_bundle":
                        raise ValidationError("The selected Agent cannot accept note context bundles")
                    if not self._builtin_video_operations_available(instance_id, instance):
                        raise ConflictError("Built-in video engine is unavailable")
                    if clean.get("parent_task_id") or not clean.get("bundle_base64") \
                            or binding_from_submission(clean) is None:
                        raise ValidationError("The built-in video target accepts only a video task bundle")
                else:
                    raise ValidationError("This provider does not support task submission")
                lock_key = f"submit:{connection['connection_id']}:{instance_id}:{clean['client_task_id']}"
                with self._operation_lock(lock_key):
                    existing = self.store.find_idempotent_run(
                        connection, clean["client_task_id"], clean)
                    if existing and (existing["status"] != "submitting" or existing.get("upstream_run_id")
                                      or existing.get("submission_uncertain") or existing.get("error")):
                        return 202, self._public_run(existing)
                    if clean.get("parent_task_id"):
                        parent = self.store.owned_run(connection, clean["parent_task_id"])
                        root_id = parent.get("conversation_id", parent["task_id"])
                        root_dir = self.store.tasks_dir / root_id / "input"
                        if not parent.get("source_snapshot_digest") or \
                                input_snapshot_digest(root_dir) != parent["source_snapshot_digest"]:
                            if existing:
                                existing = self.store.update_run(
                                    existing["task_id"],
                                    error="The source snapshot changed; the uncertain submission was not resent.")
                                return 202, self._public_run(existing)
                            raise ConflictError("Parent source snapshot is missing or has changed")
                    return self._submit_run_locked(instance_id, connection, clean)

    def _submit_run_locked(self, instance_id: str, connection: dict[str, Any],
                           clean: dict[str, Any]) -> tuple[int, dict[str, Any]]:
        parent_task_id = clean.get("parent_task_id") or None
        run, created = self.store.create_or_get_run(
            connection, clean["client_task_id"], clean, parent_task_id=parent_task_id)
        with self._operation_lock("task:" + run["task_id"]):
            current = self.store.owned_run(connection, run["task_id"])
            return self._continue_submit_locked(instance_id, connection, clean, current, created)

    def _continue_submit_locked(self, instance_id: str, connection: dict[str, Any],
                                clean: dict[str, Any], run: dict[str, Any],
                                created: bool) -> tuple[int, dict[str, Any]]:
        if not created:
            if (run["status"] != "submitting" or run.get("upstream_run_id")
                    or run.get("submission_uncertain") or run.get("error")):
                return 202, self._public_run(run)

        try:
            if run.get("parent_task_id"):
                task_dir = prepare_followup_directory(
                    self.store.tasks_dir, run["task_id"], run.get("conversation_id", run["parent_task_id"]))
            else:
                task_dir = prepare_task_directory(
                    self.store.tasks_dir, run["task_id"], clean,
                    clean.get("bundle_base64"), clean.get("bundle_sha256"))
            if not run.get("source_snapshot_digest"):
                run = self.store.update_run(
                    run["task_id"],
                    source_snapshot_digest=input_snapshot_digest(task_dir / "input"))
            if not run.get("parent_task_id") and clean.get("bundle_base64") \
                    and not run.get("video_binding"):
                binding = binding_from_submission(clean)
                if binding is not None:
                    run = self.store.update_run(run["task_id"], video_binding=binding)
        except ValidationError as error:
            failed = self.store.update_run(run["task_id"], status="failed", error=str(error))
            return 202, self._public_run(failed)

        instance = self.store.get_instance(instance_id)
        if instance["kind"] == "builtin_video":
            if not run.get("video_binding"):
                failed = self.store.update_run(
                    run["task_id"], status="failed",
                    error="The submitted task does not contain a supported video request.")
                return 202, self._public_run(failed)
            # Local video work starts only through the durable initialize operation.
            # This preserves the task/run identity and never submits to Hermes.
            run = self.store.update_run(
                run["task_id"], status="running", error=None,
                output="视频任务已接收，等待本机工作流初始化。")
            return 202, self._public_run(run)

        upstream_key = hashlib.sha256(
            f"{self.store.bridge_id}\n{connection['connection_id']}\n{instance_id}\n{clean['client_task_id']}".encode("utf-8")
        ).hexdigest()
        config_ref = instance.get("config_ref")
        if isinstance(config_ref, str) and config_ref.startswith("wsl://"):
            # WSL paths are projected only by the worker after local locks are released.
            # Never persist a prompt containing a Windows or guest absolute path.
            prompt_payload = {key: value for key, value in clean.items()
                              if key not in {"bundle_base64", "bundle_sha256"}}
            run = self.store.update_run(
                run["task_id"], upstream_payload=None,
                upstream_idempotency_key=upstream_key,
            )
            return self._schedule_upstream_submission(
                instance_id, connection, run, {}, upstream_key,
                wsl_prompt_payload=prompt_payload)
        if created or not run.get("upstream_payload"):
            upstream_input = self._upstream_input(
                clean, task_dir,
                self.store.tasks_dir / run.get("conversation_id", run["task_id"]) / "input")
            upstream_payload = {"input": upstream_input}
            run = self.store.update_run(
                run["task_id"],
                upstream_payload=upstream_payload,
                upstream_idempotency_key=upstream_key,
            )
        else:
            upstream_payload = run["upstream_payload"]
            upstream_key = run["upstream_idempotency_key"]

        if self.async_submission:
            return self._schedule_upstream_submission(
                instance_id, connection, run, upstream_payload, upstream_key)
        return self._perform_upstream_submission(
            instance_id, run, upstream_payload, upstream_key)

    def _schedule_upstream_submission(self, instance_id: str, connection: dict[str, Any],
                                      run: dict[str, Any], upstream_payload: dict[str, Any],
                                      upstream_key: str, *,
                                      wsl_prompt_payload: dict[str, Any] | None = None) -> tuple[int, dict[str, Any]]:
        if not self._submission_slots.acquire(blocking=False):
            failed = self.store.update_run(
                run["task_id"], status="failed", submission_uncertain=False,
                error="Submission queue is full; Hermes was not contacted. Please retry later.")
            return 202, self._public_run(failed)
        with self._submission_condition:
            if not self._accepting_submissions or self._closed:
                self._submission_slots.release()
                failed = self.store.update_run(
                    run["task_id"], status="failed", submission_uncertain=False,
                    error="The assistant is shutting down; Hermes was not contacted.")
                return 202, self._public_run(failed)
            try:
                claimed = self.store.update_run(
                    run["task_id"], submission_uncertain=True, error=None)
            except BaseException:
                self._submission_slots.release()
                raise
            try:
                if wsl_prompt_payload is None:
                    target = self._run_submission_worker
                    args = (instance_id, connection, run["task_id"], upstream_payload, upstream_key)
                else:
                    target = self._run_wsl_submission_worker
                    args = (instance_id, connection, run["task_id"], upstream_key, wsl_prompt_payload)
                worker = threading.Thread(
                    target=target,
                    args=args,
                    name="padnote-submit-" + run["task_id"], daemon=True)
            except Exception:
                self._submission_slots.release()
                failed = self.store.update_run(
                    run["task_id"], status="failed", submission_uncertain=False,
                    error="Submission worker could not start; Hermes was not contacted.")
                return 202, self._public_run(failed)
            self._submission_workers.add(worker)
            try:
                worker.start()
            except Exception:
                self._submission_workers.discard(worker)
                self._submission_slots.release()
                failed = self.store.update_run(
                    run["task_id"], status="failed", submission_uncertain=False,
                    error="Submission worker could not start; Hermes was not contacted.")
                self._submission_condition.notify_all()
                return 202, self._public_run(failed)
            return 202, self._public_run(claimed)

    def _perform_upstream_submission(self, instance_id: str, run: dict[str, Any],
                                     upstream_payload: dict[str, Any],
                                     upstream_key: str,
                                     client: HermesClient | None = None) -> tuple[int, dict[str, Any]]:
        try:
            submission_client = client if client is not None else self._hermes(instance_id)
            response = submission_client.create_run(
                upstream_payload["input"], upstream_key,
                session_id=run.get("input_session_id"),
            )
            upstream_run_id = response.get("id") or response.get("run_id")
            if not isinstance(upstream_run_id, str) or not upstream_run_id.strip():
                raise HermesError("upstream_invalid", "Hermes did not return a run ID", uncertain=True)
            try:
                upstream_run_id = validate_identifier(upstream_run_id, "Hermes run ID", maximum=512)
            except ValidationError as validation_error:
                raise HermesError(
                    "upstream_invalid", "Hermes returned an invalid run ID", uncertain=True,
                ) from validation_error
            # Commit the provider identity before interpreting its status. Some
            # real Hermes versions return a valid run_id with a status this
            # client does not yet recognize; that must remain pollable by ID.
            run = self.store.update_run(
                run["task_id"], upstream_run_id=upstream_run_id, status="running",
                submission_uncertain=False, error=None)
            try:
                normalized = normalize_run(response)
            except HermesError as error:
                error.uncertain = False
                raise
            status = normalized["status"]
            if status == "submitting":
                status = "running"
            artifacts = run.get("artifacts") or []
            if status == "completed":
                artifacts = public_artifacts(collect_artifacts(
                    self.store.tasks_dir / run["task_id"], run["task_id"]))
            fields = {
                "upstream_run_id": upstream_run_id,
                "status": status,
                "output": normalized["output"],
                "error": normalized["error"],
                "approval": normalized["approval"],
                "artifacts": artifacts,
            }
            if normalized.get("session_id"):
                fields["session_id"] = normalized["session_id"]
            run = self.store.update_run(run["task_id"], **fields)
        except HermesError as error:
            if run.get("upstream_run_id"):
                if error.code == "upstream_status_unknown":
                    message = ("已收到 Hermes 运行编号，但该状态暂不受支持；运行编号已保存。"
                               "后续刷新会继续查询同一任务，请检查 Hermes 端状态或更新助手。")
                else:
                    message = "已收到 Hermes 运行编号；后续刷新会继续查询同一任务。"
                run = self.store.update_run(run["task_id"], status="running", error=message)
            elif error.uncertain:
                message = ("已向 Hermes 发送任务，但连接中断，无法确认是否已接收。"
                           "为避免重复执行，助手不会自动重发。请检查 Hermes 电脑端的任务记录，"
                           "并保留当前 PadNote 任务作为人工对账记录；确认情况前不要重新发送或新建相同任务。")
                run = self.store.update_run(
                    run["task_id"], submission_uncertain=True, error=message)
            else:
                run = self.store.update_run(
                    run["task_id"], status="failed", submission_uncertain=False, error=str(error))
        return 202, self._public_run(run)


    def _run_submission_worker(self, instance_id: str, connection: dict[str, Any],
                              task_id: str, upstream_payload: dict[str, Any],
                              upstream_key: str) -> None:
        """Recheck and snapshot routing under auth locks, then submit under task lock only.

        Authorization is admitted at the snapshot boundary. Later revocation cannot recall
        an accepted request; the captured client prevents redirecting it to a replacement.
        """
        try:
            connection_id = connection["connection_id"]
            with ExitStack() as stack:
                with self._operation_lock("connection:" + connection_id):
                    with self._operation_lock("instance:" + instance_id):
                        stack.enter_context(self._operation_lock("task:" + task_id))
                        state = self.store.snapshot()
                        live = state.get("connections", {}).get(connection_id)
                        if (not isinstance(live, dict) or live.get("revoked_at") is not None
                                or live.get("instance_id") != instance_id
                                or live.get("device_id") != connection.get("device_id")):
                            return
                        instance = self.store.get_instance(instance_id)
                        if instance.get("retired_at") is not None:
                            return
                        current = self.store.owned_run(connection, task_id)
                        if (current.get("status") != "submitting" or current.get("error")
                                or current.get("upstream_run_id")):
                            return
                        if self._closed:
                            self.store.update_run(
                                task_id, status="failed", submission_uncertain=False,
                                error="Submission was cancelled before contacting Hermes during shutdown.")
                            return
                        # Bind this admitted task to the exact address/key snapshot validated
                        # above. Do not re-read provider settings during network I/O.
                        client = self._hermes(instance_id)
                self._perform_upstream_submission(
                    instance_id, current, upstream_payload, upstream_key, client=client)
        except Exception:
            try:
                current = self.store.owned_run(connection, task_id)
                if current.get("status") == "submitting" and not current.get("upstream_run_id"):
                    self.store.update_run(
                        task_id, submission_uncertain=True,
                        error="Submission outcome is unknown; automatic resend is disabled.")
            except Exception:
                pass
        finally:
            with self._submission_condition:
                self._submission_workers.discard(threading.current_thread())
                self._submission_condition.notify_all()
            self._submission_slots.release()

    def _mark_wsl_submission_not_sent(self, task_id: str, message: str) -> None:
        """Resolve only an unsubmitted reservation; never overwrite a later task state."""
        with self._operation_lock("task:" + task_id):
            self._update_wsl_submission_not_sent_locked(task_id, message)

    def _update_wsl_submission_not_sent_locked(self, task_id: str, message: str) -> None:
        current = self.store.snapshot().get("runs", {}).get(task_id)
        if isinstance(current, dict) and current.get("status") == "submitting" \
                and not current.get("upstream_run_id"):
            self.store.update_run(task_id, status="failed", submission_uncertain=False, error=message)

    def _run_wsl_submission_worker(self, instance_id: str, connection: dict[str, Any],
                                   task_id: str, upstream_key: str,
                                   prompt_payload: dict[str, Any]) -> None:
        """Project WSL paths without global locks, then reauthorize immediately before POST."""
        not_sent_message = (
            "Hermes未收到请求。所选 WSL 配置或任务文件无法通过访问验证；"
            "请检查连接和文件权限后重新发起任务。"
        )
        post_started = False
        try:
            connection_id = connection["connection_id"]
            with ExitStack() as stack:
                with self._operation_lock("connection:" + connection_id):
                    with self._operation_lock("instance:" + instance_id):
                        stack.enter_context(self._operation_lock("task:" + task_id))
                        state = self.store.snapshot()
                        live = state.get("connections", {}).get(connection_id)
                        instance = self.store.get_instance(instance_id)
                        current = self.store.owned_run(connection, task_id)
                        if (not isinstance(live, dict) or live.get("revoked_at") is not None
                                or live.get("instance_id") != instance_id
                                or live.get("device_id") != connection.get("device_id")
                                or instance.get("retired_at") is not None
                                or current.get("status") != "submitting"
                                or current.get("error") or current.get("upstream_run_id")
                                or self._closed):
                            self._update_wsl_submission_not_sent_locked(task_id, not_sent_message)
                            return
                        captured_instance = dict(instance)
                        captured_run = dict(current)

            # This is the only slow WSL call in the worker, and all Bridge locks are released.
            context = self._wsl_task_context(captured_instance, captured_run)
            projected = self.wsl_hermes.project_task_context(context)
            if not _wsl_projection_matches_context(projected, context):
                raise WslHermesError(
                    "wsl_task_guest_protocol_error", "WSL task verification did not match this run.")
            task_dir = self.store.tasks_dir / task_id
            upstream_payload = {"input": self._wsl_upstream_input(prompt_payload, task_dir, projected)}

            # Reacquire locks in the established connection -> instance -> task order.
            # Retain only the per-task lock across POST; never hold connection/instance locks over I/O.
            with ExitStack() as stack:
                with self._operation_lock("connection:" + connection_id):
                    with self._operation_lock("instance:" + instance_id):
                        stack.enter_context(self._operation_lock("task:" + task_id))
                        state = self.store.snapshot()
                        live = state.get("connections", {}).get(connection_id)
                        instance = self.store.get_instance(instance_id)
                        current = self.store.owned_run(connection, task_id)
                        current_profile = self._wsl_profile_binding(instance)
                        current_input_digest = input_snapshot_digest(
                            self.store.tasks_dir / task_id / "input")
                        current_parent_digest = None
                        if current.get("parent_task_id"):
                            current_parent_digest = input_snapshot_digest(
                                self.store.tasks_dir / current.get("conversation_id", "") / "input")
                        if (not isinstance(live, dict) or live.get("revoked_at") is not None
                                or live.get("instance_id") != instance_id
                                or live.get("device_id") != connection.get("device_id")
                                or instance.get("retired_at") is not None
                                or current.get("status") != "submitting"
                                or current.get("error") or current.get("upstream_run_id")
                                or current.get("submission_uncertain") is not True
                                or current.get("payload_digest") != captured_run.get("payload_digest")
                                or current.get("source_snapshot_digest") != captured_run.get("source_snapshot_digest")
                                or instance.get("config_ref") != captured_instance.get("config_ref")
                                or instance.get("config_fingerprint") != captured_instance.get("config_fingerprint")
                                or instance.get("base_url") != captured_instance.get("base_url")
                                or instance.get("credential_fingerprint") != captured_instance.get("credential_fingerprint")
                                or current_profile["binding"] != context.instance_binding_sha256
                                or current_input_digest != context.input_digest
                                or current_parent_digest != context.parent_digest
                                or self._closed):
                            self._update_wsl_submission_not_sent_locked(task_id, not_sent_message)
                            return
                        if current.get("conversation_id") != captured_run.get("conversation_id"):
                            self._update_wsl_submission_not_sent_locked(task_id, not_sent_message)
                            return
                        stop = current.get("control_actions", {}).get("stop") \
                            if isinstance(current.get("control_actions"), dict) else None
                        if isinstance(stop, dict) and stop.get("state") in {"queued", "sending", "unknown"}:
                            self._update_wsl_submission_not_sent_locked(task_id, not_sent_message)
                            return
                        client = self._hermes(instance_id)
                post_started = True
                self._perform_upstream_submission(
                    instance_id, current, upstream_payload, upstream_key, client=client)
        except (WslHermesError, ValidationError, OSError, ValueError, TypeError):
            if post_started:
                self._mark_wsl_submission_post_unknown(task_id)
            else:
                self._mark_wsl_submission_not_sent(task_id, not_sent_message)
        except Exception:
            if post_started:
                self._mark_wsl_submission_post_unknown(task_id)
            else:
                self._mark_wsl_submission_not_sent(task_id, not_sent_message)
        finally:
            with self._submission_condition:
                self._submission_workers.discard(threading.current_thread())
                self._submission_condition.notify_all()
            self._submission_slots.release()

    def _mark_wsl_submission_post_unknown(self, task_id: str) -> None:
        message = (
            "已向 Hermes 发送任务，但连接中断，无法确认是否已接收。为避免重复执行，助手不会自动重发。"
            "请检查 Hermes 电脑端的任务记录；确认情况前不要重新发送或新建相同任务。"
        )
        with self._operation_lock("task:" + task_id):
            current = self.store.snapshot().get("runs", {}).get(task_id)
            if isinstance(current, dict) and current.get("status") == "submitting" \
                    and not current.get("upstream_run_id"):
                self.store.update_run(task_id, submission_uncertain=True, error=message)

    def get_run(self, instance_id: str, bearer: str, task_id: str) -> dict[str, Any]:
        task_id = validate_identifier(task_id, "task_id")
        connection = self.store.authenticate(instance_id, bearer)
        instance = self.store.get_instance(instance_id)
        if instance.get("kind") == "dsh":
            return self._get_dsh_run(instance_id, bearer, task_id)
        if instance["kind"] == "builtin_video":
            # No model polling or worker lock: the local operation ledger/run
            # projection remains readable while production is in progress.
            return self._public_run(self.store.owned_run(connection, task_id))
        run = self.store.owned_run(connection, task_id)
        controls = run.get("control_actions")
        if isinstance(controls, dict) and any(
                isinstance(action, dict) and action.get("state") in {"queued", "sending"}
                for action in controls.values()):
            return self._public_run(run)
        if self.async_submission:
            if run.get("status") == "submitting" and not run.get("upstream_run_id"):
                # The durable receipt is immediately readable while a worker
                # holds request locks during the bounded Hermes POST.
                return self._public_run(run)
        task_lock = self._operation_lock("task:" + task_id)
        with ExitStack() as stack:
            with self._try_authorized_connection(instance_id, bearer) as connection:
                if connection is None:
                    fresh = self.store.authenticate(instance_id, bearer)
                    return self._public_run(self.store.owned_run(fresh, task_id))
                instance_lock = self._operation_lock("instance:" + instance_id)
                if not instance_lock.acquire(blocking=False):
                    fresh = self.store.authenticate(instance_id, bearer)
                    return self._public_run(self.store.owned_run(fresh, task_id))
                try:
                    if not task_lock.acquire(blocking=False):
                        fresh = self.store.authenticate(instance_id, bearer)
                        return self._public_run(self.store.owned_run(fresh, task_id))
                    stack.callback(task_lock.release)
                    run = self.store.owned_run(connection, task_id)
                    should_poll = bool(run.get("upstream_run_id") and (
                        run["status"] not in TERMINAL_STATUSES or not run.get("session_id")))
                    if not should_poll:
                        return self._public_run(run)
                    try:
                        client = self._hermes(instance_id, allow_unchecked=True, request_timeout=3.0)
                    except ValidationError:
                        if run["status"] in TERMINAL_STATUSES:
                            return self._public_run(run)
                        raise
                finally:
                    instance_lock.release()
            # connection and instance locks are released before the upstream GET.
            return self._get_run_locked(instance_id, connection, task_id, client=client, bearer=bearer)

    def _get_run_locked(self, instance_id: str, connection: dict[str, Any], task_id: str,
                        client: HermesClient | None = None, bearer: str | None = None) -> dict[str, Any]:
        run = self.store.owned_run(connection, task_id)
        if run.get("upstream_run_id") and (run["status"] not in TERMINAL_STATUSES or not run.get("session_id")):
            try:
                response = (client or self._hermes(instance_id, allow_unchecked=True,
                                                   request_timeout=3.0)).get_run(run["upstream_run_id"])
                response_id = response.get("run_id") or response.get("id")
                if response_id != run["upstream_run_id"]:
                    raise HermesError("upstream_invalid", "Hermes returned a different run", status=502)
                normalized = normalize_run(response)
                fields: dict[str, Any] = {}
                if run["status"] not in TERMINAL_STATUSES:
                    fields.update({key: value for key, value in normalized.items() if key != "session_id"})
                    if normalized["status"] == "completed":
                        fields["artifacts"] = public_artifacts(collect_artifacts(
                            self.store.tasks_dir / task_id, task_id))
                if normalized.get("session_id"):
                    fields["session_id"] = normalized["session_id"]
                if fields:
                    run = self.store.update_run(task_id, **fields)
            except (HermesError, ValidationError) as error:
                if isinstance(error, HermesError) and error.code == "upstream_status_unknown":
                    if run["status"] not in TERMINAL_STATUSES:
                        run = self.store.update_run(
                            task_id, error=("Hermes 返回了暂不支持的状态；助手保留原运行编号，"
                                            "后续刷新将继续查询同一任务。"))
                elif run["status"] not in TERMINAL_STATUSES:
                    raise
        if bearer is not None:
            self.store.authenticate(instance_id, bearer)
        return self._public_run(run)

    def _get_dsh_run(self, instance_id: str, bearer: str, task_id: str) -> dict[str, Any]:
        with self._authorized_connection(instance_id, bearer) as connection:
            record = self.store.find_dsh_task(connection["connection_id"], task_id)
            if not record:
                raise KeyError(task_id)
            result = self._dsh_call(instance_id, "status", connection["connection_id"],
                                    record["upstream_task_id"])
            self._validate_dsh_result(record, result)
            return self._dsh_public_run(record, result)

    def get_video_review(self, instance_id: str, bearer: str,
                         task_id: str) -> dict[str, Any]:
        task_id = validate_identifier(task_id, "task_id")
        with self._authorized_connection(instance_id, bearer) as connection:
            with self._operation_lock("instance:" + instance_id):
                with self._operation_lock("task:" + task_id):
                    run = self.store.owned_run(connection, task_id)
                    task_root, binding = self._video_review_source(run)
                    if self.video_worker is None:
                        raise ConflictError("Video review is not configured")
                    try:
                        verify_request_binding(task_root, binding)
                        projection = self.video_worker.review(
                            task_id, binding["worker_task_id"])
                        snapshot = capture_review_snapshot(task_root, binding, projection)
                        result = public_review(task_id, projection)
                    except ValidationError as error:
                        raise ConflictError("Video review is unavailable; refresh the task") from error
                    self.store.update_run(task_id, video_review_snapshot=snapshot)
                    return result

    def get_video_preview(self, instance_id: str, bearer: str, task_id: str,
                          requested_preview_id: str):
        task_id = validate_identifier(task_id, "task_id")
        with self._authorized_connection(instance_id, bearer) as connection:
            with self._operation_lock("instance:" + instance_id):
                with self._operation_lock("task:" + task_id):
                    run = self.store.owned_run(connection, task_id)
                    task_root, binding = self._video_review_source(run)
                    snapshot = run.get("video_review_snapshot")
                    if not isinstance(snapshot, dict):
                        raise ConflictError("Video review is not available; refresh the review")
                    try:
                        verify_request_binding(task_root, binding)
                        return open_preview(task_root, binding, snapshot, requested_preview_id)
                    except ValidationError as error:
                        raise ConflictError("Video preview is unavailable; refresh the review") from error

    def _video_review_source(self, run: dict[str, Any]) -> tuple[Path, dict[str, Any]]:
        binding = run.get("video_binding")
        if not isinstance(binding, dict):
            # Legacy tasks are never retroactively bound from mutable workspace files.
            raise ConflictError("Video task has no verified submission binding")
        if not run.get("source_snapshot_digest"):
            raise ConflictError("Video task has no verified source snapshot")
        task_root = self.store.tasks_dir / run["task_id"]
        try:
            actual = input_snapshot_digest(task_root / "input")
        except ValidationError as error:
            raise ConflictError("Video task source snapshot is unavailable") from error
        if actual != run["source_snapshot_digest"]:
            raise ConflictError("Video task source snapshot has changed")
        return task_root, binding

    def stop_run(self, instance_id: str, bearer: str, task_id: str) -> tuple[int, dict[str, Any]]:
        return self._run_controls.submit(instance_id, bearer, task_id, "stop")

    def approve_run(self, instance_id: str, bearer: str, task_id: str,
                    payload: dict[str, Any]) -> tuple[int, dict[str, Any]]:
        if not isinstance(payload, dict):
            raise ValidationError("request body must be a JSON object")
        return self._run_controls.submit(
            instance_id, bearer, task_id, "approval",
            approval_id=payload.get("approval_id", ""), decision=payload.get("decision", ""))

    def get_artifact(self, instance_id: str, bearer: str, task_id: str,
                     artifact_id: str):
        with self._authorized_connection(instance_id, bearer) as connection:
            instance = self.store.get_instance(instance_id)
            if instance.get("kind") == "dsh":
                record = self.store.find_dsh_task(connection["connection_id"], validate_identifier(task_id, "task_id"))
                if not record:
                    raise FileNotFoundError(task_id)
                artifact_id = validate_identifier(artifact_id, "artifact_id")
                result = self._dsh_call(instance_id, "status", connection["connection_id"],
                                        record["upstream_task_id"])
                self._validate_dsh_result(record, result)
                artifact = next((item for item in result.get("artifacts", []) if item.get("id") == artifact_id), None)
                if not artifact or artifact.get("media_type") != "image/png":
                    raise FileNotFoundError(artifact_id)
                data = self._dsh_call(instance_id, "image", connection["connection_id"],
                                      record["upstream_task_id"], artifact)
                if len(data) != artifact.get("size_bytes") or hashlib.sha256(data).hexdigest() != artifact.get("sha256"):
                    raise ValidationError("DSH artifact integrity check failed")
                return io.BytesIO(data), {"id": artifact_id, "name": "result.png",
                                          "media_type": "image/png", "size_bytes": len(data),
                                          "sha256": hashlib.sha256(data).hexdigest()}
            run = self.store.owned_run(connection, validate_identifier(task_id, "task_id"))
            artifact_id = validate_identifier(artifact_id, "artifact_id")
            recorded = next((value for value in (run.get("artifacts") or [])
                             if value.get("id") == artifact_id), None)
            if instance.get("kind") == "builtin_video":
                if recorded is None:
                    raise FileNotFoundError(artifact_id)
                stream, item = open_pinned_builtin_video_artifact(
                    self.store.tasks_dir / task_id, task_id, recorded)
            else:
                stream, item = open_artifact(self.store.tasks_dir / task_id, task_id, artifact_id)
            if not recorded or any(recorded.get(key) != item.get(key)
                                   for key in ("name", "media_type", "size_bytes", "sha256")):
                stream.close()
                raise ConflictError("Artifact no longer matches the saved task result")
            return stream, item

    @contextmanager
    def _authorized_connection(self, instance_id: str, bearer: str):
        initial = self.store.authenticate(instance_id, bearer)
        with self._operation_lock("connection:" + initial["connection_id"]):
            current = self.store.authenticate(instance_id, bearer)
            if current["connection_id"] != initial["connection_id"]:
                raise AuthorizationError("Device credential identity changed")
            yield current

    @contextmanager
    def _try_authorized_connection(self, instance_id: str, bearer: str):
        initial = self.store.authenticate(instance_id, bearer)
        lock = self._operation_lock("connection:" + initial["connection_id"])
        if not lock.acquire(blocking=False):
            yield None
            return
        try:
            current = self.store.authenticate(instance_id, bearer)
            if current["connection_id"] != initial["connection_id"]:
                raise AuthorizationError("Device credential identity changed")
            yield current
        finally:
            lock.release()

    def _operation_lock(self, key: str) -> threading.Lock:
        with self._operation_locks_guard:
            return self._operation_locks.setdefault(key, threading.Lock())

    def _hermes(self, instance_id: str, *, allow_unchecked: bool = False,
                request_timeout: float | None = None) -> HermesClient:
        instance = self.store.get_instance(instance_id)
        if instance["kind"] != "hermes":
            raise ValidationError("OpenClaw task execution is not implemented")
        if instance.get("retired_at"):
            raise ValidationError("This Agent identity is retired; pair with its replacement")
        if not allow_unchecked and not instance.get("executable"):
            raise ValidationError("Hermes task execution is not currently available")
        if not self.vault.has(instance_id):
            raise ValidationError("Hermes key is not loaded on this computer")
        prefix = self._wsl_api_prefix(instance.get("config_ref"))
        if request_timeout is None:
            return HermesClient(instance["base_url"], self.vault.get(instance_id),
                                submission_timeout=45.0, api_prefix=prefix)
        return HermesClient(instance["base_url"], self.vault.get(instance_id),
                            timeout=request_timeout, submission_timeout=45.0,
                            api_prefix=prefix)

    def _wsl_profile_binding(self, instance: dict[str, Any]) -> dict[str, Any]:
        config_ref = instance.get("config_ref")
        if instance.get("kind") != "hermes" or not isinstance(config_ref, str) \
                or not config_ref.startswith("wsl://"):
            raise ValidationError("Selected Hermes connection is not a WSL profile")
        try:
            parsed = urllib.parse.urlsplit(config_ref)
            path_parts = parsed.path.strip("/").split("/")
            query = urllib.parse.parse_qs(parsed.query, keep_blank_values=True, strict_parsing=True)
            if parsed.scheme != "wsl" or parsed.fragment or parsed.username or parsed.password \
                    or not re.fullmatch(r"[0-9a-f-]{36}", parsed.netloc) \
                    or len(path_parts) != 2 or not re.fullmatch(r"[0-9]+", path_parts[0]) \
                    or not re.fullmatch(r"[a-z0-9][a-z0-9_-]{0,63}", path_parts[1]) \
                    or set(query) != {"home", "mode", "prefix"} \
                    or any(len(values) != 1 for values in query.values()):
                raise ValueError("invalid WSL profile reference")
            distro_id = "{" + str(uuid.UUID(parsed.netloc)) + "}"
            distro_uid = int(path_parts[0], 10)
            profile_id = path_parts[1]
            profile_home = query["home"][0]
            if not profile_home.startswith("/") or "\x00" in profile_home \
                    or query["mode"][0] not in {"default", "shared", "standalone"}:
                raise ValueError("invalid WSL profile reference")
            api_prefix = self._wsl_api_prefix(config_ref)
            key_fingerprint = instance.get("credential_fingerprint")
            if not isinstance(key_fingerprint, str) or not re.fullmatch(r"[0-9a-f]{64}", key_fingerprint):
                raise ValueError("WSL credential identity is unavailable")
            binding = hashlib.sha256(canonical_json({
                "config_ref": config_ref,
                "base_url": instance.get("base_url"),
                "api_prefix": api_prefix,
                "key_fingerprint": key_fingerprint,
            })).hexdigest()
            if binding != instance.get("config_fingerprint"):
                raise ValueError("WSL profile identity changed")
        except (ValueError, TypeError, KeyError) as error:
            raise WslHermesError(
                "wsl_task_context_invalid", "The selected WSL profile identity is invalid; reconnect it before sending.") from error
        return {"distro_id": distro_id, "distro_uid": distro_uid, "profile_id": profile_id,
                "profile_home": profile_home, "binding": binding}

    def _wsl_task_context(self, instance: dict[str, Any], run: dict[str, Any]) -> WslTaskContext:
        profile = self._wsl_profile_binding(instance)
        task_id = run.get("task_id")
        if not isinstance(task_id, str):
            raise ValidationError("Task identity is invalid")
        task_root = self.store.tasks_dir / task_id
        input_root = task_root / "input"
        input_files, input_digest = _wsl_input_files(input_root)
        parent_input_root = None
        parent_files: tuple[WslTaskFile, ...] = ()
        parent_digest = None
        conversation_id = None
        if run.get("parent_task_id"):
            conversation_id = run.get("conversation_id")
            if not isinstance(conversation_id, str) or not conversation_id:
                raise ValidationError("Follow-up conversation identity is invalid")
            parent_input_root = self.store.tasks_dir / conversation_id / "input"
            parent_files, parent_digest = _wsl_input_files(parent_input_root)
            if parent_digest != run.get("source_snapshot_digest"):
                raise ValidationError("The follow-up source snapshot changed before WSL submission")
        elif run.get("source_snapshot_digest") != input_digest:
            raise ValidationError("The task source snapshot changed before WSL submission")
        return WslTaskContext(
            instance_id=instance["instance_id"],
            instance_binding_sha256=profile["binding"],
            distro_id=profile["distro_id"],
            distro_uid=profile["distro_uid"],
            profile_id=profile["profile_id"],
            profile_home=profile["profile_home"],
            task_id=task_id,
            tasks_root=str(self.store.tasks_dir),
            task_root=str(task_root),
            input_files=input_files,
            input_digest=input_digest,
            conversation_id=conversation_id,
            parent_input_root=str(parent_input_root) if parent_input_root is not None else None,
            parent_files=parent_files,
            parent_digest=parent_digest,
        )

    @staticmethod
    def _wsl_upstream_input(payload: dict[str, Any], task_dir: Path,
                            projected: dict[str, Any]) -> str:
        task_root = projected["task_root"]
        input_root = projected["input_root"]
        output_root = projected["output_root"]
        delivery_instruction = BridgeService._delivery_instruction(payload.get("expected_outputs"))
        if payload.get("parent_task_id"):
            parent_root = projected["parent_input_root"]
            return (
                f"Follow-up to PadNote task {payload['parent_task_id']}.\n"
                f"Read the original confirmed snapshot at {parent_root} as a read-only reference.\n\n"
                f"{payload['title']}\n\n{payload['input']}\n\n"
                f"PadNote follow-up workspace: {task_root}\n"
                f"Write only this turn's deliverables under {output_root}/. The reference snapshot belongs to the parent turn. "
                f"{delivery_instruction} "
                "This is a workflow boundary, not an operating-system sandbox."
            )
        if payload.get("required_capability") == "note_context_bundle":
            try:
                request = json.loads((task_dir / "request.json").read_text(encoding="utf-8"))
                brief, source = request["brief"], request["source"]
            except (OSError, UnicodeDecodeError, json.JSONDecodeError, KeyError, TypeError) as error:
                raise ValidationError("note.work.v1 instructions are unavailable") from error
            style = brief.get("style_prompt")
            style_text = f"\nStyle guidance: {style}" if style else ""
            return (
                "This is a generic note-context task selected by the user. Read both immutable source files "
                f"before acting: {input_root}/content.md (authored text and visible AI conversation context) and "
                f"{input_root}/paper.pdf (the complete paper, including handwriting).\n"
                f"User instruction: {brief['instruction']}\nPreset intent: {brief['preset_id']}"
                f"{style_text}\nSource note: {source['title']} "
                f"(id {source['note_id']}, revision {source['note_revision']}).\n"
                "Choose tools and providers according to the user's request and available capabilities; do not "
                "assume a particular model/provider or incur paid usage without user approval. This is not a "
                "built-in video job.\n\n"
                f"PadNote task workspace: {task_root}\n"
                f"Write deliverable files under {output_root}/. {delivery_instruction} This is a workflow boundary, not an "
                "operating-system sandbox."
            )
        return (
            f"{payload['title']}\n\n{payload['input']}\n\n"
            f"PadNote task workspace: {task_root}\n"
            f"Read only the user-confirmed input in this workspace. Write deliverable files under {output_root}/. "
            f"{delivery_instruction} "
            "This is a workflow boundary, not an operating-system sandbox."
        )

    @staticmethod
    def _key_fingerprint(api_key: str) -> str:
        value = api_key.strip()
        if not value or len(value) > 4096 or "\r" in value or "\n" in value:
            raise ValidationError("invalid Hermes key")
        return hashlib.sha256(b"padnote-hermes-key-v1\x00" + value.encode("utf-8")).hexdigest()

    def _require_note_context_capability(self, instance_id: str, instance: dict[str, Any]) -> None:
        features = instance.get("features") if isinstance(instance.get("features"), dict) else {}
        if instance.get("kind") != "hermes" or instance.get("retired_at") \
                or instance.get("executable") is not True or not self.vault.has(instance_id) \
                or features.get("note_context_bundle") is not True \
                or features.get("task_bundle") is not True \
                or features.get("run_submission") is not True:
            raise ConflictError("The selected Agent no longer accepts note context bundles")

    @staticmethod
    def _validate_run_payload(payload: dict[str, Any], idempotency_key: str) -> dict[str, Any]:
        if not isinstance(payload, dict):
            raise ValidationError("request body must be a JSON object")
        client_task_id = validate_identifier(payload.get("client_task_id"), "client_task_id")
        if validate_identifier(idempotency_key, "Idempotency-Key") != client_task_id:
            raise ValidationError("Idempotency-Key must equal client_task_id")
        allowed_fields = {"client_task_id", "title", "input", "source", "bundle_base64",
                          "bundle_sha256", "parent_task_id", "required_capability",
                          "expected_outputs"}
        if set(payload) - allowed_fields:
            raise ValidationError("request contains unsupported fields")
        parent_task_id = None
        if "parent_task_id" in payload:
            parent_task_id = validate_identifier(payload.get("parent_task_id"), "parent_task_id")
            if "bundle_base64" in payload or "bundle_sha256" in payload:
                raise ValidationError("follow-up requests cannot include a task bundle")
        title = validate_text(payload.get("title"), "title", 256)
        input_value = payload.get("input")
        if not isinstance(input_value, str) or len(input_value.encode("utf-8")) > 128 * 1024:
            raise ValidationError("input must be a string no larger than 128 KiB")
        source = payload.get("source")
        if not isinstance(source, dict):
            raise ValidationError("source must be an object")
        note_id = validate_identifier(source.get("note_id"), "note_id")
        revision = source.get("note_revision")
        if not isinstance(revision, (str, int)) or len(str(revision)) > 120:
            raise ValidationError("invalid note_revision")
        required_capability = payload.get("required_capability")
        if required_capability is not None and required_capability not in {
                "note_context_bundle", "selection_image_bundle"}:
            raise ValidationError("required_capability is unsupported")
        if required_capability is not None and (parent_task_id or "bundle_base64" not in payload):
            raise ValidationError("required_capability is valid only for a bundled root task")
        expected_outputs = payload.get("expected_outputs", [])
        output_kinds = {"file", "image", "pdf", "video", "audio"}
        if not isinstance(expected_outputs, list) or len(expected_outputs) > len(output_kinds) \
                or any(not isinstance(item, str) or item not in output_kinds
                       for item in expected_outputs) \
                or len(set(expected_outputs)) != len(expected_outputs):
            raise ValidationError("expected_outputs must contain unique supported output kinds")
        clean = {
            "client_task_id": client_task_id,
            "title": title,
            "input": input_value,
            "source": {"note_id": note_id, "note_revision": revision},
        }
        if parent_task_id:
            clean["parent_task_id"] = parent_task_id
        if required_capability is not None:
            clean["required_capability"] = required_capability
        # Omit the empty value so legacy idempotency digests for ordinary
        # requests remain compatible with pre-contract request bodies.
        if expected_outputs:
            clean["expected_outputs"] = sorted(expected_outputs)
        if "bundle_base64" in payload or "bundle_sha256" in payload:
            clean["bundle_base64"] = payload.get("bundle_base64")
            clean["bundle_sha256"] = validate_text(payload.get("bundle_sha256"), "bundle_sha256", 64)
        return clean

    @staticmethod
    def _upstream_input(payload: dict[str, Any], task_dir: Path,
                        source_snapshot: Path | None = None) -> str:
        output_root = str((task_dir / "output").resolve())
        delivery_instruction = BridgeService._delivery_instruction(payload.get("expected_outputs"))
        if payload.get("parent_task_id"):
            if source_snapshot is None:
                raise ValidationError("follow-up source snapshot is unavailable")
            return (
                f"Follow-up to PadNote task {payload['parent_task_id']}.\n"
                f"Read the original confirmed snapshot at {source_snapshot} as read-only reference.\n\n"
                f"{payload['title']}\n\n{payload['input']}\n\n"
                f"PadNote follow-up workspace: {task_dir}\n"
                f"Write only this turn's deliverables under {output_root}/. The reference snapshot belongs to the parent turn. "
                f"{delivery_instruction} "
                "This path instruction is a workflow boundary, not an operating-system sandbox."
            )
        if payload.get("required_capability") == "note_context_bundle":
            try:
                request = json.loads((task_dir / "request.json").read_text(encoding="utf-8"))
                brief, source = request["brief"], request["source"]
            except (OSError, UnicodeDecodeError, json.JSONDecodeError, KeyError, TypeError) as error:
                raise ValidationError("note.work.v1 instructions are unavailable") from error
            style = brief.get("style_prompt")
            style_text = f"\nStyle guidance: {style}" if style else ""
            return (
                "This is a generic note-context task selected by the user. Read both immutable source files "
                "before acting: input/content.md (authored text and visible AI conversation context) and "
                "input/paper.pdf (the complete paper, including handwriting).\n"
                f"User instruction: {brief['instruction']}\nPreset intent: {brief['preset_id']}"
                f"{style_text}\nSource note: {source['title']} "
                f"(id {source['note_id']}, revision {source['note_revision']}).\n"
                "Choose tools and providers according to the user's request and available capabilities; do not "
                "assume a particular model/provider or incur paid usage without user approval. This is not a "
                "built-in video job.\n\n"
                f"PadNote task workspace: {task_dir}\n"
                f"Write deliverable files under {output_root}/. {delivery_instruction} This path instruction is a workflow boundary, not an "
                "operating-system sandbox."
            )
        return (
            f"{payload['title']}\n\n{payload['input']}\n\n"
            f"PadNote task workspace: {task_dir}\n"
            f"Read only the user-confirmed input in this workspace. Write deliverable files under {output_root}/. "
            f"{delivery_instruction} "
            "This path instruction is a workflow boundary, not an operating-system sandbox."
        )

    @staticmethod
    def _delivery_instruction(expected_outputs: Any) -> str:
        if not isinstance(expected_outputs, list) or not expected_outputs:
            return ""
        formats = {
            "file": "any file type supported by the PadNote assistant",
            "image": "PNG or JPEG image",
            "pdf": "PDF document",
            "video": "video file",
            "audio": "WAV, MP3, M4A, OGG, or FLAC audio file",
        }
        requested = ", ".join(formats[item] for item in expected_outputs if item in formats)
        return (
            f"The user requested: {requested}. Save actual deliverable files in the absolute output directory above. "
            "Before you finish, verify each requested file exists, is readable, and has the requested format. "
            "The workspace path is a workflow boundary, not an operating-system sandbox."
        )

    def _public_run(self, run: dict[str, Any]) -> dict[str, Any]:
        source = run.get("source")
        source_valid = isinstance(source, dict) and isinstance(source.get("note_id"), str) \
            and isinstance(source.get("note_revision"), (str, int))
        available = run.get("status") == "completed" and bool(run.get("session_id")) \
            and bool(run.get("source_snapshot_digest")) and source_valid \
            and not run.get("next_task_id")
        reason = "" if available else (
            "This turn is still running or has not completed." if run.get("status") != "completed"
            else "Hermes did not confirm a reusable session for this turn." if not run.get("session_id")
            else "This turn has no verified source snapshot."
            if not run.get("source_snapshot_digest") or not source_valid
            else "A follow-up turn already exists for this turn.")
        value = {
            "task_id": run["task_id"],
            "instance_id": run["instance_id"],
            "status": run["status"],
            "artifacts": run.get("artifacts") or [],
            "conversation_id": run.get("conversation_id", run["task_id"]),
            "parent_task_id": run.get("parent_task_id", ""),
            "followup_available": available,
            "followup_reason": reason,
            "delivery": self._delivery_projection(run),
        }
        for key in ("output", "error", "approval", "video_workflow_state", "video_workflow_error"):
            if run.get(key) is not None:
                value[key] = run[key]
        controls = getattr(self, "_run_controls", None)
        return controls.project(run, value) if controls is not None else value

    @staticmethod
    def _delivery_projection(run: dict[str, Any]) -> dict[str, Any]:
        allowed = {"file", "image", "pdf", "video", "audio"}
        expected = run.get("expected_outputs")
        if not isinstance(expected, list) or any(
                not isinstance(item, str) or item not in allowed for item in expected) \
                or len(set(expected)) != len(expected):
            expected = []
        artifacts = run.get("artifacts")
        if not isinstance(artifacts, list):
            artifacts = []
        verified_descriptors = [
            item for item in artifacts
            if isinstance(item, dict)
            and isinstance(item.get("id"), str) and bool(item["id"])
            and isinstance(item.get("name"), str) and bool(item["name"])
            and isinstance(item.get("media_type"), str) and bool(item["media_type"])
            and type(item.get("size_bytes")) is int and item["size_bytes"] > 0
            and isinstance(item.get("sha256"), str)
            and re.fullmatch(r"[0-9a-f]{64}", item["sha256"]) is not None
        ]
        missing: list[str] = []
        if not expected:
            status = "not_requested"
        elif run.get("status") != "completed":
            status = "pending"
        else:
            media_types = {
                item["media_type"] for item in verified_descriptors
            }
            has_file = bool(verified_descriptors)
            for kind in expected:
                if kind == "file":
                    found = has_file
                elif kind == "image":
                    found = bool(media_types & {"image/png", "image/jpeg"})
                elif kind == "pdf":
                    found = "application/pdf" in media_types
                else:
                    found = any(media_type.startswith(kind + "/") for media_type in media_types)
                if not found:
                    missing.append(kind)
            status = "delivered" if not missing else "missing"
        return {"status": status, "expected": list(expected), "missing": missing,
                "artifact_count": len(artifacts)}
