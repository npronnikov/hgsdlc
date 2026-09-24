#!/usr/bin/env python3
"""Exercise the real run command with a PTY, HTTP fixtures and a fake Java runtime."""

import hashlib
import http.server
import io
import json
import os
from pathlib import Path
import pty
import select
import shutil
import signal
import subprocess
import tempfile
import threading
import time
import unittest
import zipfile


REPO = Path(__file__).resolve().parents[2]
NODE = shutil.which('node')


def jar_bytes(version):
  data = io.BytesIO()
  with zipfile.ZipFile(data, 'w') as jar:
    jar.writestr('META-INF/MANIFEST.MF', '\r\n'.join([
      'Implementation-Title: human-guided-sdlc',
      f'Implementation-Version: {version}',
      'Main-Class: org.springframework.boot.loader.launch.JarLauncher',
      'Spring-Boot-Classes: BOOT-INF/classes/', '', '',
    ]))
    jar.writestr('org/springframework/boot/loader/launch/JarLauncher.class', b'fixture')
  return data.getvalue()


class RunVersionSelectionTest(unittest.TestCase):
  def setUp(self):
    self.temp = tempfile.TemporaryDirectory(prefix='hgsdlc-run-test-')
    self.addCleanup(self.temp.cleanup)
    self.home = Path(self.temp.name)
    self.requests = []
    self.metadata_status = 200
    self.payload = jar_bytes('2.0.0')
    fixture = self

    class Handler(http.server.BaseHTTPRequestHandler):
      def do_GET(self):
        fixture.requests.append(self.path)
        status = 200
        if self.path.endswith('maven-metadata.xml'):
          status = fixture.metadata_status
          payload = b'<metadata><release>2.0.0</release></metadata>'
        elif self.path.endswith('.sha256'):
          payload = hashlib.sha256(fixture.payload).hexdigest().encode()
        else:
          payload = fixture.payload
        self.send_response(status)
        self.send_header('Content-Length', str(len(payload)))
        self.end_headers()
        self.wfile.write(payload)

      def log_message(self, *_args):
        pass

    server = http.server.ThreadingHTTPServer(('127.0.0.1', 0), Handler)
    thread = threading.Thread(target=server.serve_forever, daemon=True)
    thread.start()
    self.addCleanup(server.server_close)
    self.addCleanup(server.shutdown)
    self.url = f'http://127.0.0.1:{server.server_port}'
    self.runner = self.home / 'run.js'
    self.runner.write_text(
      f"const {{ main }} = require({json.dumps(str(REPO / 'cli/npm/hgsdlc-cli/lib/main'))});\n"
      f"main(process.argv, {{ embeddedBaseUrl: {json.dumps(self.url)} }})"
      ".catch(error => { console.error(error.message); process.exitCode = 1; });\n"
    )
    # The fake runtime records the selected JAR and serves the same health endpoint
    # as the real application, allowing run to complete successfully.
    java = self.home / 'bin/java'
    java.parent.mkdir()
    java.write_text(f'#!{NODE}\n' + """
const fs = require('fs');
const path = require('path');
const http = require('http');
if (process.argv.includes('-version')) {
  console.error('openjdk version "21.0.2"');
} else {
  fs.writeFileSync(path.join(process.env.HOME, 'launched.json'), JSON.stringify({
    jar: process.argv[3], pid: process.pid,
  }));
  http.createServer((_req, res) => {
    res.setHeader('Content-Type', 'application/json');
    res.end('{"status":"UP"}');
  }).listen(Number(process.env.SERVER_PORT), '127.0.0.1');
}
""")
    java.chmod(0o755)
    self.env = {**os.environ, 'HOME': str(self.home),
                'PATH': f'{java.parent}:{os.environ["PATH"]}'}
    import socket
    with socket.socket() as sock:
      sock.bind(('127.0.0.1', 0))
      self.port = str(sock.getsockname()[1])
    self.addCleanup(self.stop_app)

  def stop_app(self):
    marker = self.home / 'launched.json'
    if marker.exists():
      pid = json.loads(marker.read_text())['pid']
      try:
        os.kill(pid, signal.SIGTERM)
      except ProcessLookupError:
        pass

  def cache(self, version='1.0.0', corrupt=False):
    target = self.home / f'.hgsdlc/jars/human-guided-sdlc-{version}.jar'
    target.parent.mkdir(parents=True, exist_ok=True)
    payload = b'corrupt' if corrupt else jar_bytes(version)
    target.write_bytes(payload)
    Path(str(target) + '.sha256').write_text(hashlib.sha256(payload).hexdigest())

  def run_cli(self, answer=None, tty=False, redirected=False, version=None):
    command = [NODE, str(self.runner), 'run', '--port', self.port]
    if version:
      command += ['--version', version]
    master = slave = None
    if tty or redirected:
      master, slave = pty.openpty()
    process = subprocess.Popen(command, env=self.env,
      stdin=slave if slave is not None else subprocess.PIPE,
      stdout=slave if tty else subprocess.PIPE,
      stderr=slave if tty else subprocess.STDOUT)
    if slave is not None:
      os.close(slave)
    output = b''
    sent = False
    dismissed = False
    descriptor = master if tty else process.stdout.fileno()
    deadline = time.monotonic() + 10
    try:
      while time.monotonic() < deadline:
        ready, _, _ = select.select([descriptor], [], [], 0.05)
        if ready:
          try:
            chunk = os.read(descriptor, 65536)
          except OSError:
            chunk = b''
          output += chunk
          if tty and not sent and 'Да / Нет [Нет]:'.encode() in output:
            self.assertIsNotNone(answer, output.decode())
            os.write(master, answer)
            sent = True
          # run tails logs after healthy startup in a terminal; dismiss that UI.
          if tty and not dismissed and b'Press any key' in output:
            os.write(master, b' ')
            dismissed = True
          if not chunk and process.poll() is not None:
            break
        if process.poll() is not None and not ready:
          break
      self.assertIsNotNone(process.poll(), 'run waited for input or hung:\n' + output.decode())
      return process.returncode, output.decode()
    finally:
      if process.poll() is None:
        process.kill()
      process.wait(timeout=5)
      if process.stdin:
        process.stdin.close()
      if process.stdout:
        process.stdout.close()
      if master is not None:
        os.close(master)

  def assert_launched(self, version):
    marker = json.loads((self.home / 'launched.json').read_text())
    self.assertTrue(marker['jar'].endswith(f'human-guided-sdlc-{version}.jar'), marker)

  def test_yes_downloads_and_launches_new_version(self):
    self.cache()
    code, output = self.run_cli(tty=True, answer='да\n'.encode())
    self.assertEqual(code, 0, output)
    self.assert_launched('2.0.0')
    self.assertEqual(len(self.requests), 3)

  def test_no_and_enter_launch_local(self):
    for answer in ['нет\n'.encode(), b'\n']:
      with self.subTest(answer=answer):
        self.cache()
        code, output = self.run_cli(tty=True, answer=answer)
        self.assertEqual(code, 0, output)
        self.assert_launched('1.0.0')
        self.stop_app()
        # Remove stale process metadata between independent run invocations.
        (self.home / '.hgsdlc/hgsdlc.pid').unlink(missing_ok=True)
    self.assertTrue(all(url.endswith('maven-metadata.xml') for url in self.requests))

  def test_ctrl_c_and_eof_cancel_without_launch(self):
    self.cache()
    for answer in [b'\x03', b'\x04']:
      with self.subTest(answer=answer):
        code, output = self.run_cli(tty=True, answer=answer)
        self.assertNotEqual(code, 0, output)
        self.assertIn('Запуск отменён', output)
        self.assertFalse((self.home / 'launched.json').exists())
    self.assertEqual(len(self.requests), 2)

  def test_noninteractive_open_stdin_uses_local(self):
    self.cache()
    code, output = self.run_cli(version='latest')
    self.assertEqual(code, 0, output)
    self.assertIn('интерактивном терминале', output)
    self.assert_launched('1.0.0')
    self.assertEqual(len(self.requests), 1)

  def test_redirected_stdout_does_not_prompt(self):
    self.cache()
    code, output = self.run_cli(redirected=True)
    self.assertEqual(code, 0, output)
    self.assert_launched('1.0.0')
    self.assertNotIn('Да / Нет', output)

  def test_first_install_without_tty_downloads_automatically(self):
    code, output = self.run_cli()
    self.assertEqual(code, 0, output)
    self.assert_launched('2.0.0')

  def test_first_install_with_tty_downloads_automatically(self):
    code, output = self.run_cli(tty=True)
    self.assertEqual(code, 0, output)
    self.assert_launched('2.0.0')
    self.assertNotIn('Да / Нет', output)

  def test_server_failure_launches_local(self):
    self.cache()
    self.metadata_status = 503
    code, output = self.run_cli()
    self.assertEqual(code, 0, output)
    self.assertIn('Не удалось проверить обновления', output)
    self.assert_launched('1.0.0')

  def test_server_failure_without_valid_cache_is_readable(self):
    self.metadata_status = 503
    for corrupt in [False, True]:
      with self.subTest(corrupt=corrupt):
        if corrupt:
          self.cache(corrupt=True)
        code, output = self.run_cli()
        self.assertNotEqual(code, 0)
        self.assertIn('локальная версия отсутствует', output)
        self.assertIn('повторите hgsdlc run', output)
        self.assertFalse((self.home / 'launched.json').exists())


if __name__ == '__main__':
  unittest.main(verbosity=2)
