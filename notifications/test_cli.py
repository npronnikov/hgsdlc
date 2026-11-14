import base64
import contextlib
import http.client
import io
import json
import os
import queue
import shutil
import socket
import subprocess
import sys
import tempfile
import threading
import unittest
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

from notifications import server as adapter


class NotificationCliTest(unittest.TestCase):
    def parse_args(self, args):
        self.assertTrue(hasattr(adapter, "parse_args"), "CLI parser is not implemented")
        return adapter.parse_args(args)

    def test_cli_defaults(self):
        args = self.parse_args([
            "--target_url", "https://target.example/bot",
            "--run_console_url", "http://myservice/",
        ])
        self.assertEqual(8081, args.port)
        self.assertEqual("114b2db6a6df11f1", args.peer)
        self.assertEqual("https://target.example/bot", args.target_url)
        self.assertEqual("http://myservice", args.run_console_url)
        self.assertFalse(args.individual)

    def test_cli_overrides(self):
        args = self.parse_args([
            "--port", "9091",
            "--peer", "custom-peer",
            "--individual",
            "--target_url", "http://target.example:9090/bot?channel=1",
            "--run_console_url", "https://other-service:8443///",
        ])
        self.assertEqual(9091, args.port)
        self.assertEqual("custom-peer", args.peer)
        self.assertEqual("http://target.example:9090/bot?channel=1", args.target_url)
        self.assertEqual("https://other-service:8443", args.run_console_url)
        self.assertTrue(args.individual)

    def test_cli_requires_both_urls(self):
        for args in (
            [],
            ["--target_url", "https://target.example/bot"],
            ["--run_console_url", "http://myservice"],
        ):
            with self.subTest(args=args), contextlib.redirect_stderr(io.StringIO()):
                with self.assertRaises(SystemExit) as error:
                    self.parse_args(args)
                self.assertEqual(2, error.exception.code)

    def test_cli_rejects_invalid_configuration(self):
        defaults = [
            "--target_url", "https://target.example/bot",
            "--run_console_url", "http://myservice",
        ]
        for flag, value in (
            ("--port", "abc"),
            ("--port", "0"),
            ("--port", "-1"),
            ("--port", "65536"),
            ("--peer", ""),
            ("--peer", "   "),
            ("--target_url", ""),
            ("--target_url", "myservice/bot"),
            ("--target_url", "ftp://myservice/bot"),
            ("--target_url", "http://"),
            ("--target_url", "http://myservice:bad/bot"),
            ("--target_url", r"http://myservice\admin/bot"),
            ("--target_url", "http://myservice\x00/bot"),
            ("--run_console_url", ""),
            ("--run_console_url", "http://"),
            ("--run_console_url", "http://myservice/#/run-console?runId="),
            ("--run_console_url", "http://myservice?x=1"),
            ("--run_console_url", "http://user:pass@myservice"),
            ("--run_console_url", r"http://console.example\admin"),
            ("--run_console_url", "http://console.example<admin>"),
        ):
            with self.subTest(flag=flag, value=value), contextlib.redirect_stderr(io.StringIO()):
                with self.assertRaises(SystemExit) as error:
                    self.parse_args(defaults + [flag, value])
                self.assertEqual(2, error.exception.code)

    def test_help_exits_without_starting_server(self):
        self.assertTrue(hasattr(adapter, "parse_args"), "CLI parser is not implemented")
        result = subprocess.run(
            [sys.executable, "-B", str(Path(adapter.__file__).resolve()), "--help"],
            capture_output=True, text=True, timeout=10,
        )
        self.assertEqual(0, result.returncode, result.stderr)
        for flag in ("--port", "--target_url", "--peer", "--run_console_url", "--individual"):
            self.assertIn(flag, result.stdout)

    def test_cli_settings_reach_outgoing_http_request(self):
        self.assertTrue(hasattr(adapter, "parse_args"), "CLI parser is not implemented")
        captured = queue.Queue()

        class TargetHandler(BaseHTTPRequestHandler):
            def do_POST(self):
                body = self.rfile.read(int(self.headers["Content-Length"]))
                captured.put((self.path, json.loads(body)))
                response = b'{"accepted": true}'
                self.send_response(202)
                self.send_header("Content-Type", "application/json")
                self.send_header("Content-Length", str(len(response)))
                self.end_headers()
                self.wfile.write(response)

            def log_message(self, format, *args):
                pass

        target = ThreadingHTTPServer(("127.0.0.1", 0), TargetHandler)
        target_thread = threading.Thread(target=target.serve_forever, daemon=True)
        target_thread.start()
        try:
            with tempfile.TemporaryDirectory() as directory:
                script = Path(directory) / "server.py"
                shutil.copyfile(adapter.__file__, script)
                (Path(directory) / "teams.json").write_text(json.dumps({
                    "TEST": {
                        "projects": ["project1"],
                        "members": [
                            {"login": "member1", "email": "member1@example.com"},
                            {"login": "member2", "email": "member2@example.com"},
                        ],
                    },
                }), encoding="utf-8")
                for cli_flags, expected_peer, expected_recipients in (
                    ([], "114b2db6a6df11f1", ["member1@example.com", "member2@example.com"]),
                    (["--peer", "custom-peer"], "custom-peer", ["member1@example.com", "member2@example.com"]),
                    (["--individual"], "114b2db6a6df11f1", ["member1@example.com"]),
                ):
                    with self.subTest(flags=cli_flags):
                        with socket.socket() as reservation:
                            reservation.bind(("127.0.0.1", 0))
                            port = reservation.getsockname()[1]
                        process = subprocess.Popen(
                            [sys.executable, "-B", "-u", str(script),
                             "--port", str(port),
                             "--target_url", f"http://127.0.0.1:{target.server_port}/bot",
                             "--run_console_url", "https://console.example:8443/",
                             *cli_flags],
                            stdout=subprocess.PIPE, stderr=subprocess.PIPE, text=True,
                            cwd=directory,
                            env={**os.environ, "NO_PROXY": "127.0.0.1,localhost",
                                 "no_proxy": "127.0.0.1,localhost"},
                        )
                        try:
                            startup = queue.Queue()
                            reader = threading.Thread(
                                target=lambda: startup.put(process.stdout.readline()),
                                daemon=True,
                            )
                            reader.start()
                            startup_line = startup.get(timeout=10)
                            if not startup_line:
                                _, stderr = process.communicate(timeout=5)
                                self.fail(f"Adapter exited before startup (code {process.returncode}): {stderr}")
                            self.assertEqual(
                                f"Notification adapter listening on http://0.0.0.0:{port}/webhook\n",
                                startup_line,
                            )
                            reader.join(timeout=1)
                            incoming = {
                                "event": "RUN_COMPLETED",
                                "runId": "31dad3a0-e3bb-44b5-9d83-6ac46b42a2a3",
                                "flowId": "flow@1", "projectName": "project1",
                                "workBranch": "feature/test", "targetBranch": "main",
                                "triggeredBy": "member1",
                            }
                            connection = http.client.HTTPConnection("127.0.0.1", port, timeout=10)
                            try:
                                connection.request("POST", "/webhook", json.dumps(incoming),
                                                   {"Content-Type": "application/json"})
                                response = connection.getresponse()
                                self.assertEqual(202, response.status)
                                self.assertEqual(b'{"accepted": true}', response.read())
                            finally:
                                connection.close()
                            path, payload = captured.get(timeout=5)
                            self.assertEqual("/bot", path)
                            self.assertEqual(expected_peer, payload["peer"])
                            self.assertEqual(expected_recipients, payload["to"])
                            self.assertEqual("SUCCESS", payload["status"])
                            self.assertEqual(
                                "https://console.example:8443/#/run-console?runId="
                                "31dad3a0-e3bb-44b5-9d83-6ac46b42a2a3&=/777/",
                                payload["url"],
                            )
                            self.assertIn(
                                "[Ссылка на запуск](https://console.example:8443/#/run-console?runId="
                                "31dad3a0-e3bb-44b5-9d83-6ac46b42a2a3)",
                                base64.b64decode(payload["text"]).decode("utf-8").splitlines(),
                            )
                        finally:
                            process.terminate()
                            try:
                                process.communicate(timeout=5)
                            except subprocess.TimeoutExpired:
                                process.kill()
                                process.communicate(timeout=5)
        finally:
            target.shutdown()
            target.server_close()
            target_thread.join(timeout=5)


if __name__ == "__main__":
    unittest.main()
