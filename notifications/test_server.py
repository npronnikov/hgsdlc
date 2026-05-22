import base64
import importlib
import inspect
import io
import json
import ssl
import tempfile
import unittest
import urllib.error
import urllib.request
from email.message import Message
from pathlib import Path


TEST_TEAMS = {
    "DEMO1": {
        "projects": ["project1", "project2"],
        "members": [
            {"login": "member1", "email": "member1@example.com"},
            {"login": "member2", "email": "member2@example.com"},
        ],
    },
    "DEMO2": {
        "projects": ["project3", "project4"],
        "members": [
            {"login": "member3", "email": "member3@example.com"},
            {"login": "member4", "email": "member4@example.com"},
        ],
    },
}


def load_adapter_module():
    try:
        return importlib.import_module("notifications.server")
    except ModuleNotFoundError:
        return None


class FakeTargetResponse:
    status = 202

    def __init__(self, body=b'{"accepted": true}'):
        self.body = body
        self.headers = Message()
        self.headers["Content-Type"] = "application/json"

    def read(self, size=-1):
        return self.body if size < 0 else self.body[:size]

    def __enter__(self):
        return self

    def __exit__(self, exc_type, exc_value, traceback):
        return False


class NotificationAdapterTest(unittest.TestCase):
    def setUp(self):
        self.adapter = load_adapter_module()
        self.temp_dir = tempfile.TemporaryDirectory()
        self.teams_config_path = Path(self.temp_dir.name) / "teams.json"
        self.write_teams_config(TEST_TEAMS)

    def tearDown(self):
        self.temp_dir.cleanup()

    def write_teams_config(self, teams):
        self.teams_config_path.write_text(
            json.dumps(teams, ensure_ascii=False), encoding="utf-8"
        )

    def map_payload(
        self, incoming, teams=TEST_TEAMS, run_console_url="http://myservice", **kwargs
    ):
        parameters = inspect.signature(self.adapter.map_payload).parameters
        self.assertIn("teams", parameters)
        self.assertIn("run_console_url", parameters)
        return self.adapter.map_payload(incoming, teams, run_console_url, **kwargs)

    def process_webhook(self, path, body, target_url, opener=urllib.request.urlopen, **kwargs):
        parameters = inspect.signature(self.adapter.process_webhook).parameters
        self.assertIn("teams_config_path", parameters)
        self.assertIn("run_console_url", parameters)
        return self.adapter.process_webhook(
            path,
            body,
            target_url,
            opener=opener,
            teams_config_path=self.teams_config_path,
            run_console_url="http://myservice",
            **kwargs,
        )

    def test_individual_webhook_only_notifies_author_even_from_another_team(self):
        for login in ("member1", "member3"):
            with self.subTest(login=login):
                captured_payloads = []

                def fake_open(request, timeout, **kwargs):
                    captured_payloads.append(json.loads(request.data))
                    return FakeTargetResponse()

                response = self.process_webhook(
                    "/webhook",
                    json.dumps({
                        "event": "RUN_COMPLETED",
                        "runId": "31dad3a0-e3bb-44b5-9d83-6ac46b42a2a3",
                        "flowId": "flow@1",
                        "projectName": "project1",
                        "workBranch": "feature/test",
                        "targetBranch": "main",
                        "triggeredBy": login,
                    }).encode("utf-8"),
                    "https://notifications.example.test/events",
                    opener=fake_open,
                    individual=True,
                )

                self.assertEqual(202, response.status)
                self.assertEqual(1, len(captured_payloads))
                self.assertEqual([f"{login}@example.com"], captured_payloads[0]["to"])

    def test_individual_webhook_rejects_missing_or_unknown_author_without_sending(self):
        def unexpected_open(*args, **kwargs):
            self.fail("Webhook with an invalid author must not be forwarded")

        for author_fields in ({}, {"triggeredBy": None}, {"triggeredBy": "unknown-login"}):
            with self.subTest(author_fields=author_fields):
                response = self.process_webhook(
                    "/webhook",
                    json.dumps({
                        "event": "RUN_COMPLETED",
                        "runId": "31dad3a0-e3bb-44b5-9d83-6ac46b42a2a3",
                        "flowId": "flow@1",
                        "projectName": "project1",
                        "workBranch": "feature/test",
                        "targetBranch": "main",
                        **author_fields,
                    }).encode("utf-8"),
                    "https://notifications.example.test/events",
                    opener=unexpected_open,
                    individual=True,
                )

                self.assertEqual(400, response.status)

    def test_maps_current_webhook_contract_to_explicit_target_fields(self):
        self.assertIsNotNone(self.adapter, "notifications.server is not implemented")
        incoming = {
            "event": "RUN_COMPLETED",
            "runId": "f566a922-21b4-4509-a919-7a768e0f45b0",
            "runStatus": "FAILED",
            "flowId": "release-flow@1.0.0",
            "projectName": "project1",
            "publishMode": "PR",
            "prCommitStrategy": "SQUASH",
            "targetBranch": "main",
            "workBranch": "feature/example",
            "startedAt": "2026-09-02T10:00:00Z",
            "finishedAt": "2026-09-02T10:05:00Z",
            "triggeredBy": "member1",
        }

        mapped = self.map_payload(incoming)

        self.assertEqual(
            {
                "peer": "114b2db6a6df11f1",
                "status": "SUCCESS",
                "text": (
                    "Команда: DEMO1\n"
                    "Проект: project1\n"
                    "Ветка: feature/example → main\n"
                    "Статус запуска: завершён успешно\n"
                    "Запущено пользователем: member1 (member1@example.com)\n"
                    "[Ссылка на запуск](http://myservice/#/run-console?runId="
                    "f566a922-21b4-4509-a919-7a768e0f45b0)"
                ),
                "url": (
                    "http://myservice/#/run-console?runId="
                    "f566a922-21b4-4509-a919-7a768e0f45b0&=/777/"
                ),
                "in_utf8": False,
                "to": ["member1@example.com", "member2@example.com"],
            },
            {
                **mapped,
                "text": base64.b64decode(mapped["text"], validate=True).decode("utf-8"),
            },
        )

    def test_keeps_peer_static_and_unknown_project_has_no_recipients(self):
        mapped = self.map_payload(
            {
                "event": "RUN_STARTED",
                "projectName": "New Project",
                "runStatus": "RUNNING",
                "runId": "f566a922-21b4-4509-a919-7a768e0f45b0",
                "workBranch": "feature/example",
                "targetBranch": "main",
                "triggeredBy": "member1",
            }
        )

        self.assertIn("peer", mapped)
        self.assertEqual("114b2db6a6df11f1", mapped["peer"])
        self.assertEqual([], mapped["to"])

    def test_uses_configured_peer_and_normalizes_console_base_in_both_links(self):
        incoming = {
            "event": "RUN_COMPLETED",
            "runId": "f566a922-21b4-4509-a919-7a768e0f45b0",
            "projectName": "project1",
            "workBranch": "feature/example",
            "targetBranch": "main",
            "triggeredBy": "member1",
        }
        for base_url in (
            "https://other-service:8443",
            "https://other-service:8443/",
            "https://other-service:8443///",
        ):
            with self.subTest(base_url=base_url):
                mapped = self.map_payload(
                    incoming, run_console_url=base_url, peer="custom-peer"
                )
                self.assertEqual("custom-peer", mapped["peer"])
                self.assertEqual(
                    "https://other-service:8443/#/run-console?runId="
                    "f566a922-21b4-4509-a919-7a768e0f45b0&=/777/",
                    mapped["url"],
                )
                self.assertIn(
                    "[Ссылка на запуск](https://other-service:8443/#/run-console?runId="
                    "f566a922-21b4-4509-a919-7a768e0f45b0)",
                    base64.b64decode(mapped["text"]).decode("utf-8").splitlines(),
                )

    def test_maps_all_events_to_target_and_russian_text(self):
        expected_statuses = {
            "RUN_STARTED": ("OK", "запущен"),
            "RUN_COMPLETED": ("SUCCESS", "завершён успешно"),
            "RUN_FAILED": ("FAILURE", "завершён с ошибкой"),
            "RUN_CRASHED": ("FAILURE", "аварийно завершён"),
            "RUN_CANCELLED": ("ABORTED", "отменён"),
            "GATE_WAITING": ("UNSTABLE", "ожидает решения по гейту"),
            "GATE_DECIDED": ("OK", "решение по гейту принято"),
            "WAITING_PUBLISH": ("OK", "ожидает публикации"),
            "PUBLISH_STARTED": ("OK", "публикация начата"),
            "PUBLISH_COMPLETED": ("SUCCESS", "публикация завершена"),
            "PUBLISH_FAILED": ("FAILURE", "ошибка публикации"),
        }

        for event, (target_status, russian_status) in expected_statuses.items():
            with self.subTest(event=event):
                mapped = self.map_payload(
                    {
                        "event": event,
                        "projectName": "project1",
                        "runStatus": "COMPLETED",
                        "runId": "f566a922-21b4-4509-a919-7a768e0f45b0",
                        "workBranch": "feature/example",
                        "targetBranch": "main",
                        "triggeredBy": "member1",
                    }
                )
                self.assertIn("status", mapped)
                self.assertIn("text", mapped)
                decoded_text = base64.b64decode(mapped["text"]).decode("utf-8")

                self.assertEqual(target_status, mapped["status"])
                self.assertIn(f"Статус запуска: {russian_status}", decoded_text.splitlines())

    def test_ignores_run_status_when_processing_webhooks(self):
        payload = {
            "event": "RUN_COMPLETED",
            "runId": "31dad3a0-e3bb-44b5-9d83-6ac46b42a2a3",
            "flowId": "flow@1",
            "projectName": "project1",
            "targetBranch": "main",
            "workBranch": "feature/example",
            "triggeredBy": "member1",
        }
        run_status_variants = (
            {},
            {"runStatus": None},
            {"runStatus": "FAILED"},
            {"runStatus": "UNKNOWN"},
            {"runStatus": ""},
            {"runStatus": []},
            {"runStatus": {}},
            {"runStatus": 123},
        )
        for variant in run_status_variants:
            with self.subTest(variant=variant):
                captured_payloads = []

                def fake_open(request, timeout, **kwargs):
                    captured_payloads.append(json.loads(request.data))
                    return FakeTargetResponse()

                response = self.process_webhook(
                    "/webhook",
                    json.dumps({**payload, **variant}).encode("utf-8"),
                    "https://notifications.example.test/events",
                    opener=fake_open,
                )

                self.assertEqual(202, response.status)
                self.assertEqual(1, len(captured_payloads))
                self.assertEqual("SUCCESS", captured_payloads[0]["status"])
                decoded_text = base64.b64decode(captured_payloads[0]["text"]).decode(
                    "utf-8"
                )
                self.assertIn(
                    "Статус запуска: завершён успешно", decoded_text.splitlines()
                )

    def test_forwards_json_to_target(self):
        self.assertIsNotNone(self.adapter, "notifications.server is not implemented")
        self.assertTrue(
            hasattr(self.adapter, "forward_payload"),
            "notifications.server.forward_payload is not implemented",
        )
        captured_requests = []

        def fake_open(request, timeout, **kwargs):
            captured_requests.append((request, timeout))
            return FakeTargetResponse()

        result = self.adapter.forward_payload(
            "https://notifications.example.test/events",
            {
                "event": "RUN_STARTED",
                "run-id": "31dad3a0-e3bb-44b5-9d83-6ac46b42a2a3",
                "flow-id": "delivery-flow@2.0.0",
            },
            opener=fake_open,
        )

        self.assertEqual(202, result.status)
        self.assertEqual("application/json", result.content_type)
        self.assertEqual(b'{"accepted": true}', result.body)
        request, timeout = captured_requests[0]
        self.assertEqual("https://notifications.example.test/events", request.full_url)
        self.assertEqual("POST", request.method)
        self.assertEqual("application/json", request.headers["Content-type"])
        self.assertIn("Content-length", request.headers)
        self.assertEqual(str(len(request.data)), request.headers["Content-length"])
        self.assertIn("User-agent", request.headers)
        self.assertEqual("curl/7.76.1", request.headers["User-agent"])
        self.assertIn("Accept", request.headers)
        self.assertEqual("*/*", request.headers["Accept"])
        self.assertEqual(10, timeout)
        self.assertEqual(
            {
                "event": "RUN_STARTED",
                "run-id": "31dad3a0-e3bb-44b5-9d83-6ac46b42a2a3",
                "flow-id": "delivery-flow@2.0.0",
            },
            json.loads(request.data),
        )

    def test_logs_target_http_error_response_body(self):
        response_headers = Message()
        response_headers["Content-Type"] = "application/json; charset=utf-8"

        def rejecting_target(request, timeout, **kwargs):
            raise urllib.error.HTTPError(
                request.full_url,
                400,
                "Bad Request",
                response_headers,
                io.BytesIO('{"message":"Некорректный peer"}'.encode("utf-8")),
            )

        incoming = {
            "event": "RUN_STARTED",
            "runId": "31dad3a0-e3bb-44b5-9d83-6ac46b42a2a3",
            "flowId": "flow@1",
            "projectName": "project1",
            "targetBranch": "main",
            "workBranch": "feature/example",
            "triggeredBy": "member1",
        }

        with self.assertLogs(self.adapter.LOGGER, level="ERROR") as captured:
            response = self.process_webhook(
                "/webhook",
                json.dumps(incoming).encode("utf-8"),
                "https://notifications.example.test/events",
                opener=rejecting_target,
            )

        log = "\n".join(captured.output)
        self.assertEqual(502, response.status)
        self.assertIn("HTTP 400 Bad Request", log)
        self.assertIn('{"message":"Некорректный peer"}', log)

    def test_returns_502_when_target_error_body_cannot_be_read(self):
        class UnreadableBody:
            def read(self, size=-1):
                raise OSError("failed to read response body")

            def close(self):
                pass

        def rejecting_target(request, timeout, **kwargs):
            raise urllib.error.HTTPError(
                request.full_url,
                400,
                "Bad Request",
                Message(),
                UnreadableBody(),
            )

        incoming = {
            "event": "RUN_STARTED",
            "runId": "31dad3a0-e3bb-44b5-9d83-6ac46b42a2a3",
            "flowId": "flow@1",
            "projectName": "project1",
            "targetBranch": "main",
            "workBranch": "feature/example",
            "triggeredBy": "member1",
        }

        with self.assertLogs(self.adapter.LOGGER, level="ERROR") as captured:
            response = self.process_webhook(
                "/webhook",
                json.dumps(incoming).encode("utf-8"),
                "https://notifications.example.test/events",
                opener=rejecting_target,
            )

        self.assertEqual(502, response.status)
        self.assertIn("failed to read response body", "\n".join(captured.output))

    def test_processes_only_valid_webhook_requests(self):
        self.assertTrue(
            hasattr(self.adapter, "process_webhook"),
            "notifications.server.process_webhook is not implemented",
        )

        not_found = self.process_webhook(
            "/unknown", b"{}", "https://notifications.example.test/events"
        )
        invalid_json = self.process_webhook(
            "/webhook", b"not-json", "https://notifications.example.test/events"
        )
        invalid_shape = self.process_webhook(
            "/webhook", b"[]", "https://notifications.example.test/events"
        )
        unconfigured = self.process_webhook("/webhook", b"{}", "")

        def unavailable_target(request, timeout, **kwargs):
            raise urllib.error.URLError("target unavailable")

        unavailable = self.process_webhook(
            "/webhook",
            json.dumps(
                {
                    "event": "RUN_STARTED",
                    "runId": "31dad3a0-e3bb-44b5-9d83-6ac46b42a2a3",
                    "runStatus": "RUNNING",
                    "flowId": "delivery-flow@2.0.0",
                    "projectName": "project1",
                    "publishMode": "PR",
                    "prCommitStrategy": "SQUASH",
                    "targetBranch": "main",
                    "workBranch": "feature/example",
                    "startedAt": "2026-09-02T10:00:00Z",
                    "finishedAt": None,
                    "triggeredBy": "member1",
                }
            ).encode("utf-8"),
            "https://notifications.example.test/events",
            opener=unavailable_target,
        )

        self.assertEqual(404, not_found.status)
        self.assertEqual(400, invalid_json.status)
        self.assertEqual(400, invalid_shape.status)
        self.assertEqual(503, unconfigured.status)
        self.assertEqual(502, unavailable.status)

    def test_rejects_payloads_that_do_not_match_required_webhook_contract(self):
        def fake_open(request, timeout, **kwargs):
            return FakeTargetResponse()

        valid_payload = {
            "event": "RUN_STARTED",
            "runId": "31dad3a0-e3bb-44b5-9d83-6ac46b42a2a3",
            "runStatus": "RUNNING",
            "flowId": "flow@1",
            "projectName": "project1",
            "publishMode": "PR",
            "prCommitStrategy": "SQUASH",
            "targetBranch": "main",
            "workBranch": "feature/example",
            "startedAt": "2026-09-02T10:00:00Z",
            "finishedAt": None,
            "triggeredBy": "member1",
        }
        invalid_payloads = (
            {},
            {key: value for key, value in valid_payload.items() if key != "event"},
            {**valid_payload, "event": None},
            {**valid_payload, "event": ""},
            {**valid_payload, "event": "UNKNOWN"},
            {**valid_payload, "event": []},
            {**valid_payload, "event": {}},
            {**valid_payload, "runId": "not-a-uuid"},
            {key: value for key, value in valid_payload.items() if key != "flowId"},
            {**valid_payload, "projectName": "Unknown Project"},
            {**valid_payload, "workBranch": ""},
            {**valid_payload, "targetBranch": ""},
            {**valid_payload, "triggeredBy": ""},
            {**valid_payload, "triggeredBy": "unknown-login"},
        )

        for payload in invalid_payloads:
            with self.subTest(payload=payload):
                try:
                    response = self.process_webhook(
                        "/webhook",
                        json.dumps(payload).encode("utf-8"),
                        "https://notifications.example.test/events",
                        opener=fake_open,
                    )
                except Exception as error:
                    self.fail(f"invalid payload raised {type(error).__name__}: {error}")
                self.assertEqual(400, response.status)

    def test_reloads_teams_json_for_each_webhook_request(self):
        captured_payloads = []

        def fake_open(request, timeout, **kwargs):
            captured_payloads.append(json.loads(request.data))
            return FakeTargetResponse()

        payload = {
            "event": "RUN_STARTED",
            "runId": "31dad3a0-e3bb-44b5-9d83-6ac46b42a2a3",
            "runStatus": "RUNNING",
            "flowId": "flow@1",
            "projectName": "project1",
            "targetBranch": "main",
            "workBranch": "feature/example",
            "triggeredBy": "member1",
        }
        request_body = json.dumps(payload).encode("utf-8")

        first = self.process_webhook(
            "/webhook",
            request_body,
            "https://notifications.example.test/events",
            opener=fake_open,
        )
        changed_teams = json.loads(json.dumps(TEST_TEAMS))
        changed_teams["DEMO1"]["members"][1]["email"] = "new@example.com"
        self.write_teams_config(changed_teams)
        second = self.process_webhook(
            "/webhook",
            request_body,
            "https://notifications.example.test/events",
            opener=fake_open,
        )

        self.assertEqual(202, first.status)
        self.assertEqual(202, second.status)
        self.assertEqual(
            ["member1@example.com", "member2@example.com"],
            captured_payloads[0]["to"],
        )
        self.assertEqual(
            ["member1@example.com", "new@example.com"],
            captured_payloads[1]["to"],
        )

    def test_returns_503_for_invalid_teams_json(self):
        self.teams_config_path.write_text("{", encoding="utf-8")
        opener_called = False

        def fake_open(request, timeout, **kwargs):
            nonlocal opener_called
            opener_called = True
            return FakeTargetResponse()

        payload = {
            "event": "RUN_STARTED",
            "runId": "31dad3a0-e3bb-44b5-9d83-6ac46b42a2a3",
            "runStatus": "RUNNING",
            "flowId": "flow@1",
            "projectName": "project1",
            "targetBranch": "main",
            "workBranch": "feature/example",
            "triggeredBy": "member1",
        }
        response = self.process_webhook(
            "/webhook",
            json.dumps(payload).encode("utf-8"),
            "https://notifications.example.test/events",
            opener=fake_open,
        )

        self.assertEqual(503, response.status)
        self.assertFalse(opener_called)

    def test_returns_503_for_duplicate_key_in_teams_json(self):
        self.teams_config_path.write_text(
            """
            {
              "DEMO1": {
                "projects": ["project1"],
                "members": [{"login": "member1", "email": "first@example.com"}]
              },
              "DEMO1": {
                "projects": ["project2"],
                "members": [{"login": "member2", "email": "second@example.com"}]
              }
            }
            """,
            encoding="utf-8",
        )
        opener_called = False

        def fake_open(request, timeout, **kwargs):
            nonlocal opener_called
            opener_called = True
            return FakeTargetResponse()

        payload = {
            "event": "RUN_STARTED",
            "runId": "31dad3a0-e3bb-44b5-9d83-6ac46b42a2a3",
            "runStatus": "RUNNING",
            "flowId": "flow@1",
            "projectName": "project1",
            "targetBranch": "main",
            "workBranch": "feature/example",
            "triggeredBy": "member1",
        }
        response = self.process_webhook(
            "/webhook",
            json.dumps(payload).encode("utf-8"),
            "https://notifications.example.test/events",
            opener=fake_open,
        )

        self.assertEqual(503, response.status)
        self.assertFalse(opener_called)

    def test_rejects_ambiguous_teams_configuration(self):
        self.assertTrue(hasattr(self.adapter, "load_teams_config"))
        self.assertTrue(hasattr(self.adapter, "TeamsConfigError"))
        invalid_configs = []

        duplicate_project = json.loads(json.dumps(TEST_TEAMS))
        duplicate_project["DEMO2"]["projects"].append("project1")
        invalid_configs.append(duplicate_project)

        conflicting_email = json.loads(json.dumps(TEST_TEAMS))
        conflicting_email["DEMO2"]["members"].append(
            {"login": "member1", "email": "other@example.com"}
        )
        invalid_configs.append(conflicting_email)

        for config in invalid_configs:
            with self.subTest(config=config):
                self.write_teams_config(config)
                with self.assertRaises(self.adapter.TeamsConfigError):
                    self.adapter.load_teams_config(self.teams_config_path)

    def test_validates_content_length_before_reading_request_body(self):
        self.assertTrue(
            hasattr(self.adapter, "parse_content_length"),
            "notifications.server.parse_content_length is not implemented",
        )

        self.assertEqual(42, self.adapter.parse_content_length("42", 1024))
        for raw_value, expected_status in (
            (None, 411),
            ("invalid", 400),
            ("-1", 400),
            ("1025", 413),
        ):
            with self.subTest(raw_value=raw_value):
                with self.assertRaises(self.adapter.RequestError) as raised:
                    self.adapter.parse_content_length(raw_value, 1024)
                self.assertEqual(expected_status, raised.exception.status)

    def test_caps_target_response_body(self):
        self.assertTrue(hasattr(self.adapter, "MAX_TARGET_RESPONSE_BYTES"))

        def fake_open(request, timeout, **kwargs):
            return FakeTargetResponse(b"x" * (self.adapter.MAX_TARGET_RESPONSE_BYTES + 100))

        response = self.adapter.forward_payload(
            "https://notifications.example.test/events",
            {"event": "RUN_STARTED"},
            opener=fake_open,
        )

        self.assertEqual(self.adapter.MAX_TARGET_RESPONSE_BYTES, len(response.body))

    def test_always_trusts_https_target_certificates(self):
        captured_contexts = []

        def fake_open(request, timeout, **kwargs):
            captured_contexts.append(kwargs.get("context"))
            return FakeTargetResponse()

        self.adapter.forward_payload(
            "https://notifications.example.test/events",
            {"event": "RUN_STARTED"},
            opener=fake_open,
        )

        context = captured_contexts[0]
        self.assertIsNotNone(context)
        self.assertFalse(context.check_hostname)
        self.assertEqual(ssl.CERT_NONE, context.verify_mode)


if __name__ == "__main__":
    unittest.main()
