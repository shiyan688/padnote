from __future__ import annotations

import unittest
from html.parser import HTMLParser
from types import SimpleNamespace
from unittest.mock import patch

from padnote_assistant.admin_ui import render_admin_page
from padnote_assistant.web import AdminHandler


class Store:
    def __init__(self, instances):
        self.instances = instances

    def list_instances(self):
        return self.instances

    def list_pending_pairs(self):
        return []

    def list_connections(self):
        return []


def instance(iid, name, *, executable=True, health="ready", credential=True):
    return {"instance_id": iid, "name": name, "created_at": 1,
            "kind": "hermes", "base_url": "http://127.0.0.1:8642",
            "health": health, "detail": "Details", "features": {},
            "executable": executable,
            "credential_fingerprint": "fingerprint" if credential else ""}


def service(instances, **overrides):
    values = {
        "store": Store(instances), "lan_identity": SimpleNamespace(sha256="f" * 64),
        "lan_port": 1234, "last_pair_context": None,
        "clock": lambda: 100,
        "discovery_results": [],
    }
    values.update(overrides)
    return SimpleNamespace(**values)


class AdminUiTests(unittest.TestCase):
    def render(self, svc):
        return render_admin_page(svc, "csrf-value", 2345, 3456, "", lambda _: "<svg></svg>")

    def test_pair_target_is_selected_and_matches_pair_card(self):
        first = instance("agent-a", "First Agent")
        second = instance("agent-b", "Second Agent")
        svc = service([first, second],
                      last_pair_context={"payload": {"type": "padnote-pair", "version": 1,
                                                      "url": "https://host", "code": "secret"},
                                        "instance_id": "agent-b", "expires_at": 150})
        with patch("padnote_assistant.lan.lan_addresses", return_value=["192.168.1.10"]):
            page = self.render(svc)
        self.assertIn('<option value="agent-b" selected>Second Agent</option>', page)
        self.assertIn('<h3>Second Agent</h3>', page)
        self.assertIn('data-pair-agent="agent-b"', page)
        self.assertIn('data-pair-instance="agent-b"', page)
        self.assertIn("使用平板上的 PadNote 扫描二维码", page)
        self.assertIn("返回电脑批准申请", page)
        self.assertIn('<details class="pair-technical">', page)
        self.assertNotIn('<details class="pair-technical" open', page)
        self.assertIn('<a class="pairing-shortcut" href="#pairing">查看当前配对码', page)

    def test_active_lan_without_agents_explains_next_step_before_address(self):
        svc = service([])
        with patch("padnote_assistant.lan.lan_addresses", return_value=[]):
            page = self.render(svc)
        self.assertIn("还没有可连接的 Agent", page)
        self.assertIn("先添加 Hermes 并完成连接检测", page)
        self.assertNotIn("找不到电脑的局域网地址", page)

    def test_not_ready_card_has_primary_check_action_and_localized_health(self):
        svc = service([instance("agent-a", "First Agent", executable=False,
                                health="needs_configuration")])
        page = self.render(svc)
        self.assertIn("状态未知 · 需要重新检测", page)
        self.assertIn("完成凭据或本机服务配置后，再运行接口检测。", page)
        self.assertIn('action="/admin/instances/agent-a/check" data-agent-check><input', page)
        self.assertIn("检测 Agent 接口</button>", page)
        self.assertIn("未知 · 需要重新检测", page)
        self.assertIn("平板", page)
        self.assertNotIn("iPad", page)

    def test_dsh_discovery_instructions_and_ready_pairing_target(self):
        page = self.render(service([]))
        self.assertIn("查找已开启的 DSH 会话", page)
        row = dict(instance("dsh-classroom", "数学课"), kind="dsh")
        page = self.render(service([row]))
        self.assertIn("数学课", page)
        self.assertIn('value="dsh-classroom"', page)
        self.assertNotIn("查找已开启的 DSH 会话", page)

    def test_non_hermes_health_label_is_not_reinterpreted_by_hermes_freshness_rules(self):
        row = instance("video-a", "Video adapter", executable=False, health="ready")
        row["kind"] = "builtin_video"
        row["checked_at"] = 99
        page = self.render(service([row]))
        self.assertIn('<span class="badge good">上次检测通过</span>', page)

    def test_missing_hermes_credential_has_a_label_and_direct_next_step(self):
        card = instance("agent-credential", "Old Hermes", executable=False,
                        health="credential_missing", credential=False)
        card["checked_at"] = 99
        with patch("padnote_assistant.admin_ui.hermes_onboarding_status",
                   return_value={"status": "credential_missing"}):
            page = self.render(service([card]))
        self.assertIn("缺少本机 API 凭据", page)
        self.assertIn("在“凭据与维护”中填写本机 Hermes API Key", page)
        self.assertIn('data-open-credentials="agent-credential"', page)

    def test_stale_ready_result_is_not_rendered_as_currently_ready(self):
        stale = instance("agent-stale", "Old Hermes", executable=True, health="ready")
        stale["checked_at"] = 39
        with patch("padnote_assistant.admin_ui.hermes_onboarding_status", return_value={
                "status": "check_expired", "phase": "health",
                "message": "The last Hermes API check was 61 seconds ago and is expired."}):
            page = self.render(service([stale]))
        card = page.split('data-fresh-hermes-ready="false"', 1)[1].split("</article>", 1)[0]
        self.assertIn("上次检测：1 分钟前 · 结果已过期", card)
        self.assertIn("检测结果已过期", page)
        self.assertNotIn("Hermes 已就绪", page)
        self.assertNotIn('class="onboarding-grid onboarding-ready"', page)

    def test_ready_health_without_executable_capability_is_not_shown_as_passed(self):
        incomplete = instance("agent-incomplete", "Old Hermes", executable=False, health="ready")
        incomplete["checked_at"] = 99
        with patch("padnote_assistant.admin_ui.hermes_onboarding_status", return_value={
                "status": "not_executable", "phase": "health"}):
            page = self.render(service([incomplete]))
        card = page.split('data-fresh-hermes-ready="false"', 1)[1].split("</article>", 1)[0]
        self.assertIn("尚未确认可执行", card)
        self.assertIn("最近结果未确认可执行任务", card)
        self.assertNotIn("上次检测通过", card)
        self.assertNotIn('class="onboarding-grid onboarding-ready"', page)

    def test_not_checked_and_profile_failures_have_specific_onboarding_copy(self):
        cases = (
            ("not_checked", "Hermes 配置已找到，尚未检测", "运行接口检测后再继续"),
            ("check_expired", "Hermes 检测结果已过期", "上次检查已超过 60 秒"),
            ("not_executable", "Hermes 尚未确认可执行", "最近结果没有确认任务执行能力"),
            ("needs_configuration", "Hermes API 配置不完整", "PadNote 不会改写配置"),
            ("authentication_failed", "Hermes API 凭据未通过验证", "检查本机 Hermes API Key"),
            ("api_not_enabled", "Hermes API Server 尚未启用", "PadNote 不会改写配置"),
            ("not_running", "Hermes API 服务未运行", "PadNote 不会自动重启服务"),
            ("wrong_service", "配置地址不是 Hermes API Server", "重新检测"),
        )
        for status, title, guidance in cases:
            with self.subTest(status=status), patch(
                    "padnote_assistant.admin_ui.hermes_onboarding_status",
                    return_value={"status": status, "phase": "health"}):
                page = self.render(service([]))
            self.assertIn(title, page)
            self.assertIn(guidance, page)
            self.assertIn('href="#agents"', page)
            self.assertNotIn("Hermes 正在启动", page)

    def test_ready_hermes_card_keeps_single_check_form_and_clear_health_label(self):
        ready = instance("agent-ready", "Ready Agent", executable=True, health="ready")
        ready["checked_at"] = 99
        svc = service([ready])
        page = self.render(svc)
        self.assertIn("上次检测通过", page)
        self.assertIn('action="/admin/instances/agent-ready/check" data-agent-check><input', page)
        self.assertEqual(1, page.count('data-agent-check'))
        self.assertEqual(1, page.count('action="/admin/instances/agent-ready/check"'))
        self.assertEqual(1, page.count('data-check-button'))
        self.assertIn("接口已通过检测。可以选择此 Agent 并为平板生成配对码。", page)
        self.assertIn('<details class="agent-details">', page)
        self.assertNotIn('class="pairing-shortcut"', page)

    def test_ready_onboarding_uses_four_actionable_anchor_links(self):
        ready = instance("agent-ready", "Ready Agent", executable=True, health="ready")
        ready["checked_at"] = 99
        with patch("padnote_assistant.admin_ui.hermes_onboarding_status", return_value={"status": "ready"}):
            page = self.render(service([ready]))
        self.assertIn('class="onboarding-grid onboarding-ready"', page)
        for href in ('href="#agents"', 'href="#pairing"', 'href="#requests"', 'href="#first-task"'):
            self.assertIn(href, page)
        self.assertIn('class="onboarding-progress"', page)
        self.assertNotIn('aria-label="连接进度"', page)

    def test_anchor_targets_are_unique_and_first_task_is_manual_safe(self):
        class Structure(HTMLParser):
            def __init__(self):
                super().__init__()
                self.ids, self.hrefs = [], []
                self.in_first = False
                self.in_progress = False
                self.first_form_count = 0
                self.first_submit_count = 0
            def handle_starttag(self, tag, attrs):
                attrs = dict(attrs)
                if "id" in attrs:
                    self.ids.append(attrs["id"])
                if tag == "nav" and ("onboarding-progress" in attrs.get("class", "") or "onboarding-steps" in attrs.get("class", "")):
                    self.in_progress = True
                elif tag == "a" and self.in_progress and attrs.get("href", "").startswith("#"):
                    self.hrefs.append(attrs["href"][1:])
                if tag == "section" and attrs.get("id") == "first-task":
                    self.in_first = True
                elif self.in_first and tag == "form":
                    self.first_form_count += 1
                elif self.in_first and tag == "button" and attrs.get("type", "submit") == "submit":
                    self.first_submit_count += 1
            def handle_endtag(self, tag):
                if tag == "section" and self.in_first:
                    self.in_first = False
                if tag == "nav" and self.in_progress:
                    self.in_progress = False
        page = self.render(service([]))
        parsed = Structure()
        parsed.feed(page)
        for target in ("agents", "pairing", "requests", "first-task"):
            self.assertEqual(1, parsed.hrefs.count(target), target)
            self.assertEqual(1, parsed.ids.count(target), target)
        first = page.split('id="first-task"', 1)[1].split("</section>", 1)[0]
        self.assertEqual(0, parsed.first_form_count)
        self.assertEqual(0, parsed.first_submit_count)
        self.assertIn("只回复连接成功，不要操作文件", first)
        self.assertIn("这里只提供操作指引，不会自动发送任务。", first)

    def test_stale_agent_navigation_does_not_claim_connected(self):
        stale = instance("agent-stale", "Stale", executable=True, health="ready")
        stale["checked_at"] = 39
        with patch("padnote_assistant.admin_ui.hermes_onboarding_status", return_value={"status": "ready"}):
            page = self.render(service([stale]))
        nav_start = page.index("<nav class=\"onboarding-", page.index('id="getting-started"'))
        nav = page[nav_start:page.index("</nav>", nav_start)]
        self.assertIn('href="#agents"', nav)
        self.assertNotIn('class="complete"', nav)
        self.assertIn("检测结果已过期", page)

    def test_check_age_uses_checked_at_and_marks_stale_or_invalid_unknown(self):
        stale = instance("agent-stale", "Stale", executable=True, health="ready")
        stale["checked_at"] = 39
        future = instance("agent-future", "Future", executable=True, health="ready")
        future["checked_at"] = 101
        page = self.render(service([stale, future]))
        self.assertIn("上次检测：1 分钟前 · 结果已过期", page)
        self.assertIn("检测结果已过期", page)
        self.assertIn("上次检测结果已过期。重新检测接口后，再继续配对。", page)
        stale_card = page.split('data-check-age="61"', 1)[1].split('</article>', 1)[0]
        self.assertLess(stale_card.index("重新检测接口"), stale_card.index('class="button button-quiet" href="#pairing"'))
        self.assertIn("未知 · 需要重新检测", page)
        self.assertNotIn("上次检测：-", page)

    def test_onboarding_tutorial_and_not_found_guidance_offers_manual_api_path(self):
        with patch("padnote_assistant.admin_ui.hermes_onboarding_status",
                   return_value={"status": "not_installed"}):
            page = self.render(service([]))
        self.assertIn("从 Agent 到平板，按顺序完成", page)
        self.assertIn("检查 Agent", page)
        self.assertIn("再为平板生成配对码", page)
        self.assertIn("核对设备名称与 Agent，再批准", page)
        self.assertIn("常见位置未找到 Hermes", page)
        self.assertIn("只检查了已知安装位置和 PATH", page)
        self.assertIn('href="#add-agent" data-open-manual-hermes', page)
        self.assertIn("https://hermes-agent.nousresearch.com/docs/getting-started/installation", page)
        self.assertIn('id="manual-api-endpoint" name="base_url"', page)
        self.assertNotIn("<script>", page)

    def test_ambiguous_status_links_to_discovered_profile_selection(self):
        svc = service([], discovery_results=[
            {"kind": "hermes", "path": "/home/demo/.hermes/.env", "guidance": "Known config"},
            {"kind": "hermes", "path": "/home/demo/.config/hermes/.env", "guidance": "Known config"},
        ])
        with patch("padnote_assistant.admin_ui.hermes_onboarding_status",
                   return_value={"status": "ambiguous"}):
            page = self.render(svc)
        self.assertIn("发现多个 Hermes 配置", page)
        self.assertIn('href="#discovered-configs" data-open-discovery', page)
        self.assertIn('<details id="discovered-configs" class="advanced discovery">', page)
        self.assertIn("使用此配置</button>", page)
        self.assertIn('href="#add-agent" data-open-manual-hermes', page)
        self.assertNotIn("请在 Hermes 配置向导中选择", page)

    def test_hermes_status_message_is_html_escaped(self):
        with patch("padnote_assistant.admin_ui.hermes_onboarding_status", return_value={
            "status": "error", "message": '<img src=x onerror="alert(1)">',
        }):
            page = self.render(service([]))
        self.assertIn("&lt;img src=x onerror=&quot;alert(1)&quot;&gt;", page)
        self.assertNotIn('<img src=x', page)
        self.assertIn("状态尚未确认。检查本机 Hermes API 服务和配置后，再运行接口检测。", page)
        self.assertIn('<details class="onboarding-detail">', page)

    def test_hermes_primary_help_uses_status_copy_and_folds_raw_backend_detail(self):
        with patch("padnote_assistant.admin_ui.hermes_onboarding_status", return_value={
            "status": "not_installed", "message": "Hermes was not found on this computer.",
        }):
            page = self.render(service([]))
        self.assertIn("常见位置未找到 Hermes", page)
        self.assertIn("若 Hermes 位于 WSL 或自定义目录", page)
        details = page.split('<details class="onboarding-detail">', 1)[1].split('</details>', 1)[0]
        self.assertIn("Hermes was not found on this computer.", details)
        self.assertNotIn("Hermes was not found on this computer.</p><a", page)

    def test_hermes_timeout_states_have_actionable_prominent_copy(self):
        for status, title, guidance in (
                ("check_timeout", "Hermes 检查超时", "当前状态未确认"),
                ("unresponsive", "Hermes 服务已连接但无 HTTP 响应", "本机日志")):
            with self.subTest(status=status), patch(
                    "padnote_assistant.admin_ui.hermes_onboarding_status",
                    return_value={"status": status}):
                page = self.render(service([]))
            self.assertIn(title, page)
            self.assertIn(guidance, page)
            self.assertIn("不会自动", page)

    def test_connect_result_has_localized_timeout_and_unresponsive_copy(self):
        class HandlerStub:
            service = object()

        for status, phrase in (("check_timeout", "当前状态未确认"),
                               ("unresponsive", "没有及时返回 HTTP 响应")):
            with self.subTest(status=status), patch(
                    "padnote_assistant.hermes_onboarding.connect_hermes",
                    return_value={"status": status, "phase": status,
                                  "message": "raw English diagnostic", "launched": False}):
                result, message = AdminHandler._hermes_connect_result(HandlerStub())
            self.assertEqual(result["status"], status)
            self.assertIn(phrase, message)
            self.assertNotIn("raw English diagnostic", message)


if __name__ == "__main__":
    unittest.main()
