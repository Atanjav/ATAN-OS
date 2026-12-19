import json
import os
import socket
import tempfile
import threading
import unittest
from unittest import mock
from http.server import ThreadingHTTPServer
from urllib.request import Request, urlopen
from urllib.error import HTTPError

import atan_server as api


class ApiTests(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        api.DB_PATH = api.Path(self.tmp.name) / "test.db"
        api.TOKEN_SECRET = "test-only-secret-" + "x" * 40
        os.environ["ATAN_OWNER_BOOTSTRAP_KEY"] = "test-bootstrap-key"
        api.initialize()
        self.httpd = ThreadingHTTPServer(("127.0.0.1", 0), api.Handler)
        self.thread = threading.Thread(target=self.httpd.serve_forever, daemon=True)
        self.thread.start()
        self.base = "http://127.0.0.1:%d" % self.httpd.server_port

    def tearDown(self):
        self.httpd.shutdown()
        self.httpd.server_close()
        self.tmp.cleanup()

    def call(self, method, path, data=None, token=None):
        raw = None if data is None else json.dumps(data).encode()
        headers = {"Content-Type": "application/json"}
        if token:
            headers["Authorization"] = "Bearer " + token
        req = Request(self.base + path, data=raw, headers=headers, method=method)
        try:
            with urlopen(req) as response:
                return response.status, json.loads(response.read())
        except HTTPError as e:
            return e.code, json.loads(e.read())

    def test_main_refuses_non_loopback_bind_before_initialization(self):
        with mock.patch.object(api, "HOST", "0.0.0.0"), \
             mock.patch.object(api, "initialize") as initialize:
            with self.assertRaisesRegex(SystemExit, "Refusing non-loopback bind"):
                api.main()
            initialize.assert_not_called()

    def test_login_rate_limit_ignores_spoofed_forwarded_for(self):
        class FakeHandler:
            headers = {"X-Forwarded-For": "198.51.100.77"}
            client_address = ("127.0.0.1", 54321)

        self.assertEqual(
            api.login_attempt_key(FakeHandler(), "Guest"),
            "127.0.0.1:guest"
        )

    def test_logout_account_listing_and_deletion(self):
        code, owner = self.call("POST", "/api/v1/bootstrap-owner", {
            "bootstrap_key": "test-bootstrap-key", "username": "owner",
            "password": "a-long-test-password-123", "display_name": "Owner"})
        self.assertEqual(code, 201)

        code, created = self.call("POST", "/api/v1/users", {
            "username": "guest", "password": "another-long-test-password-123",
            "display_name": "Guest"}, owner["token"])
        self.assertEqual(code, 201)

        code, guest_login = self.call("POST", "/api/v1/login", {
            "username": "guest", "password": "another-long-test-password-123"})
        self.assertEqual(code, 200)

        code, listing = self.call("GET", "/api/v1/users", token=owner["token"])
        self.assertEqual(code, 200)
        self.assertEqual({u["username"] for u in listing["users"]}, {"owner", "guest"})
        code, denied_listing = self.call("GET", "/api/v1/users", token=guest_login["token"])
        self.assertEqual(code, 403)

        code, logged_out = self.call("POST", "/api/v1/logout", {}, guest_login["token"])
        self.assertEqual(code, 200)
        self.assertEqual(logged_out["status"], "logged_out")
        code, rejected = self.call("GET", "/api/v1/me", token=guest_login["token"])
        self.assertEqual(code, 401)

        code, guest_login = self.call("POST", "/api/v1/login", {
            "username": "guest", "password": "another-long-test-password-123"})
        self.assertEqual(code, 200)
        code, forbidden_owner = self.call("DELETE", "/api/v1/users/owner", token=owner["token"])
        self.assertEqual(code, 403)

        code, deleted = self.call("DELETE", "/api/v1/users/guest", token=owner["token"])
        self.assertEqual(code, 200)
        self.assertEqual(deleted["status"], "account_deleted")
        code, rejected_deleted = self.call("GET", "/api/v1/me", token=guest_login["token"])
        self.assertEqual(code, 401)
        code, audit = self.call("GET", "/api/v1/admin/audit", token=owner["token"])
        self.assertEqual(code, 200)
        actions = {entry["action"] for entry in audit["entries"]}
        self.assertIn("user_created", actions)
        self.assertIn("user_deleted", actions)

    def test_embedded_api_lifecycle(self):
        result = api.start_embedded(
            self.tmp.name, "embedded-test-secret-" + "z" * 40, "127.0.0.1", 0)
        try:
            self.assertEqual(result["status"], "running")
            self.assertEqual(result["host"], "127.0.0.1")
            with urlopen("http://127.0.0.1:%d/api/status" % result["port"]) as response:
                body = json.loads(response.read())
            self.assertEqual(body["status"], "running")
            self.assertEqual(body["service"], "api")
            self.assertTrue(api.report_service_state(
                "ATS-001", "ATAN Service running", True))
            code, services = self.call("GET", "/api/v1/admin/services", token=None)
            self.assertEqual(code, 401)
            payload = json.dumps({
                "bootstrap_key": "embedded-test-secret-" + "z" * 40,
                "username": "deviceowner",
                "display_name": "Device Owner",
                "password": "device-owner-password-123"
            }).encode()
            request = Request(
                "http://127.0.0.1:%d/api/v1/bootstrap-owner" % result["port"],
                data=payload,
                headers={"Content-Type": "application/json"},
                method="POST"
            )
            with urlopen(request) as response:
                created = json.loads(response.read())
            self.assertEqual(created["user"]["role"], "owner")
            self.assertTrue(created["token"])
        finally:
            api.stop_embedded()

    def test_setup_status_before_and_after_owner_creation(self):
        code, empty = self.call("GET", "/api/v1/setup-status")
        self.assertEqual(code, 200)
        self.assertTrue(empty["setup_required"])
        self.assertFalse(empty["owner_exists"])
        self.assertEqual(empty["user_count"], 0)

        code, owner = self.call("POST", "/api/v1/bootstrap-owner", {
            "bootstrap_key": "test-bootstrap-key", "username": "owner",
            "password": "a-long-test-password-123", "display_name": "Owner"})
        self.assertEqual(code, 201)

        code, ready = self.call("GET", "/api/v1/setup-status")
        self.assertEqual(code, 200)
        self.assertFalse(ready["setup_required"])
        self.assertTrue(ready["owner_exists"])
        self.assertEqual(ready["user_count"], 1)

    def test_owner_bootstrap_rate_limit(self):
        for _ in range(api.LOGIN_MAX_ATTEMPTS):
            code, _ = self.call("POST", "/api/v1/bootstrap-owner", {
                "bootstrap_key": "wrong-bootstrap-key", "username": "owner",
                "password": "a-long-test-password-123"})
            self.assertEqual(code, 403)

        code, blocked = self.call("POST", "/api/v1/bootstrap-owner", {
            "bootstrap_key": "test-bootstrap-key", "username": "owner",
            "password": "a-long-test-password-123"})
        self.assertEqual(code, 429)
        self.assertEqual(blocked["error"], "too_many_attempts")
        api.clear_login_failures("127.0.0.1:__owner_bootstrap__")

    def test_login_rate_limit_after_repeated_failures(self):
        code, owner = self.call("POST", "/api/v1/bootstrap-owner", {
            "bootstrap_key": "test-bootstrap-key", "username": "ratelimit-owner",
            "password": "a-long-test-password-123", "display_name": "Owner"})
        self.assertEqual(code, 201)

        for _ in range(api.LOGIN_MAX_ATTEMPTS):
            code, _ = self.call("POST", "/api/v1/login", {
                "username": "ratelimit-owner", "password": "wrong-password"})
            self.assertEqual(code, 401)

        code, blocked = self.call("POST", "/api/v1/login", {
            "username": "ratelimit-owner", "password": "a-long-test-password-123"})
        self.assertEqual(code, 429)
        self.assertEqual(blocked["error"], "too_many_attempts")
        api.clear_login_failures("127.0.0.1:ratelimit-owner")

    def test_owner_server_configuration_is_protected_and_truthful(self):
        code, denied = self.call("GET", "/api/v1/admin/config")
        self.assertEqual(code, 401)

        code, owner = self.call("POST", "/api/v1/bootstrap-owner", {
            "bootstrap_key": "test-bootstrap-key", "username": "owner",
            "password": "a-long-test-password-123", "display_name": "Owner"})
        self.assertEqual(code, 201)

        code, config = self.call("GET", "/api/v1/admin/config", token=owner["token"])
        self.assertEqual(code, 200)
        self.assertEqual(config["api"]["bind_host"], "127.0.0.1")
        self.assertEqual(config["api"]["port"], api.PORT)
        self.assertEqual(config["database"]["engine"], "SQLite")
        self.assertEqual(config["security"]["password_hash"], "scrypt")
        self.assertEqual(config["security"]["token_ttl_seconds"], api.TOKEN_TTL)
        self.assertEqual(config["security"]["login_rate_limit_storage"], "sqlite_persistent")
        self.assertIn("بوابة HTTPS محلية", config["network_exposure"])

        code, guest = self.call("POST", "/api/v1/users", {
            "username": "guest", "password": "another-long-test-password-123",
            "display_name": "Guest"}, owner["token"])
        self.assertEqual(code, 201)
        code, guest_login = self.call("POST", "/api/v1/login", {
            "username": "guest", "password": "another-long-test-password-123"})
        self.assertEqual(code, 200)
        code, denied_guest = self.call("GET", "/api/v1/admin/config", token=guest_login["token"])
        self.assertEqual(code, 403)

    def test_login_rejects_oversized_password_before_hashing(self):
        code, owner = self.call("POST", "/api/v1/bootstrap-owner", {
            "bootstrap_key": "test-bootstrap-key", "username": "owner",
            "password": "a-long-test-password-123", "display_name": "Owner"})
        self.assertEqual(code, 201)
        code, result = self.call("POST", "/api/v1/login", {
            "username": "owner", "password": "x" * 257})
        self.assertEqual(code, 400)
        self.assertEqual(result["error"], "invalid_credentials_format")

    def test_login_rate_limit_survives_api_restart(self):
        code, owner = self.call("POST", "/api/v1/bootstrap-owner", {
            "bootstrap_key": "test-bootstrap-key", "username": "persistent-limit",
            "password": "a-long-test-password-123", "display_name": "Owner"})
        self.assertEqual(code, 201)

        for _ in range(api.LOGIN_MAX_ATTEMPTS):
            code, _ = self.call("POST", "/api/v1/login", {
                "username": "persistent-limit", "password": "wrong-password"})
            self.assertEqual(code, 401)

        self.httpd.shutdown()
        self.httpd.server_close()
        self.httpd = ThreadingHTTPServer(("127.0.0.1", 0), api.Handler)
        self.thread = threading.Thread(target=self.httpd.serve_forever, daemon=True)
        self.thread.start()
        self.base = "http://127.0.0.1:%d" % self.httpd.server_port

        code, blocked = self.call("POST", "/api/v1/login", {
            "username": "persistent-limit", "password": "a-long-test-password-123"})
        self.assertEqual(code, 429)
        self.assertEqual(blocked["error"], "too_many_attempts")

    def test_status(self):
        code, body = self.call("GET", "/api/status")
        self.assertEqual(code, 200)
        self.assertEqual(body["status"], "running")

    def test_owner_user_and_message_flow(self):
        code, owner = self.call("POST", "/api/v1/bootstrap-owner", {
            "bootstrap_key": "test-bootstrap-key", "username": "owner",
            "password": "a-long-test-password-123", "display_name": "Owner"})
        self.assertEqual(code, 201)
        self.assertEqual(owner["user"]["role"], "owner")
        code, owner_identity = self.call("GET", "/api/v1/me", token=owner["token"])
        self.assertEqual(code, 200)
        self.assertEqual(owner_identity["user"]["role"], "owner")
        self.assertEqual(owner_identity["user"]["username"], "owner")
        code, duplicate = self.call("POST", "/api/v1/bootstrap-owner", {
            "bootstrap_key": "test-bootstrap-key", "username": "owner2",
            "password": "a-long-test-password-123"})
        self.assertEqual(code, 409)
        code, user = self.call("POST", "/api/v1/users", {
            "username": "guest", "password": "another-long-test-password-123",
            "display_name": "Guest"}, owner["token"])
        self.assertEqual(code, 201)
        self.assertEqual(user["user"]["role"], "user")
        code, guest_login = self.call("POST", "/api/v1/login", {
            "username": "guest", "password": "another-long-test-password-123"})
        self.assertEqual(code, 200)
        code, guest_identity = self.call("GET", "/api/v1/me", token=guest_login["token"])
        self.assertEqual(code, 200)
        self.assertEqual(guest_identity["user"]["role"], "user")
        code, denied = self.call("POST", "/api/v1/users", {
            "username": "intruder", "password": "another-long-test-password-123"},
            guest_login["token"])
        self.assertEqual(code, 403)
        code, sent = self.call("POST", "/api/v1/messages", {
            "recipient": "guest", "body": "Test message"}, owner["token"])
        self.assertEqual(code, 201)
        code, inbox = self.call("GET", "/api/v1/messages", token=guest_login["token"])
        self.assertEqual(code, 200)
        self.assertEqual(inbox["messages"][0]["body"], "Test message")
        code, reply = self.call("POST", "/api/v1/messages", {
            "recipient": "owner", "body": "Reply", "reply_to": sent["message_id"]},
            guest_login["token"])
        self.assertEqual(code, 201)

    def test_owner_control_plane_maintenance_blocks_users_but_preserves_accounts(self):
        code, owner = self.call("POST", "/api/v1/bootstrap-owner", {
            "bootstrap_key": "test-bootstrap-key", "username": "owner",
            "password": "a-long-test-password-123", "display_name": "Owner"})
        self.assertEqual(code, 201)
        code, created = self.call("POST", "/api/v1/users", {
            "username": "guest", "password": "another-long-test-password-123",
            "display_name": "Guest"}, owner["token"])
        self.assertEqual(code, 201)
        code, guest = self.call("POST", "/api/v1/login", {
            "username": "guest", "password": "another-long-test-password-123"})
        self.assertEqual(code, 200)

        code, state = self.call("POST", "/api/v1/admin/system-state", {
            "mode": "maintenance", "reason": "فحص وصيانة"}, owner["token"])
        self.assertEqual(code, 200)
        self.assertEqual(state["mode"], "maintenance")

        code, status = self.call("GET", "/api/status")
        self.assertEqual(code, 200)
        self.assertEqual(status["status"], "maintenance")
        self.assertFalse(status["user_login_enabled"])

        code, blocked_login = self.call("POST", "/api/v1/login", {
            "username": "guest", "password": "another-long-test-password-123"})
        self.assertEqual(code, 503)
        self.assertEqual(blocked_login["error"], "system_maintenance")
        code, blocked_session = self.call("GET", "/api/v1/me", token=guest["token"])
        self.assertEqual(code, 503)
        self.assertEqual(blocked_session["error"], "system_maintenance")

        code, owner_login = self.call("POST", "/api/v1/login", {
            "username": "owner", "password": "a-long-test-password-123"})
        self.assertEqual(code, 200)
        code, overview = self.call("GET", "/api/v1/admin/overview", token=owner_login["token"])
        self.assertEqual(code, 200)
        self.assertEqual(overview["mode"], "maintenance")
        self.assertEqual(overview["user_count"], 2)

        code, restored = self.call("POST", "/api/v1/admin/system-state", {
            "mode": "active", "reason": ""}, owner_login["token"])
        self.assertEqual(code, 200)
        code, guest_again = self.call("POST", "/api/v1/login", {
            "username": "guest", "password": "another-long-test-password-123"})
        self.assertEqual(code, 200)
        self.assertEqual(guest_again["user"]["username"], "guest")

        code, audit = self.call("GET", "/api/v1/admin/audit", token=owner_login["token"])
        self.assertEqual(code, 200)
        self.assertGreaterEqual(len(audit["entries"]), 2)


    def test_owner_account_block_and_privacy_limited_activity(self):
        code, owner = self.call("POST", "/api/v1/bootstrap-owner", {
            "bootstrap_key": "test-bootstrap-key", "username": "owner",
            "password": "a-long-test-password-123", "display_name": "Owner"})
        self.assertEqual(code, 201)
        code, created = self.call("POST", "/api/v1/users", {
            "username": "guest", "password": "another-long-test-password-123",
            "display_name": "Guest"}, owner["token"])
        self.assertEqual(code, 201)
        code, guest = self.call("POST", "/api/v1/login", {
            "username": "guest", "password": "another-long-test-password-123"})
        self.assertEqual(code, 200)

        code, events = self.call("GET", "/api/v1/admin/connections", token=owner["token"])
        self.assertEqual(code, 200)
        self.assertTrue(any(event["username"] == "guest" and event["event"] == "login"
                            for event in events["events"]))
        self.assertIn("لا يتم جمع الموقع الدقيق", events["privacy"])

        code, blocked = self.call("POST", "/api/v1/admin/users/guest/block", {
            "blocked": True, "reason": "مراجعة بلاغ"}, owner["token"])
        self.assertEqual(code, 200)
        self.assertTrue(blocked["blocked"])
        code, rejected = self.call("GET", "/api/v1/me", token=guest["token"])
        self.assertEqual(code, 401)
        code, login_rejected = self.call("POST", "/api/v1/login", {
            "username": "guest", "password": "another-long-test-password-123"})
        self.assertEqual(code, 403)
        self.assertEqual(login_rejected["error"], "account_blocked")

        code, listing = self.call("GET", "/api/v1/users", token=owner["token"])
        guest_row = next(u for u in listing["users"] if u["username"] == "guest")
        self.assertEqual(guest_row["is_blocked"], 1)
        self.assertEqual(guest_row["block_reason"], "مراجعة بلاغ")

        code, owner_protected = self.call("POST", "/api/v1/admin/users/owner/block", {
            "blocked": True, "reason": "must not work"}, owner["token"])
        self.assertEqual(code, 403)

        code, restored = self.call("POST", "/api/v1/admin/users/guest/block", {
            "blocked": False, "reason": "تمت المراجعة"}, owner["token"])
        self.assertEqual(code, 200)
        code, guest_again = self.call("POST", "/api/v1/login", {
            "username": "guest", "password": "another-long-test-password-123"})
        self.assertEqual(code, 200)


    def test_central_requests_and_fixed_service_registry(self):
        code, owner = self.call("POST", "/api/v1/bootstrap-owner", {
            "bootstrap_key": "test-bootstrap-key", "username": "owner",
            "password": "a-long-test-password-123", "display_name": "Owner"})
        self.assertEqual(code, 201)
        code, guest = self.call("POST", "/api/v1/users", {
            "username": "guest", "password": "another-long-test-password-123",
            "display_name": "Guest"}, owner["token"])
        self.assertEqual(code, 201)
        code, guest_login = self.call("POST", "/api/v1/login", {
            "username": "guest", "password": "another-long-test-password-123"})
        self.assertEqual(code, 200)

        code, presence = self.call("POST", "/api/v1/presence/heartbeat", {}, guest_login["token"])
        self.assertEqual(code, 200)
        code, connections = self.call("GET", "/api/v1/admin/connections", token=owner["token"])
        self.assertEqual(code, 200)
        self.assertEqual(connections["online_users"][0]["username"], "guest")
        code, offline = self.call("POST", "/api/v1/presence/offline", {}, guest_login["token"])
        self.assertEqual(code, 200)
        code, connections = self.call("GET", "/api/v1/admin/connections", token=owner["token"])
        self.assertEqual(connections["online_users"], [])

        code, created = self.call("POST", "/api/v1/requests", {
            "title": "طلب تفعيل خدمة", "category": "service",
            "body": "أرجو تفعيل خدمة الاختبار."}, guest_login["token"])
        self.assertEqual(code, 201)
        request_id = created["request_id"]
        code, own_requests = self.call("GET", "/api/v1/requests", token=guest_login["token"])
        self.assertEqual(code, 200)
        self.assertEqual(len(own_requests["requests"]), 1)
        self.assertEqual(own_requests["requests"][0]["status"], "open")

        code, owner_requests = self.call("GET", "/api/v1/requests", token=owner["token"])
        self.assertEqual(code, 200)
        self.assertEqual(owner_requests["requests"][0]["username"], "guest")
        code, decided = self.call("POST", f"/api/v1/admin/requests/{request_id}/status", {
            "status": "reviewing", "owner_note": "قيد المراجعة"}, owner["token"])
        self.assertEqual(code, 200)
        self.assertEqual(decided["status"], "reviewing")
        code, refreshed = self.call("GET", "/api/v1/requests", token=guest_login["token"])
        self.assertEqual(refreshed["requests"][0]["status"], "reviewing")

        code, denied = self.call("POST", f"/api/v1/admin/requests/{request_id}/status", {
            "status": "approved"}, guest_login["token"])
        self.assertEqual(code, 403)

        code, services = self.call("GET", "/api/v1/admin/services", token=owner["token"])
        self.assertEqual(code, 200)
        service_ids = {item["service_id"] for item in services["services"]}
        self.assertEqual(service_ids, {
            "ATS-001", "ATS-002", "ATS-003", "ATS-004", "ATS-005", "ATS-006", "ATS-007"
        })
        self.assertTrue(all(item["status"] == "not_reported" for item in services["services"]))

        self.assertTrue(api.report_service_state(
            "ATS-001", "ATAN Service agent heartbeat", True))
        code, services = self.call("GET", "/api/v1/admin/services", token=owner["token"])
        self.assertEqual(next(x for x in services["services"] if x["service_id"] == "ATS-001")["status"],
                         "online")
        code, denied_services = self.call("GET", "/api/v1/admin/services", token=guest_login["token"])
        self.assertEqual(code, 403)

    def test_owner_account_and_session_survive_api_server_restart(self):
        code, owner = self.call("POST", "/api/v1/bootstrap-owner", {
            "bootstrap_key": "test-bootstrap-key", "username": "persistent-owner",
            "password": "a-long-test-password-123", "display_name": "Owner"})
        self.assertEqual(code, 201)

        self.httpd.shutdown()
        self.httpd.server_close()
        self.httpd = ThreadingHTTPServer(("127.0.0.1", 0), api.Handler)
        self.thread = threading.Thread(target=self.httpd.serve_forever, daemon=True)
        self.thread.start()
        self.base = "http://127.0.0.1:%d" % self.httpd.server_port

        code, identity = self.call("GET", "/api/v1/me", token=owner["token"])
        self.assertEqual(code, 200)
        self.assertEqual(identity["user"]["username"], "persistent-owner")
        self.assertEqual(identity["user"]["role"], "owner")

        code, setup = self.call("GET", "/api/v1/setup-status")
        self.assertEqual(code, 200)
        self.assertTrue(setup["owner_exists"])
        self.assertEqual(setup["user_count"], 1)

    def test_embedded_owner_session_survives_full_api_restart(self):
        with socket.socket() as probe:
            probe.bind(("127.0.0.1", 0))
            port = probe.getsockname()[1]
        secret = "persistent-embedded-secret-" + "q" * 40
        try:
            first = api.start_embedded(self.tmp.name, secret, "127.0.0.1", port)
            self.base = "http://127.0.0.1:%d" % first["port"]
            code, owner = self.call("POST", "/api/v1/bootstrap-owner", {
                "bootstrap_key": secret, "username": "embedded-owner",
                "password": "a-long-test-password-123", "display_name": "Owner"})
            self.assertEqual(code, 201)
            self.assertEqual(owner["user"]["role"], "owner")

            api.stop_embedded()
            second = api.start_embedded(self.tmp.name, secret, "127.0.0.1", port)
            self.base = "http://127.0.0.1:%d" % second["port"]
            code, identity = self.call("GET", "/api/v1/me", token=owner["token"])
            self.assertEqual(code, 200)
            self.assertEqual(identity["user"]["username"], "embedded-owner")
            self.assertEqual(identity["user"]["role"], "owner")
        finally:
            api.stop_embedded()

    def test_owner_binder_kernel_commands_require_verified_session_path(self):
        repo_root = api.Path(__file__).resolve().parents[3]
        service_path = repo_root / "ATAN-OS-APP" / "app" / "src" / "main" / "java" / "org" / "atanos" / "mobile" / "AtanService.java"
        source = service_path.read_text(encoding="utf-8")
        binder = source.split("private final Messenger managementMessenger", 1)[1].split("private SSLContext", 1)[0]
        self.assertIn("verifyOwnerToken(ownerToken)", binder)
        self.assertIn("startKernelRuntime();", binder)
        self.assertIn("stopKernelRuntime();", binder)
        self.assertNotIn("startKernel(AtanService.this)", binder)
        self.assertNotIn("stopKernel(AtanService.this)", binder)


if __name__ == "__main__":
    unittest.main()