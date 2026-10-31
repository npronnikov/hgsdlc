#!/usr/bin/env bash
set -euo pipefail

REPO_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
SERVER="$REPO_ROOT/cli/server.py"
TMP_ROOT="$(mktemp -d)"

cleanup() {
  if [[ -n "${GIGACODE_SERVER_PID:-}" ]]; then
    kill "$GIGACODE_SERVER_PID" 2>/dev/null || true
    wait "$GIGACODE_SERVER_PID" 2>/dev/null || true
  fi
  if [[ -n "${DYNAMIC_SERVER_PID:-}" ]]; then
    kill "$DYNAMIC_SERVER_PID" 2>/dev/null || true
    wait "$DYNAMIC_SERVER_PID" 2>/dev/null || true
  fi
  if [[ -n "${DEFAULT_SERVER_PID:-}" ]]; then
    kill "$DEFAULT_SERVER_PID" 2>/dev/null || true
    wait "$DEFAULT_SERVER_PID" 2>/dev/null || true
  fi
  if [[ -n "${SERVER_PID:-}" ]]; then
    kill "$SERVER_PID" 2>/dev/null || true
    wait "$SERVER_PID" 2>/dev/null || true
  fi
  rm -rf "$TMP_ROOT"
}
trap cleanup EXIT

fail() {
  echo "FAIL: $*" >&2
  exit 1
}

assert_contains() {
  local haystack="$1"
  local needle="$2"
  [[ "$haystack" == *"$needle"* ]] || fail "expected output to contain: $needle"
}

wait_file_contains() {
  local file="$1"
  local needle="$2"
  for _ in {1..50}; do
    if [[ -f "$file" ]] && grep -Fq "$needle" "$file"; then
      return 0
    fi
    sleep 0.1
  done
  fail "expected $file to contain: $needle"
}

assert_not_contains() {
  local haystack="$1"
  local needle="$2"
  [[ "$haystack" != *"$needle"* ]] || fail "expected output not to contain: $needle"
}

assert_before() {
  local haystack="$1"
  local first="$2"
  local second="$3"
  python3 -c 'import sys
content = sys.stdin.read()
first, second = sys.argv[1], sys.argv[2]
first_index = content.find(first)
second_index = content.find(second)
if first_index == -1 or second_index == -1 or first_index >= second_index:
    raise SystemExit(1)' "$first" "$second" <<<"$haystack"
  local status=$?
  [[ "$status" -eq 0 ]] || fail "expected '$first' to appear before '$second'"
}

fetch() {
  python3 - "$1" <<'PY'
import sys
from urllib.request import urlopen

with urlopen(sys.argv[1], timeout=5) as response:
    sys.stdout.buffer.write(response.read())
PY
}

fetch_status() {
  python3 - "$1" <<'PY'
import sys
from urllib.error import HTTPError
from urllib.request import urlopen

try:
    with urlopen(sys.argv[1], timeout=5) as response:
        print(response.status)
except HTTPError as error:
    print(error.code)
PY
}

fetch_hex_prefix() {
  python3 - "$1" "$2" <<'PY'
import sys
from urllib.request import urlopen

with urlopen(sys.argv[1], timeout=5) as response:
    sys.stdout.write(response.read(int(sys.argv[2])).hex())
PY
}

fetch_forwarded() {
  python3 - "$1" "$2" "$3" <<'PY'
import sys
from urllib.request import Request, urlopen

request = Request(sys.argv[1], headers={
    "Host": sys.argv[2],
    "X-Forwarded-Proto": sys.argv[3],
})
with urlopen(request, timeout=5) as response:
    sys.stdout.buffer.write(response.read())
PY
}

file_hex_prefix() {
  python3 - "$1" "$2" <<'PY'
import sys

with open(sys.argv[1], "rb") as handle:
    sys.stdout.write(handle.read(int(sys.argv[2])).hex())
PY
}

sha256_file() {
  python3 - "$1" <<'PY'
import hashlib
import sys

with open(sys.argv[1], "rb") as handle:
    print(hashlib.sha256(handle.read()).hexdigest())
PY
}

create_fixture_jar() {
  python3 - "$1" "$2" <<'PY'
import sys
import zipfile

target, version = sys.argv[1], sys.argv[2]
manifest = f"""Manifest-Version: 1.0\r
Main-Class: org.springframework.boot.loader.launch.JarLauncher\r
Start-Class: ru.hgd.sdlc.bootstrap.HgdSdlcApplication\r
Spring-Boot-Version: 3.3.0\r
Spring-Boot-Classes: BOOT-INF/classes/\r
Spring-Boot-Lib: BOOT-INF/lib/\r
Implementation-Title: human-guided-sdlc\r
Implementation-Version: {version}\r
\r
"""
with zipfile.ZipFile(target, "w") as jar:
    jar.writestr("META-INF/MANIFEST.MF", manifest)
    jar.writestr("org/springframework/boot/loader/launch/JarLauncher.class", b"fixture")
    jar.writestr("BOOT-INF/classes/ru/hgd/sdlc/bootstrap/HgdSdlcApplication.class", b"fixture")
PY
}

extract_tgz_url() {
  python3 - "$1" "$2" <<'PY'
import sys
import tarfile
from urllib.request import urlopen

with urlopen(sys.argv[1], timeout=5) as response:
    archive = response.read()

target = sys.argv[2]
with open(f"{target}/archive.tar.gz", "wb") as handle:
    handle.write(archive)
with tarfile.open(f"{target}/archive.tar.gz", "r:gz") as tar:
    tar.extractall(target)
PY
}

free_port() {
  python3 - <<'PY'
import socket

with socket.socket() as sock:
    sock.bind(("127.0.0.1", 0))
    print(sock.getsockname()[1])
PY
}

real_gigacode_dir="$TMP_ROOT/real-gigacode-server"
mkdir -p "$real_gigacode_dir" "$TMP_ROOT/gigacode-source"
cp "$SERVER" "$real_gigacode_dir/server.py"
cp "$REPO_ROOT/cli/index.html" "$real_gigacode_dir/index.html"
cp -R "$REPO_ROOT/cli/npm" "$real_gigacode_dir/npm"
mkdir -p "$real_gigacode_dir/dist"
create_fixture_jar "$real_gigacode_dir/dist/backend-with-any-name.jar" "0.0.1-SNAPSHOT"
cat > "$TMP_ROOT/gigacode-source/cli.js" <<'EOF'
#!/usr/bin/env node
if (process.argv.includes("--version") || process.argv.includes("-v")) {
  console.error("server must not execute cli.js to discover version");
  process.exit(42);
}
console.log("gigacode fixture");
EOF
# Run real processes without --test or a terminal, independently of the repo dist contents.
python3 - "$real_gigacode_dir" "$TMP_ROOT" <<'PYTEST'
import contextlib
import hashlib
import importlib.util
import io
import json
from pathlib import Path
import shutil
import subprocess
import sys
import tarfile
import time
from unittest.mock import patch
from urllib.error import HTTPError
from urllib.request import urlopen

fixture, temp_root = map(Path, sys.argv[1:])


def fetch(url):
    try:
        with urlopen(url, timeout=3) as response:
            return response.status, response.read()
    except HTTPError as error:
        return error.code, error.read()


@contextlib.contextmanager
def running(directory, arguments, log_name):
    with (directory / f"{log_name}.out").open("w+") as stdout, (directory / f"{log_name}.err").open("w+") as stderr:
        process = subprocess.Popen(
            [sys.executable, str(directory / "server.py"), "--host", "127.0.0.1", "--port", "0", *arguments],
            cwd=temp_root, stdin=subprocess.DEVNULL, stdout=stdout, stderr=stderr,
        )
        try:
            base_url = None
            for _ in range(100):
                stdout.seek(0)
                lines = stdout.read().splitlines()
                for line in lines:
                    if line.startswith("Serving hgsdlc CLI server on "):
                        base_url = line.split()[-1]
                if base_url:
                    break
                if process.poll() is not None:
                    break
                time.sleep(0.05)
            stderr.seek(0)
            assert base_url, f"server failed to start: {stderr.read()}"
            assert fetch(base_url + "/cli/health") == (200, b"ok")
            yield base_url
        finally:
            process.terminate()
            try:
                process.wait(timeout=5)
            except subprocess.TimeoutExpired:
                process.kill()
                process.wait(timeout=5)


def assert_unavailable(base_url):
    for route in ("manifest.json", "download/universal/gigacode.tar.gz"):
        status, body = fetch(base_url + "/cli/gigacode/" + route)
        assert status == 404, (route, status)
        assert b"GigaCode distribution is unavailable: cli.js not found" in body
    assert fetch(base_url + "/cli/health") == (200, b"ok")


def assert_archive(base_url):
    status, body = fetch(base_url + "/cli/gigacode/manifest.json")
    assert status == 200
    asset = json.loads(body)["assets"]["universal"]
    status, payload = fetch(asset["url"])
    assert status == 200
    assert hashlib.sha256(payload).hexdigest() == asset["sha256"]
    with tarfile.open(fileobj=io.BytesIO(payload), mode="r:gz") as archive:
        assert "cli.js" in archive.getnames()


for case in ("default", "missing-file", "missing-directory", "empty-directory", "relative-file"):
    directory = temp_root / case
    shutil.copytree(fixture, directory)
    source = directory / "custom-gigacode"
    args = []
    if case == "default":
        source = directory / "dist" / "gigacode"
    elif case == "missing-file":
        args = ["--cli-js", str(source / "cli.js")]
    elif case == "relative-file":
        args = ["--cli-js", str((source / "cli.js").relative_to(temp_root))]
    else:
        args = ["--cli-js", str(source)]
        if case == "empty-directory":
            source.mkdir()
    with running(directory, args, "missing") as base_url:
        warning = (directory / "missing.err").read_text()
        assert warning.count("[WARN]") == 1, warning
        assert f"cli.js not found: {(source / 'cli.js').resolve()};" in warning, warning
        assert "GigaCode distribution is unavailable" in warning
        assert "restart the server" in warning
        output = (directory / "missing.out").read_text()
        assert "Serving gigacode" not in output
        assert "Serving stub gigacode" not in output
        assert_unavailable(base_url)
        status, landing = fetch(base_url + "/")
        assert status == 200 and b"SDLC Platform" in landing
        status, manifest = fetch(base_url + "/cli/manifest.json")
        assert status == 200
        cli = json.loads(manifest)
        status, package = fetch(cli["tarballUrl"])
        assert status == 200 and hashlib.sha256(package).hexdigest() == cli["sha256"]
        with tarfile.open(fileobj=io.BytesIO(package), mode="r:gz") as archive:
            assert "package/bin/hgsdlc.js" in archive.getnames()
        repository = base_url + "/cli/repository/hgsdlc/ru/hgd/human-guided-sdlc"
        status, metadata = fetch(repository + "/maven-metadata.xml")
        assert status == 200 and b"<release>0.0.1-SNAPSHOT</release>" in metadata
        jar_url = repository + "/0.0.1-SNAPSHOT/human-guided-sdlc-0.0.1-SNAPSHOT.jar"
        status, jar = fetch(jar_url)
        assert status == 200 and jar == (directory / "dist/backend-with-any-name.jar").read_bytes()
        assert fetch(jar_url + ".sha256") == (200, hashlib.sha256(jar).hexdigest().encode())
        if case == "default":
            source.mkdir(parents=True)
            (source / "cli.js").write_text("console.log('newly installed');")
            assert_unavailable(base_url)
    if case == "default":
        with running(directory, args, "restarted") as base_url:
            assert_archive(base_url)
            assert "[WARN]" not in (directory / "restarted.err").read_text()
    print(f"missing GigaCode scenario passed: {case}")

# A missing file during packaging is fatal, unlike a missing entrypoint at startup.
spec = importlib.util.spec_from_file_location("distribution_server", fixture / "server.py")
server = importlib.util.module_from_spec(spec)
sys.modules[spec.name] = server
spec.loader.exec_module(server)
cli_js = temp_root / "gigacode-source" / "cli.js"
assert cli_js.is_file()
for error_type in (FileNotFoundError, PermissionError):
    stderr = io.StringIO()
    with patch.object(sys, "argv", ["server.py", "--cli-js", str(cli_js)]), \
         patch.object(Path, "read_bytes", side_effect=error_type("injected read failure")), \
         patch.object(server, "DistributionServer") as http_server, \
         contextlib.redirect_stderr(stderr):
        try:
            server.main()
        except SystemExit as error:
            assert "gigacode packaging failed" in str(error)
            assert "injected read failure" in str(error)
        else:
            raise AssertionError("packaging failure must stop startup")
        http_server.assert_not_called()
        assert "[WARN]" not in stderr.getvalue()
print("GigaCode packaging failure scenarios passed")
PYTEST

mkdir -p "$TMP_ROOT/gigacode-source/chunks"
printf '%s\n' 'additional GigaCode asset' > "$TMP_ROOT/gigacode-source/chunks/runtime.js"
gigacode_port="$(free_port)"
gigacode_base_url="http://127.0.0.1:$gigacode_port"
python3 "$real_gigacode_dir/server.py" \
  --host 127.0.0.1 \
  --port "$gigacode_port" \
  --cli-js "$TMP_ROOT/gigacode-source/cli.js" > "$TMP_ROOT/gigacode-server.log" 2>&1 &
GIGACODE_SERVER_PID="$!"
for _ in {1..50}; do
  if gigacode_health_output="$(fetch "$gigacode_base_url/cli/health" 2>/dev/null)"; then
    break
  fi
  sleep 0.1
done
[[ "${gigacode_health_output:-}" == "ok" ]] || fail "gigacode server did not become healthy; log: $(cat "$TMP_ROOT/gigacode-server.log" 2>/dev/null || true)"
real_gigacode_manifest="$(fetch "$gigacode_base_url/cli/gigacode/manifest.json")"
assert_not_contains "$real_gigacode_manifest" "\"version\""
assert_contains "$real_gigacode_manifest" "\"universal\""
real_gigacode_extract="$TMP_ROOT/real-gigacode-extract"
mkdir -p "$real_gigacode_extract"
extract_tgz_url "$gigacode_base_url/cli/gigacode/download/universal/gigacode.tar.gz" "$real_gigacode_extract"
[[ -f "$real_gigacode_extract/cli.js" ]] || fail "expected gigacode archive to contain cli.js"
assert_contains "$(cat "$real_gigacode_extract/chunks/runtime.js")" "additional GigaCode asset"
assert_contains "$real_gigacode_manifest" "$(sha256_file "$real_gigacode_extract/archive.tar.gz")"
assert_not_contains "$(cat "$TMP_ROOT/gigacode-server.log")" "[WARN]"
assert_contains "$(cat "$real_gigacode_extract/cli.js")" "server must not execute cli.js"
kill "$GIGACODE_SERVER_PID" 2>/dev/null || true
wait "$GIGACODE_SERVER_PID" 2>/dev/null || true
unset GIGACODE_SERVER_PID

dynamic_dir="$TMP_ROOT/dynamic-server"
mkdir -p "$dynamic_dir"
cp "$SERVER" "$dynamic_dir/server.py"
dynamic_port="$(free_port)"
dynamic_base_url="http://127.0.0.1:$dynamic_port"
dynamic_server_log="$TMP_ROOT/dynamic-server.log"
(
  cd "$TMP_ROOT"
  exec python3 "$dynamic_dir/server.py" \
    --host 127.0.0.1 \
    --port "$dynamic_port" \
    --test
) > "$dynamic_server_log" 2>&1 &
DYNAMIC_SERVER_PID="$!"

for _ in {1..50}; do
  if dynamic_health_output="$(fetch "$dynamic_base_url/cli/health" 2>/dev/null)"; then
    break
  fi
  sleep 0.1
done
[[ "${dynamic_health_output:-}" == "ok" ]] || fail "dynamic server did not become healthy; log: $(cat "$dynamic_server_log" 2>/dev/null || true)"

dynamic_metadata_url="$dynamic_base_url/cli/repository/hgsdlc/ru/hgd/human-guided-sdlc/maven-metadata.xml"
[[ "$(fetch_status "$dynamic_metadata_url")" == "404" ]] || fail "dynamic server must return 404 while no backend JAR exists"
mkdir -p "$dynamic_dir/dist"
create_fixture_jar "$dynamic_dir/dist/completely-arbitrary-file-name.bin" "7.8.9"
dynamic_metadata="$(fetch "$dynamic_metadata_url")"
assert_contains "$dynamic_metadata" "<release>7.8.9</release>"
dynamic_jar_url="$dynamic_base_url/cli/repository/hgsdlc/ru/hgd/human-guided-sdlc/7.8.9/human-guided-sdlc-7.8.9.jar"
dynamic_jar_magic="$(fetch_hex_prefix "$dynamic_jar_url" 4)"
[[ "$dynamic_jar_magic" == "504b0304" ]] || fail "dynamic server must serve newly discovered JAR, got magic $dynamic_jar_magic"
dynamic_checksum="$(fetch "$dynamic_jar_url.sha256")"
[[ "$dynamic_checksum" == "$(sha256_file "$dynamic_dir/dist/completely-arbitrary-file-name.bin")" ]] || fail "dynamic server must publish backend JAR sha256"

kill "$DYNAMIC_SERVER_PID" 2>/dev/null || true
wait "$DYNAMIC_SERVER_PID" 2>/dev/null || true
unset DYNAMIC_SERVER_PID

port="$(free_port)"
base_url="http://127.0.0.1:$port"
server_log="$TMP_ROOT/server.log"
full_server_dir="$TMP_ROOT/full-server"
mkdir -p "$full_server_dir/dist"
cp "$SERVER" "$full_server_dir/server.py"
cp "$REPO_ROOT/cli/index.html" "$full_server_dir/index.html"
cp -R "$REPO_ROOT/cli/npm" "$full_server_dir/npm"
create_fixture_jar "$full_server_dir/dist/app-release.jar" "7.8.9"
python3 "$full_server_dir/server.py" \
  --host 127.0.0.1 \
  --port "$port" \
  --test > "$server_log" 2>&1 &
SERVER_PID="$!"

for _ in {1..50}; do
  if health_output="$(fetch "$base_url/cli/health" 2>/dev/null)"; then
    break
  fi
  sleep 0.1
done
[[ "${health_output:-}" == "ok" ]] || fail "server did not become healthy; log: $(cat "$server_log" 2>/dev/null || true)"

landing_page="$TMP_ROOT/index.html"
fetch "$base_url/" > "$landing_page"

landing_html="$(cat "$landing_page")"
assert_contains "$landing_html" "SDLC Platform"
assert_contains "$landing_html" "data-theme=\"dark\""
assert_contains "$landing_html" "brand-mark logo-anim-fill"
assert_contains "$landing_html" "border-radius: 12px"
assert_contains "$landing_html" "font-size: 18px"
assert_not_contains "$landing_html" "href=\"/install.sh\""
assert_not_contains "$landing_html" "class=\"install-tabs\""
assert_not_contains "$landing_html" "data-install-tab"
assert_not_contains "$landing_html" "data-install-panel"
assert_contains "$landing_html" "class=\"bash-card\""
assert_contains "$landing_html" "border-radius: 12px"
assert_not_contains "$landing_html" "--bash-card-corner"
assert_not_contains "$landing_html" "clip-path: polygon("
assert_not_contains "$landing_html" ".bash-card::before"
assert_not_contains "$landing_html" "class=\"bash-label\""
assert_not_contains "$landing_html" "Рекомендуемый способ установки"
assert_not_contains "$landing_html" "Ручная установка"
assert_contains "$landing_html" "Скопируйте команду и выполните ее в терминале."
assert_not_contains "$landing_html" "Требования"
assert_not_contains "$landing_html" "# Установить HGSDLC CLI"
assert_contains "$landing_html" "настроит окружение для запуска CLI-сценариев"
assert_not_contains "$landing_html" "подключит клиент к серверу распространения артефактов"
assert_not_contains "$landing_html" "curl -fsSL /install.sh | bash"
assert_contains "$landing_html" "npm exec --yes --package=/cli/hgsdlc-cli-latest.tgz -- hgsdlc install"
assert_contains "$landing_html" "После установки автоматически запустится <strong>hgsdlc doctor</strong>"
assert_contains "$landing_html" "При необходимости установите gigacode командой <strong>hgsdlc setup</strong>"
assert_not_contains "$landing_html" "priority-label\">Рекомендуемый способ"
assert_not_contains "$landing_html" "Скачать install.sh"
assert_not_contains "$landing_html" "class=\"manual-steps\""
assert_not_contains "$landing_html" "Скачайте install.sh"
assert_not_contains "$landing_html" "Сохраните установочный скрипт на рабочую машину."
assert_not_contains "$landing_html" "Откройте терминал"
assert_not_contains "$landing_html" "Перейдите в директорию, куда был сохранен файл."
assert_not_contains "$landing_html" "Скопируйте команды ниже и выполните их в терминале."
assert_not_contains "$landing_html" "проверить его вручную"
assert_not_contains "$landing_html" "Запустить установку"
assert_not_contains "$landing_html" "chmod +x install.sh"
assert_not_contains "$landing_html" "./install.sh"
assert_contains "$landing_html" "copy-button-label"
assert_contains "$landing_html" "copy-icon-button"
assert_contains "$landing_html" "copy-icon-button.is-copied"
assert_contains "$landing_html" "copy-icon-button:hover"
assert_contains "$landing_html" "background: transparent"
assert_contains "$landing_html" "top: 6px"
assert_contains "$landing_html" "right: 8px"
assert_contains "$landing_html" "width: 26px"
assert_contains "$landing_html" "height: 26px"
assert_contains "$landing_html" "border-radius: 6px"
assert_contains "$landing_html" "width=\"16\""
assert_contains "$landing_html" "height=\"16\""
assert_contains "$landing_html" "M14.25 5.25H7.25"
assert_contains "$landing_html" "M2.75 9.5L6.5 13.25L15.25 4.5"
assert_not_contains "$landing_html" "download-button copy-button"
assert_not_contains "$landing_html" "download-button-mark"
assert_contains "$landing_html" "}, 3000)"
assert_not_contains "$landing_html" "<h3 id=\"curl-title\">Установить одной командой</h3>"
assert_not_contains "$landing_html" "<h3 id=\"download-title\">Скачать install.sh</h3>"
assert_not_contains "$landing_html" "<details"
assert_not_contains "$landing_html" "install-accordion"
assert_contains "$landing_html" "data-copy-target=\"install-command\""
assert_not_contains "$landing_html" "data-copy-target=\"manual-command\""
node - "$landing_page" "$base_url" <<'NODE'
const fs = require('fs');
const { JSDOM } = require('./frontend/node_modules/jsdom');

(async () => {
  const html = fs.readFileSync(process.argv[2], 'utf8');
  const baseUrl = process.argv[3];
  const dom = new JSDOM(html, {
    url: `${baseUrl}/`,
    runScripts: 'dangerously',
    resources: 'usable',
  });

  const { document, navigator } = dom.window;
  navigator.clipboard = { writeText: async () => undefined };

  const favicon = document.querySelector('link[rel="icon"]');
  if (!favicon || favicon.type !== 'image/svg+xml' || !favicon.href.startsWith('data:image/svg+xml,')) {
    throw new Error(`landing page did not expose an inline SVG favicon: ${favicon?.outerHTML}`);
  }

  const quickCommand = document.getElementById('install-command')?.textContent?.trim();
  if (quickCommand !== `npm exec --yes --package=${baseUrl}/cli/hgsdlc-cli-latest.tgz -- hgsdlc install`) {
    throw new Error(`quick command did not use absolute install URL: ${quickCommand}`);
  }
  const copyButton = document.querySelector('[data-copy-target="install-command"]');
  copyButton.click();
  await new Promise((resolve) => setTimeout(resolve, 0));
  if (!copyButton.classList.contains('is-copied')) {
    throw new Error('copy button did not switch to copied state after click');
  }

  if (document.querySelectorAll('[data-copy-target]').length !== 1) {
    throw new Error('expected exactly one copyable install command');
  }
})().catch((error) => {
  console.error(error);
  process.exit(1);
});
NODE

metadata="$(fetch "$base_url/cli/repository/hgsdlc/ru/hgd/human-guided-sdlc/maven-metadata.xml")"
assert_contains "$metadata" "<release>7.8.9</release>"
jar_magic="$(fetch_hex_prefix "$base_url/cli/repository/hgsdlc/ru/hgd/human-guided-sdlc/7.8.9/human-guided-sdlc-7.8.9.jar" 4)"
[[ "$jar_magic" == "504b0304" ]] || fail "server must serve a real JAR zip, got magic $jar_magic"

gigacode_manifest="$(fetch "$base_url/cli/gigacode/manifest.json")"
assert_not_contains "$gigacode_manifest" "\"version\""
assert_contains "$gigacode_manifest" "\"universal\""
assert_contains "$gigacode_manifest" "/cli/gigacode/download/universal/gigacode.tar.gz"
gigacode_extract_dir="$TMP_ROOT/gigacode-extract"
mkdir -p "$gigacode_extract_dir"
extract_tgz_url "$base_url/cli/gigacode/download/universal/gigacode.tar.gz" "$gigacode_extract_dir"
[[ -f "$gigacode_extract_dir/cli.js" ]] || fail "expected archive to contain stub cli.js"
[[ ! -e "$gigacode_extract_dir/gigacode" ]] || fail "archive must not contain platform-specific gigacode launcher"
assert_contains "$(cat "$gigacode_extract_dir/cli.js")" "stub"
gigacode_version="$(node "$gigacode_extract_dir/cli.js" --version)"
assert_contains "$gigacode_version" "gigacode 0.0.1"
assert_contains "$gigacode_manifest" "$(sha256_file "$gigacode_extract_dir/archive.tar.gz")"
assert_not_contains "$(cat "$server_log")" "[WARN]"

forwarded_manifest="$(fetch_forwarded "$base_url/cli/manifest.json" "downloads.example.test" "https")"
assert_contains "$forwarded_manifest" "https://downloads.example.test/cli/hgsdlc-cli-latest.tgz"
forwarded_gigacode_manifest="$(fetch_forwarded "$base_url/cli/gigacode/manifest.json" "downloads.example.test" "https")"
assert_contains "$forwarded_gigacode_manifest" "https://downloads.example.test/cli/gigacode/download/universal/gigacode.tar.gz"

echo "hgsdlc server tests passed"
