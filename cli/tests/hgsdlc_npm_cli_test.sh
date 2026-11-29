#!/usr/bin/env bash
set -euo pipefail

REPO_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
SERVER="$REPO_ROOT/cli/server.py"
TMP_ROOT="$(mktemp -d)"
cli_version="$(python3 - "$REPO_ROOT" <<'PY'
import json
import pathlib
import sys

package = pathlib.Path(sys.argv[1]) / "cli" / "npm" / "hgsdlc-cli" / "package.json"
print(json.loads(package.read_text())["version"])
PY
)"
if [[ "$(uname -s)" == "Darwin" ]]; then
  bash_profile_name=".bash_profile"
else
  bash_profile_name=".bashrc"
fi

cleanup() {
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

test_gigacode_archive_includes_source_tree() {
  python3 - "$REPO_ROOT" "$TMP_ROOT/gigacode-package-fixture" <<'PY'
import importlib.util
import io
import sys
import tarfile
from pathlib import Path

repo_root = Path(sys.argv[1])
fixture_dir = Path(sys.argv[2])
fixture_dir.mkdir(parents=True)
(fixture_dir / "cli.js").write_text("#!/usr/bin/env node\nconsole.log('gigacode 1.2.3')\n")
(fixture_dir / "package.json").write_text('{"name":"gigacode-fixture"}\n')
(fixture_dir / "chunks").mkdir()
(fixture_dir / "chunks" / "runtime.js").write_text("export const runtime = true;\n")

spec = importlib.util.spec_from_file_location("hgsdlc_cli_server", repo_root / "cli" / "server.py")
server = importlib.util.module_from_spec(spec)
assert spec.loader is not None
sys.modules[spec.name] = server
spec.loader.exec_module(server)

archive = server.build_gigacode_archive(fixture_dir)
with tarfile.open(fileobj=io.BytesIO(archive), mode="r:gz") as tar:
    actual = sorted(member.name for member in tar.getmembers() if member.isfile())

expected = sorted(path.relative_to(fixture_dir).as_posix() for path in fixture_dir.rglob("*") if path.is_file())
if actual != expected:
    raise SystemExit(f"expected gigacode archive entries {expected}, got {actual}")
PY
}

fetch() {
  python3 - "$1" <<'PY'
import sys
from urllib.request import urlopen

with urlopen(sys.argv[1], timeout=5) as response:
    sys.stdout.buffer.write(response.read())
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

port="$(free_port)"
base_url="http://127.0.0.1:$port"
server_log="$TMP_ROOT/server.log"
npm_server_dir="$TMP_ROOT/npm-server"
test_gigacode_archive_includes_source_tree
node - "$REPO_ROOT" <<'NODE'
const path = require('path');

const repoRoot = process.argv[2];
const { formatStatus } = require(path.join(repoRoot, 'cli/npm/hgsdlc-cli/lib/output'));

if (formatStatus('OK', { color: false }) !== '[OK]') {
  throw new Error('doctor status must remain readable without terminal colors');
}
if (formatStatus('OK', { color: true }) !== '\u001b[32m[OK]\u001b[0m') {
  throw new Error('doctor OK status must be highlighted in green');
}
if (formatStatus('REQUIRED', { color: true }) !== '\u001b[31m[REQUIRED]\u001b[0m') {
  throw new Error('doctor required status must be highlighted in red');
}
if (formatStatus('OPTIONAL', { color: true }) !== '\u001b[33m[OPTIONAL]\u001b[0m') {
  throw new Error('doctor optional status must be highlighted in yellow');
}
NODE
node - "$REPO_ROOT" <<'NODE'
const path = require('path');

const repoRoot = process.argv[2];
process.env.HOME = '/tmp/hgsdlc-macos-bash-home';
process.env.SHELL = '/bin/bash';
Object.defineProperty(process, 'platform', { value: 'darwin' });
const { shellProfilePath } = require(path.join(repoRoot, 'cli/npm/hgsdlc-cli/lib/paths'));

if (shellProfilePath() !== '/tmp/hgsdlc-macos-bash-home/.bash_profile') {
  throw new Error(`macOS bash PATH integration must target .bash_profile, got ${shellProfilePath()}`);
}
NODE
mkdir -p "$npm_server_dir/dist"
cp "$SERVER" "$npm_server_dir/server.py"
cp "$REPO_ROOT/cli/index.html" "$npm_server_dir/index.html"
cp -R "$REPO_ROOT/cli/npm" "$npm_server_dir/npm"
create_fixture_jar "$npm_server_dir/dist/whatever.backend.payload" "7.8.9"
python3 "$npm_server_dir/server.py" \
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

cli_manifest="$(fetch "$base_url/cli/manifest.json")"
assert_contains "$cli_manifest" "\"version\""
assert_contains "$cli_manifest" "\"tarballUrl\""
gigacode_manifest="$(fetch "$base_url/cli/gigacode/manifest.json")"
assert_contains "$gigacode_manifest" "\"universal\""
assert_contains "$gigacode_manifest" "\"sha256\""

windows_home="$TMP_ROOT/windows-home"
windows_fake_bin="$TMP_ROOT/windows-fake-bin"
windows_ps_log="$TMP_ROOT/windows-powershell.log"
node_cmd="$(command -v node)"
mkdir -p "$windows_home" "$windows_fake_bin"
cat > "$windows_fake_bin/powershell.exe" <<'EOF'
#!/usr/bin/env bash
printf '%s\n' "$HGSDLC_GIGACODE_BIN" >> "$WINDOWS_PS_LOG"
echo added
EOF
chmod +x "$windows_fake_bin/powershell.exe"
PATH="$windows_fake_bin:/usr/bin:/bin" \
HOME="$windows_home" \
USERPROFILE="$windows_home" \
WINDOWS_PS_LOG="$windows_ps_log" \
"$node_cmd" - "$REPO_ROOT" "$base_url" "$windows_home" "$windows_ps_log" <<'NODE'
const fs = require('fs');
const path = require('path');

Object.defineProperty(process, 'platform', { value: 'win32' });

const repoRoot = process.argv[2];
const baseUrl = process.argv[3];
const homeDir = process.argv[4];
const powershellLog = process.argv[5];
const { setupGigacode } = require(path.join(repoRoot, 'cli/npm/hgsdlc-cli/lib/gigacode'));

(async () => {
  const lines = [];
  const originalLog = console.log;
  console.log = (...args) => {
    lines.push(args.join(' '));
  };
  try {
    await setupGigacode(baseUrl);
  } finally {
    console.log = originalLog;
  }

  const installDir = path.join(homeDir, '.gigacode', 'bin');
  const powershellCalls = fs.readFileSync(powershellLog, 'utf8').trim().split(/\r?\n/);
  if (powershellCalls.length !== 1 || powershellCalls[0] !== installDir) {
    throw new Error(`expected setup to add ${installDir} to Windows user PATH, got ${JSON.stringify(powershellCalls)}`);
  }
  if (!lines.some((line) => line.includes(`Added gigacode to user PATH: ${installDir}`))) {
    throw new Error(`expected setup output to report Windows user PATH update, got ${JSON.stringify(lines)}`);
  }
  if (!lines.some((line) => line.includes('Open a new terminal to use gigacode directly'))) {
    throw new Error(`expected setup output to tell Windows users to open a new terminal, got ${JSON.stringify(lines)}`);
  }
  if (!String(process.env.PATH || '').split(path.delimiter).includes(installDir)) {
    throw new Error('expected setup to prepend gigacode dir to current process PATH');
  }
})().catch((error) => {
  console.error(error);
  process.exit(1);
});
NODE

# A managed Windows install is valid even when the current process cannot execute
# the .cmd launcher directly (Node child_process does not implicitly invoke cmd.exe).
PATH="$windows_fake_bin:/usr/bin:/bin" \
HOME="$windows_home" \
USERPROFILE="$windows_home" \
"$node_cmd" - "$REPO_ROOT" <<'NODE'
const path = require('path');

Object.defineProperty(process, 'platform', { value: 'win32' });

const repoRoot = process.argv[2];
const { runGigacodeVersion } = require(path.join(repoRoot, 'cli/npm/hgsdlc-cli/lib/gigacode'));
const lines = [];
const originalLog = console.log;
console.log = (...args) => lines.push(args.join(' '));
let status;
try {
  status = runGigacodeVersion();
} finally {
  console.log = originalLog;
}

if (status !== 0 || !lines.some((line) => line.includes('gigacode: ok (gigacode 0.0.1)'))) {
  throw new Error(`doctor must detect the managed Windows gigacode install, got status=${status}, output=${JSON.stringify(lines)}`);
}
NODE

windows_cli_home="$TMP_ROOT/windows-cli-home"
windows_cli_fake_bin="$TMP_ROOT/windows-cli-fake-bin"
windows_cli_ps_log="$TMP_ROOT/windows-cli-powershell.log"
mkdir -p "$windows_cli_home" "$windows_cli_fake_bin"
cat > "$windows_cli_fake_bin/powershell.exe" <<'EOF'
#!/usr/bin/env bash
printf '%s|%s\n' "$HGSDLC_CLI_PATH_OPERATION" "$HGSDLC_CLI_BIN" >> "$WINDOWS_CLI_PS_LOG"
if [[ "$HGSDLC_CLI_PATH_OPERATION" == "add" ]]; then
  if [[ "${WINDOWS_CLI_PATH_PREEXISTING:-}" == "1" ]]; then
    echo present
  else
    echo added
  fi
else
  echo removed
fi
EOF
chmod +x "$windows_cli_fake_bin/powershell.exe"
PATH="$windows_cli_fake_bin:/usr/bin:/bin" \
HOME="$windows_cli_home" \
USERPROFILE="$windows_cli_home" \
WINDOWS_CLI_PS_LOG="$windows_cli_ps_log" \
"$node_cmd" - "$REPO_ROOT" "$base_url" "$windows_cli_home" <<'NODE'
const fs = require('fs');
const path = require('path');

Object.defineProperty(process, 'platform', { value: 'win32' });

const repoRoot = process.argv[2];
const baseUrl = process.argv[3];
const homeDir = process.argv[4];
const { installCli, uninstallCli } = require(path.join(repoRoot, 'cli/npm/hgsdlc-cli/lib/self-install'));

(async () => {
  await installCli(baseUrl);
  const launcher = path.join(homeDir, '.hgsdlc', 'bin', 'hgsdlc.cmd');
  if (!fs.existsSync(launcher)) {
    throw new Error('Windows install must create hgsdlc.cmd');
  }
  uninstallCli();
  if (fs.existsSync(launcher)) {
    throw new Error('Windows uninstall must remove hgsdlc.cmd');
  }
})().catch((error) => {
  console.error(error);
  process.exit(1);
});
NODE
assert_contains "$(cat "$windows_cli_ps_log")" "add|$windows_cli_home/.hgsdlc/bin"
assert_contains "$(cat "$windows_cli_ps_log")" "remove|$windows_cli_home/.hgsdlc/bin"

windows_cli_existing_home="$TMP_ROOT/windows-cli-existing-home"
windows_cli_existing_log="$TMP_ROOT/windows-cli-existing-powershell.log"
mkdir -p "$windows_cli_existing_home"
PATH="$windows_cli_fake_bin:/usr/bin:/bin" \
HOME="$windows_cli_existing_home" \
USERPROFILE="$windows_cli_existing_home" \
WINDOWS_CLI_PS_LOG="$windows_cli_existing_log" \
WINDOWS_CLI_PATH_PREEXISTING=1 \
"$node_cmd" - "$REPO_ROOT" "$base_url" <<'NODE'
const path = require('path');

Object.defineProperty(process, 'platform', { value: 'win32' });
const repoRoot = process.argv[2];
const baseUrl = process.argv[3];
const { installCli, uninstallCli } = require(path.join(repoRoot, 'cli/npm/hgsdlc-cli/lib/self-install'));

(async () => {
  await installCli(baseUrl);
  uninstallCli();
})().catch((error) => {
  console.error(error);
  process.exit(1);
});
NODE
assert_contains "$(cat "$windows_cli_existing_log")" "add|$windows_cli_existing_home/.hgsdlc/bin"
[[ "$(cat "$windows_cli_existing_log")" != *"remove|"* ]] || fail "uninstall must preserve a pre-existing Windows user PATH entry"

checksum_fixture="$TMP_ROOT/checksum-fixture.jar"
create_fixture_jar "$checksum_fixture" "9.9.9"
node - "$REPO_ROOT" "$TMP_ROOT/net-home" "$checksum_fixture" <<'NODE'
const fs = require('fs');
const http = require('http');
const path = require('path');

const repoRoot = process.argv[2];
const homeDir = process.argv[3];
const fixtureJar = process.argv[4];
process.env.HOME = homeDir;

const { requestBuffer } = require(path.join(repoRoot, 'cli/npm/hgsdlc-cli/lib/net'));
const { resolveBackendJar } = require(path.join(repoRoot, 'cli/npm/hgsdlc-cli/lib/backend-jar'));

function listen(handler) {
  const server = http.createServer(handler);
  return new Promise((resolve) => {
    server.listen(0, '127.0.0.1', () => {
      const { port } = server.address();
      resolve({ server, baseUrl: `http://127.0.0.1:${port}` });
    });
  });
}

async function withServer(handler, callback) {
  const context = await listen(handler);
  try {
    await callback(context.baseUrl);
  } finally {
    await new Promise((resolve) => context.server.close(resolve));
  }
}

(async () => {
  await withServer((request, response) => {
    if (request.url === '/r0') {
      response.writeHead(302, { Location: '/r1' });
      response.end();
      return;
    }
    if (request.url === '/r1') {
      response.writeHead(302, { Location: '/r2' });
      response.end();
      return;
    }
    if (request.url === '/r2') {
      response.writeHead(302, { Location: '/ok' });
      response.end();
      return;
    }
    response.end('ok');
  }, async (baseUrl) => {
    let failed = false;
    try {
      await requestBuffer(`${baseUrl}/r0`, { maxRedirects: 2 });
    } catch (error) {
      failed = String(error.message).includes('too many redirects');
    }
    if (!failed) {
      throw new Error('requestBuffer must reject when redirect limit is exceeded');
    }
  });

  await withServer((_request, response) => {
    response.end('too large');
  }, async (baseUrl) => {
    let failed = false;
    try {
      await requestBuffer(`${baseUrl}/payload`, { maxBytes: 4 });
    } catch (error) {
      failed = String(error.message).includes('exceeded');
    }
    if (!failed) {
      throw new Error('requestBuffer must reject when response exceeds maxBytes');
    }
  });

  await withServer((request, response) => {
    const jar = fs.readFileSync(fixtureJar);
    if (request.url === '/cli/repository/hgsdlc/ru/hgd/human-guided-sdlc/maven-metadata.xml') {
      response.setHeader('Content-Type', 'application/xml');
      response.end('<metadata><versioning><release>9.9.9</release></versioning></metadata>');
      return;
    }
    if (request.url === '/cli/repository/hgsdlc/ru/hgd/human-guided-sdlc/9.9.9/human-guided-sdlc-9.9.9.jar.sha256') {
      response.end('0000000000000000000000000000000000000000000000000000000000000000');
      return;
    }
    if (request.url === '/cli/repository/hgsdlc/ru/hgd/human-guided-sdlc/9.9.9/human-guided-sdlc-9.9.9.jar') {
      response.end(jar);
      return;
    }
    response.statusCode = 404;
    response.end('not found');
  }, async (baseUrl) => {
    const originalExit = process.exit;
    const originalLog = console.log;
    const originalError = console.error;
    let errorOutput = '';
    console.log = () => {};
    console.error = (...args) => {
      errorOutput += `${args.join(' ')}\n`;
    };
    process.exit = (code) => {
      const error = new Error(`process.exit(${code})`);
      error.code = code;
      throw error;
    };
    let failed = false;
    try {
      await resolveBackendJar(baseUrl, '9.9.9');
    } catch (error) {
      failed = String(error.message).includes('checksum mismatch');
    } finally {
      console.log = originalLog;
      console.error = originalError;
      process.exit = originalExit;
    }
    if (!failed) {
      throw new Error('resolveBackendJar must reject backend JAR checksum mismatch');
    }
  });
})().catch((error) => {
  console.error(error);
  process.exit(1);
});
NODE

external_bin="$TMP_ROOT/external-bin"
external_npm_prefix="$TMP_ROOT/npm-with-external"
external_home="$TMP_ROOT/home-with-external"
mkdir -p "$external_bin" "$external_npm_prefix" "$external_home"
cat > "$external_bin/gigacode" <<'EOF'
#!/usr/bin/env bash
if [[ "${1:-}" == "-v" || "${1:-}" == "--version" ]]; then
  echo "gigacode 9.9.9"
  exit 0
fi
echo "external gigacode $*"
EOF
chmod +x "$external_bin/gigacode"
PATH="$external_bin:$PATH" npm install -g "$base_url/cli/hgsdlc-cli-latest.tgz" --prefix "$external_npm_prefix" >/dev/null
[[ ! -e "$external_npm_prefix/bin/gigacode" ]] || fail "npm install must not create gigacode proxy when gigacode already exists"
external_setup_output="$(
  PATH="$external_bin:$external_npm_prefix/bin:$PATH" \
  HOME="$external_home" \
  hgsdlc setup --agent gigacode
)"
assert_contains "$external_setup_output" "gigacode 9.9.9 is already installed on PATH"
[[ ! -e "$external_home/.gigacode/bin/cli.js" ]] || fail "setup must not install managed gigacode when external gigacode exists"
[[ ! -e "$external_npm_prefix/bin/gigacode" ]] || fail "setup must not create gigacode npm proxy when gigacode already exists"

npm_prefix="$TMP_ROOT/npm-global"
home_dir="$TMP_ROOT/home"
hgsdlc_config="$TMP_ROOT/hgsdlc-config"
fake_bin="$TMP_ROOT/fake-bin"
mkdir -p "$npm_prefix" "$home_dir" "$hgsdlc_config" "$fake_bin"
npm install -g "$base_url/cli/hgsdlc-cli-latest.tgz" --prefix "$npm_prefix" >/dev/null
npm_cmd="$(command -v npm)"

cat > "$fake_bin/java" <<'EOF'
#!/usr/bin/env bash
if [[ "${1:-}" == "-jar" ]]; then
  echo "fake java launched $2"
  echo "spring profiles ${SPRING_PROFILES_ACTIVE:-}"
  echo "callback base url ${HGSDLC_EXTERNAL_GATE_CALLBACK_BASE_URL:-}"
  echo "custom export ${HGSDLC_CUSTOM_EXPORT:-}"
  echo "h2 console enabled ${SPRING_H2_CONSOLE_ENABLED:-}"
  echo "lowercase export ${hgsdlc_custom_export:-}"
  printf '%s' "${HGSDLC_SECRET_STORE_ENCRYPTION_KEY:-}" > "$HOME/.hgsdlc/forwarded-key"
  if [[ -f "$HOME/.hgsdlc/wait-java" ]]; then
    if [[ -f "$HOME/.hgsdlc/slow-health" ]]; then
      sleep 1
    fi
    python3 - <<'PY'
import http.server
import json
import os
import signal
import sys

class Handler(http.server.BaseHTTPRequestHandler):
    def do_GET(self):
        if self.path == "/actuator/health":
            payload = json.dumps({"status": "UP"}).encode()
            self.send_response(200)
            self.send_header("Content-Type", "application/json")
            self.send_header("Content-Length", str(len(payload)))
            self.end_headers()
            self.wfile.write(payload)
            return
        self.send_response(404)
        self.end_headers()

    def log_message(self, fmt, *args):
        pass

server = http.server.ThreadingHTTPServer(("127.0.0.1", int(os.environ["SERVER_PORT"])), Handler)
signal.signal(signal.SIGTERM, lambda *_: sys.exit(0))
server.serve_forever()
PY
  fi
  exit 0
fi
echo 'openjdk version "21.0.2" 2024-01-16' >&2
EOF
chmod +x "$fake_bin/java"
ln -s "$(command -v node)" "$fake_bin/node"

self_install_home="$TMP_ROOT/self-install-home"
self_install_bin="$TMP_ROOT/self-install-bin"
mkdir -p "$self_install_home" "$self_install_bin"
printf '%s\n' \
  '# disabled example: export PATH="$HOME/.hgsdlc/bin:$PATH"' \
  '# # >>> hgsdlc managed PATH >>>' \
  '# export PATH="$HOME/.hgsdlc/bin:$PATH"' \
  '# # <<< hgsdlc managed PATH <<<' > "$self_install_home/.zshrc"
ln -s "$(command -v node)" "$self_install_bin/node"
cat > "$self_install_bin/java" <<'EOF'
#!/usr/bin/env bash
exit 127
EOF
cat > "$self_install_bin/git" <<'EOF'
#!/usr/bin/env bash
echo 'git version 2.48.0'
EOF
chmod +x "$self_install_bin/java" "$self_install_bin/git"

self_install_output="$(
  HOME="$self_install_home" \
  SHELL=/bin/zsh \
  PATH="$self_install_bin:/usr/bin:/bin" \
  "$npm_cmd" exec --yes --package="$base_url/cli/hgsdlc-cli-latest.tgz" -- hgsdlc install
)"
assert_contains "$self_install_output" "hgsdlc CLI $cli_version installed successfully"
assert_contains "$self_install_output" "[OK] hgsdlc home is writable"
assert_contains "$self_install_output" "[OK] Distribution server is reachable"
assert_contains "$self_install_output" "[REQUIRED] Java 21+ was not found"
assert_contains "$self_install_output" "[OPTIONAL] gigacode: missing or unavailable"
assert_contains "$self_install_output" "hgsdlc setup"
[[ -x "$self_install_home/.hgsdlc/bin/hgsdlc" ]] || fail "install must create a user-owned hgsdlc launcher"
[[ -f "$self_install_home/.hgsdlc/cli/current-version" ]] || fail "install must record the active CLI release"
[[ ! -e "$self_install_home/.gigacode" ]] || fail "install must not run setup automatically"
assert_contains "$(cat "$self_install_home/.zshrc")" 'export PATH="$HOME/.hgsdlc/bin:$PATH"'
assert_contains "$(cat "$self_install_home/.zshrc")" '# >>> hgsdlc managed PATH >>>'
installed_version="$(HOME="$self_install_home" PATH="$self_install_bin:/usr/bin:/bin" "$self_install_home/.hgsdlc/bin/hgsdlc" --version)"
assert_contains "$installed_version" "hgsdlc $cli_version"

cat > "$self_install_bin/java" <<'EOF'
#!/usr/bin/env bash
echo 'openjdk version "21.0.2" 2024-01-16' >&2
EOF
chmod +x "$self_install_bin/java"
set +e
self_doctor_output="$(
  HOME="$self_install_home" \
  PATH="$self_install_bin:/usr/bin:/bin" \
  "$self_install_home/.hgsdlc/bin/hgsdlc" doctor
)"
self_doctor_exit=$?
set -e
[[ "$self_doctor_exit" -eq 0 ]] || fail "doctor must not fail when only optional gigacode and PostgreSQL are missing"
assert_contains "$self_doctor_output" "[OPTIONAL] gigacode: missing or unavailable"
assert_contains "$self_doctor_output" "[OPTIONAL] PostgreSQL config: not configured"

HOME="$self_install_home" \
SHELL=/bin/bash \
PATH="$self_install_bin:/usr/bin:/bin" \
"$self_install_home/.hgsdlc/bin/hgsdlc" install >/dev/null
assert_contains "$(cat "$self_install_home/.zshrc")" 'export PATH="$HOME/.hgsdlc/bin:$PATH"'
assert_contains "$(cat "$self_install_home/$bash_profile_name")" 'export PATH="$HOME/.hgsdlc/bin:$PATH"'

printf '%s\n' \
  '# >>> hgsdlc managed PATH >>>' \
  'echo preserve-user-authored-block' \
  '# <<< hgsdlc managed PATH <<<' >> "$self_install_home/.zshrc"

printf '%s\n' "DB_URL='jdbc:postgresql://preserved.example/hgsdlc'" > "$self_install_home/.hgsdlc/config.env"
mkdir -p "$self_install_home/.gigacode/bin"
printf '%s\n' 'preserve managed agent data' > "$self_install_home/.gigacode/bin/keep.txt"
self_uninstall_output="$(
  HOME="$self_install_home" \
  SHELL=/bin/bash \
  PATH="$self_install_bin:/usr/bin:/bin" \
  "$self_install_home/.hgsdlc/bin/hgsdlc" uninstall
)"
assert_contains "$self_uninstall_output" "hgsdlc CLI uninstalled"
[[ ! -e "$self_install_home/.hgsdlc/cli" ]] || fail "uninstall must remove installed CLI releases"
[[ ! -e "$self_install_home/.hgsdlc/bin/hgsdlc" ]] || fail "uninstall must remove the hgsdlc launcher"
[[ -f "$self_install_home/.hgsdlc/config.env" ]] || fail "uninstall must preserve hgsdlc configuration"
[[ -f "$self_install_home/.gigacode/bin/keep.txt" ]] || fail "uninstall must preserve managed gigacode"
if grep -Fxq 'export PATH="$HOME/.hgsdlc/bin:$PATH"' "$self_install_home/.zshrc"; then
  fail "uninstall must remove its PATH entry"
fi
assert_contains "$(cat "$self_install_home/.zshrc")" '# disabled example: export PATH="$HOME/.hgsdlc/bin:$PATH"'
assert_contains "$(cat "$self_install_home/.zshrc")" 'echo preserve-user-authored-block'
if grep -Fxq 'export PATH="$HOME/.hgsdlc/bin:$PATH"' "$self_install_home/$bash_profile_name"; then
  fail "uninstall must remove PATH entries created by later installs from another shell"
fi

self_update_home="$TMP_ROOT/self-update-home"
mkdir -p "$self_update_home"
set +e
self_update_output="$(
  HOME="$self_update_home" \
  SHELL=/bin/zsh \
  PATH="$self_install_bin:/bin" \
  "$node_cmd" - "$REPO_ROOT" "$base_url" <<'NODE'
const path = require('path');

const repoRoot = process.argv[2];
const baseUrl = process.argv[3];
const { updateCli } = require(path.join(repoRoot, 'cli/npm/hgsdlc-cli/lib/commands'));

updateCli(baseUrl, { version: '0.0.0' }).catch((error) => {
  console.error(error.message);
  process.exit(1);
});
NODE
)"
self_update_exit=$?
set -e
[[ "$self_update_exit" -eq 0 ]] || fail "update must use the user-owned self-install path without global npm permissions"
assert_contains "$self_update_output" "hgsdlc CLI $cli_version installed successfully"
[[ -x "$self_update_home/.hgsdlc/bin/hgsdlc" ]] || fail "update must activate the downloaded CLI in the user-owned install"

export PATH="$fake_bin:$npm_prefix/bin:/usr/bin:/bin"
export HOME="$home_dir"
export SHELL=/bin/bash
export SERVER_PORT="$(free_port)"

hgsdlc_help="$(hgsdlc --help)"
assert_contains "$hgsdlc_help" "hgsdlc update"
assert_contains "$hgsdlc_help" "hgsdlc run"
assert_contains "$hgsdlc_help" "hgsdlc version, -v, --version    Show CLI version"
[[ "$hgsdlc_help" != *"hgsdlc -v, --version      Show CLI version"* ]] || fail "version aliases must be shown on the hgsdlc version help line"
assert_contains "$hgsdlc_help" "Run options:"
assert_contains "$hgsdlc_help" "hgsdlc run --version 7.8.9"
assert_contains "$hgsdlc_help" "hgsdlc logs"
assert_contains "$hgsdlc_help" "hgsdlc stop"
assert_contains "$hgsdlc_help" "hgsdlc configure"
[[ "$hgsdlc_help" != *"hgsdlc gigacode install"* ]] || fail "hgsdlc help must not expose gigacode install"
[[ "$hgsdlc_help" != *"hgsdlc gigacode update"* ]] || fail "hgsdlc help must not expose gigacode update"
[[ "$hgsdlc_help" != *"HGSDLC_"* ]] || fail "hgsdlc help must not expose HGSDLC env overrides"
[[ "$hgsdlc_help" != *"GIGACODE_"* ]] || fail "hgsdlc help must not expose GIGACODE env overrides"
version_output="$(hgsdlc --version)"
short_version_output="$(hgsdlc -v)"
legacy_version_output="$(hgsdlc version)"
[[ "$version_output" == "$legacy_version_output" ]] || fail "hgsdlc --version must match hgsdlc version"
[[ "$short_version_output" == "$legacy_version_output" ]] || fail "hgsdlc -v must match hgsdlc version"
assert_contains "$version_output" "hgsdlc "
run_help="$(hgsdlc run --help)"
assert_contains "$run_help" "Usage: hgsdlc run [options]"
assert_contains "$run_help" "--version <version>"
assert_contains "$run_help" "--port <port>"
assert_contains "$run_help" "hgsdlc run --version 7.8.9"

[[ ! -e "$npm_prefix/bin/gigacode" ]] || fail "npm install must not create gigacode"
cat > "$npm_prefix/bin/gigacode" <<'EOF'
#!/bin/sh
exec node "$(dirname "$0")/../lib/node_modules/hgsdlc/bin/gigacode-proxy.js" "$@"
EOF
chmod +x "$npm_prefix/bin/gigacode"

set +e
removed_gigacode_install_output="$(hgsdlc gigacode install 2>&1)"
removed_gigacode_install_exit=$?
removed_gigacode_update_output="$(hgsdlc gigacode update 2>&1)"
removed_gigacode_update_exit=$?
set -e
[[ "$removed_gigacode_install_exit" -ne 0 ]] || fail "hgsdlc gigacode install must be removed"
[[ "$removed_gigacode_update_exit" -ne 0 ]] || fail "hgsdlc gigacode update must be removed"
assert_contains "$removed_gigacode_install_output" "unknown command: gigacode"
assert_contains "$removed_gigacode_update_output" "unknown command: gigacode"

install_output="$(hgsdlc setup --agent gigacode)"
assert_contains "$install_output" "Installed gigacode to"
assert_contains "$install_output" "$home_dir/.gigacode/bin"
assert_contains "$install_output" "Added gigacode PATH entry to $home_dir/$bash_profile_name"
assert_contains "$install_output" "source $home_dir/$bash_profile_name"

[[ -x "$home_dir/.gigacode/bin/gigacode" ]] || fail "setup must create gigacode launcher in managed install dir"
[[ -f "$home_dir/.gigacode/bin/cli.js" ]] || fail "expected cli.js copied from gigacode archive"
[[ "$(cat "$home_dir/.gigacode/.install-dir")" == "$home_dir/.gigacode/bin" ]] || fail "expected .install-dir to point at gigacode bin"
assert_contains "$(cat "$home_dir/$bash_profile_name")" 'export PATH="$HOME/.gigacode/bin:$PATH"'
[[ ! -e "$npm_prefix/bin/gigacode" ]] || fail "setup must remove obsolete npm gigacode proxy"

export PATH="$home_dir/.gigacode/bin:$PATH"
proxy_version="$(gigacode --version)"
assert_contains "$proxy_version" "gigacode 0.0.1"

same_setup_output="$(hgsdlc setup --agent gigacode)"
assert_contains "$same_setup_output" "gigacode 0.0.1 is already installed"
[[ "$(grep -Fc '$HOME/.gigacode/bin' "$home_dir/$bash_profile_name")" == "1" ]] || fail "setup must not duplicate gigacode PATH entry"

cat > "$home_dir/.gigacode/bin/cli.js" <<'EOF'
#!/usr/bin/env node
console.log('gigacode 0.0.0');
EOF
chmod +x "$home_dir/.gigacode/bin/cli.js"
update_setup_output="$(hgsdlc setup --agent gigacode)"
assert_contains "$update_setup_output" "gigacode 0.0.0 is already installed"
updated_version="$(gigacode --version)"
assert_contains "$updated_version" "gigacode 0.0.0"

doctor_output="$(hgsdlc doctor)"
assert_contains "$doctor_output" "gigacode: ok (gigacode 0.0.0)"

encryption_key="$(node -e "process.stdout.write(Buffer.alloc(32, 7).toString('base64'))")"
interactive_configure_output="$(
  printf 'jdbc:postgresql://chat.example:5432/hgsdlc\nchat_user\nchat-secret\nhttps://chat.example/hgsdlc\n%s\n' "$encryption_key" | hgsdlc configure
)"
assert_contains "$interactive_configure_output" "Application configuration"
assert_contains "$interactive_configure_output" "DB_URL"
assert_contains "$interactive_configure_output" "JDBC URL used by hgsdlc to connect to PostgreSQL."
assert_contains "$interactive_configure_output" "DB_USERNAME"
assert_contains "$interactive_configure_output" "DB_PASSWORD"
assert_contains "$interactive_configure_output" "HGSDLC_EXTERNAL_GATE_CALLBACK_BASE_URL"
assert_contains "$interactive_configure_output" "HGSDLC_SECRET_STORE_ENCRYPTION_KEY"
assert_contains "$interactive_configure_output" "Saved application configuration"
[[ "$interactive_configure_output" != *"$encryption_key"* ]] || fail "configure must not print the encryption key"
config_file="$home_dir/.hgsdlc/config.env"
assert_contains "$(cat "$config_file")" "DB_URL='jdbc:postgresql://chat.example:5432/hgsdlc'"
assert_contains "$(cat "$config_file")" "DB_USERNAME='chat_user'"
assert_contains "$(cat "$config_file")" "DB_PASSWORD='chat-secret'"
assert_contains "$(cat "$config_file")" "HGSDLC_EXTERNAL_GATE_CALLBACK_BASE_URL='https://chat.example/hgsdlc'"
assert_contains "$(cat "$config_file")" "HGSDLC_SECRET_STORE_ENCRYPTION_KEY='$encryption_key'"

printf '%s\n' "HGSDLC_CUSTOM_EXPORT='custom-value'" >> "$config_file"
printf '%s\n' "SPRING_H2_CONSOLE_ENABLED='false'" "hgsdlc_custom_export='lowercase-value'" >> "$config_file"
second_configure_output="$(printf '\n\n\n\n\n' | HGSDLC_SECRET_STORE_ENCRYPTION_KEY=invalid-env-key hgsdlc configure)"
assert_contains "$second_configure_output" "Saved application configuration"
assert_contains "$second_configure_output" "configured; Enter to keep"
[[ "$second_configure_output" != *"$encryption_key"* ]] || fail "configure must not print the saved encryption key"
assert_contains "$(cat "$config_file")" "HGSDLC_SECRET_STORE_ENCRYPTION_KEY='$encryption_key'"
assert_contains "$(cat "$config_file")" "HGSDLC_CUSTOM_EXPORT='custom-value'"
assert_contains "$(cat "$config_file")" "SPRING_H2_CONSOLE_ENABLED='false'"
assert_contains "$(cat "$config_file")" "hgsdlc_custom_export='lowercase-value'"
assert_contains "$(cat "$config_file")" "HGSDLC_EXTERNAL_GATE_CALLBACK_BASE_URL='https://chat.example/hgsdlc'"
assert_contains "$(cat "$config_file")" "DB_URL='jdbc:postgresql://chat.example:5432/hgsdlc'"
configure_help="$(hgsdlc configure --help)"
assert_contains "$configure_help" "Usage: hgsdlc configure"
assert_contains "$configure_help" "interactive configuration chat"
assert_contains "$configure_help" "HGSDLC_SECRET_STORE_ENCRYPTION_KEY"
[[ "$configure_help" != *"--db-url"* ]] || fail "configure --help must not expose removed --db-url"
[[ "$configure_help" != *"--db-username"* ]] || fail "configure --help must not expose removed --db-username"
[[ "$configure_help" != *"--db-password"* ]] || fail "configure --help must not expose removed --db-password"
[[ "$configure_help" != *"--local-postgres"* ]] || fail "configure --help must not expose removed --local-postgres"

saved_config="$(cat "$config_file")"
for invalid_key in "not-base64!" "$(node -e "process.stdout.write(Buffer.alloc(31).toString('base64'))")" "$(node -e "process.stdout.write(Buffer.alloc(33).toString('base64'))")"; do
  set +e
  invalid_key_output="$(printf 'jdbc:postgresql://changed.example/db\n\n\n\n%s\n' "$invalid_key" | hgsdlc configure 2>&1)"
  invalid_key_exit=$?
  set -e
  [[ "$invalid_key_exit" -ne 0 ]] || fail "configure must reject an invalid encryption key"
  assert_contains "$invalid_key_output" "must be a Base64-encoded 32-byte key"
  [[ "$invalid_key_output" != *"$invalid_key"* ]] || fail "configure must not print an invalid encryption key"
  [[ "$(cat "$config_file")" == "$saved_config" ]] || fail "invalid key must leave configuration unchanged"
done

generated_home="$TMP_ROOT/generated-key-home"
generated_output="$(printf '\n\n\n\n\n' | HOME="$generated_home" HGSDLC_SECRET_STORE_ENCRYPTION_KEY='' hgsdlc configure)"
assert_contains "$generated_output" "Generated a persistent encryption key"
generated_key="$(HOME="$generated_home" node -e "process.stdout.write(require(process.argv[1]).readConfig().HGSDLC_SECRET_STORE_ENCRYPTION_KEY)" "$REPO_ROOT/cli/npm/hgsdlc-cli/lib/config.js")"
node -e "const assert = require('assert'); assert.strictEqual(Buffer.from(process.argv[1], 'base64').length, 32); assert.match(process.argv[1], /^[A-Za-z0-9+/]{43}=$/); assert.strictEqual(require('fs').statSync(process.argv[2]).mode & 0o777, 0o600)" "$generated_key" "$generated_home/.hgsdlc/config.env"
[[ "$generated_output" != *"$generated_key"* ]] || fail "configure must not print a generated key"
preserved_output="$(printf '\n\n\n\n\n' | HOME="$generated_home" HGSDLC_SECRET_STORE_ENCRYPTION_KEY='' hgsdlc configure)"
[[ "$preserved_output" != *"Generated a persistent encryption key"* ]] || fail "configure must not regenerate a saved key"
assert_contains "$(cat "$generated_home/.hgsdlc/config.env")" "HGSDLC_SECRET_STORE_ENCRYPTION_KEY='$generated_key'"

env_key_home="$TMP_ROOT/env-key-home"
env_key_output="$(printf '\n\n\n\n\n' | HOME="$env_key_home" HGSDLC_SECRET_STORE_ENCRYPTION_KEY="$encryption_key" hgsdlc configure)"
assert_contains "$(cat "$env_key_home/.hgsdlc/config.env")" "HGSDLC_SECRET_STORE_ENCRYPTION_KEY='$encryption_key'"
[[ "$env_key_output" != *"$encryption_key"* ]] || fail "configure must not print an environment key"
[[ "$env_key_output" != *"Generated a persistent encryption key"* ]] || fail "configure must reuse the environment key"

whitespace_env_home="$TMP_ROOT/whitespace-env-key-home"
whitespace_env_key=$' \t'"$encryption_key"$'\r\n '
whitespace_env_output="$(printf '\n\n\n\n\n' | HOME="$whitespace_env_home" HGSDLC_SECRET_STORE_ENCRYPTION_KEY="$whitespace_env_key" hgsdlc configure)"
grep -Fxq "HGSDLC_SECRET_STORE_ENCRYPTION_KEY='$encryption_key'" "$whitespace_env_home/.hgsdlc/config.env" || fail "configure must trim an environment key before validation and saving"
[[ "$whitespace_env_output" != *"$encryption_key"* ]] || fail "configure must not print a whitespace-padded environment key"
[[ "$whitespace_env_output" != *"Generated a persistent encryption key"* ]] || fail "configure must not replace a whitespace-padded environment key"

printf "HGSDLC_SECRET_STORE_ENCRYPTION_KEY=' \t%s\t '\n" "$encryption_key" > "$whitespace_env_home/.hgsdlc/config.env"
whitespace_saved_output="$(printf '\n\n\n\n\n' | HOME="$whitespace_env_home" HGSDLC_SECRET_STORE_ENCRYPTION_KEY='' hgsdlc configure)"
grep -Fxq "HGSDLC_SECRET_STORE_ENCRYPTION_KEY='$encryption_key'" "$whitespace_env_home/.hgsdlc/config.env" || fail "configure must trim a saved key before validation and saving"
[[ "$whitespace_saved_output" != *"$encryption_key"* ]] || fail "configure must not print a whitespace-padded saved key"
[[ "$whitespace_saved_output" != *"Generated a persistent encryption key"* ]] || fail "configure must not replace a whitespace-padded saved key"

python3 - "$TMP_ROOT/tty-key-home" "$encryption_key" <<'PY'
import os
import pathlib
import pty
import select
import subprocess
import sys
import time

home, key = sys.argv[1:]
master, slave = pty.openpty()
env = {**os.environ, "HOME": home, "HGSDLC_SECRET_STORE_ENCRYPTION_KEY": ""}
process = subprocess.Popen(["hgsdlc", "configure"], stdin=slave, stdout=slave, stderr=slave, env=env)
os.close(slave)
output = b""
pending = b""
answers = [b"\n"] * 4 + [key.encode() + b"\n"]
deadline = time.monotonic() + 15
try:
    while time.monotonic() < deadline:
        ready, _, _ = select.select([master], [], [], 0.1)
        if not ready:
            continue
        try:
            chunk = os.read(master, 4096)
        except OSError:
            break
        if not chunk:
            break
        output += chunk
        pending += chunk
        if b"]: " in pending and answers:
            pending = b""
            os.write(master, answers.pop(0))
    assert not answers, "interactive configure did not finish its prompts"
    assert process.wait(timeout=5) == 0, output.decode()
    assert key.encode() not in output, "interactive configure echoed the encryption key"
    config = pathlib.Path(home, ".hgsdlc", "config.env").read_text()
    assert f"HGSDLC_SECRET_STORE_ENCRYPTION_KEY='{key}'" in config
finally:
    if process.poll() is None:
        process.kill()
        process.wait()
    os.close(master)
PY

set +e
removed_config_url_output="$(hgsdlc configure --db-url jdbc:postgresql://db.example:5432/hgsdlc 2>&1)"
removed_config_url_exit=$?
removed_config_local_output="$(hgsdlc configure --local-postgres 2>&1)"
removed_config_local_exit=$?
set -e
[[ "$removed_config_url_exit" -ne 0 ]] || fail "configure --db-url must be removed"
[[ "$removed_config_local_exit" -ne 0 ]] || fail "configure --local-postgres must be removed"
assert_contains "$removed_config_url_output" "unknown configure option: --db-url"
assert_contains "$removed_config_local_output" "unknown configure option: --local-postgres"

jar_cache_dir="$home_dir/.hgsdlc/jars"
log_file="$home_dir/.hgsdlc/logs/app.log"

set +e
removed_run_dry_output="$(hgsdlc run --dry-run 2>&1)"
removed_run_dry_exit=$?
removed_run_short_jar_output="$(hgsdlc run -f some.jar 2>&1)"
removed_run_short_jar_exit=$?
removed_run_jar_output="$(hgsdlc run --jar-file some.jar 2>&1)"
removed_run_jar_exit=$?
set -e
[[ "$removed_run_dry_exit" -ne 0 ]] || fail "run --dry-run must be removed"
[[ "$removed_run_short_jar_exit" -ne 0 ]] || fail "run -f must be removed"
[[ "$removed_run_jar_exit" -ne 0 ]] || fail "run --jar-file must be removed"
assert_contains "$removed_run_dry_output" "unknown run option: --dry-run"
assert_contains "$removed_run_short_jar_output" "unknown run option: -f"
assert_contains "$removed_run_jar_output" "unknown run option: --jar-file"

set +e
failed_run_output="$(hgsdlc run 2>&1)"
failed_run_exit=$?
set -e
[[ "$failed_run_exit" -ne 0 ]] || fail "run must fail when the application exits before health check"
assert_contains "$failed_run_output" "Downloaded human-guided-sdlc 7.8.9"
assert_contains "$failed_run_output" "Starting hgsdlc application"
assert_contains "$failed_run_output" "hgsdlc application exited before becoming healthy"
[[ ! -e "$home_dir/.hgsdlc/hgsdlc.pid" ]] || fail "failed run must not leave pid file"

touch "$home_dir/.hgsdlc/wait-java"
touch "$home_dir/.hgsdlc/slow-health"
run_port="$(free_port)"
long_run_output="$(HGSDLC_START_STATUS_INTERVAL_MS=250 hgsdlc run --port "$run_port")"
assert_contains "$long_run_output" "Using local human-guided-sdlc 7.8.9"
assert_contains "$long_run_output" "Starting hgsdlc application"
assert_contains "$long_run_output" "Still starting hgsdlc application"
assert_contains "$long_run_output" "Started hgsdlc application"
pid_file="$home_dir/.hgsdlc/hgsdlc.pid"
[[ -f "$pid_file" ]] || fail "expected hgsdlc run to write pid file"
app_pid="$(node -e "console.log(JSON.parse(require('fs').readFileSync(process.argv[1], 'utf8')).pid)" "$pid_file")"
health_url="$(node -e "console.log(JSON.parse(require('fs').readFileSync(process.argv[1], 'utf8')).healthUrl)" "$pid_file")"
[[ "$health_url" == "http://127.0.0.1:$run_port/actuator/health" ]] || fail "pid file must record actuator health URL, got $health_url"
kill -0 "$app_pid" 2>/dev/null || fail "pid file must point to a running application"
logs_output="$(hgsdlc logs)"
assert_contains "$logs_output" "fake java launched $jar_cache_dir/human-guided-sdlc-7.8.9.jar"
assert_contains "$logs_output" "spring profiles local,postgres"
assert_contains "$logs_output" "callback base url https://chat.example/hgsdlc"
assert_contains "$logs_output" "custom export custom-value"
assert_contains "$logs_output" "h2 console enabled false"
assert_contains "$logs_output" "lowercase export lowercase-value"
[[ "$(cat "$home_dir/.hgsdlc/forwarded-key")" == "$encryption_key" ]] || fail "run must forward the saved encryption key"
stop_output="$(hgsdlc stop)"
assert_contains "$stop_output" "Stopped hgsdlc application"
[[ ! -e "$pid_file" ]] || fail "stop must remove pid file"
rm -f "$home_dir/.hgsdlc/wait-java" "$home_dir/.hgsdlc/slow-health"

update_output="$(hgsdlc update)"
assert_contains "$update_output" "hgsdlc cli is up to date"
set +e
update_arg_output="$(hgsdlc update --dry-run 2>&1)"
update_arg_exit=$?
set -e
[[ "$update_arg_exit" -ne 0 ]] || fail "hgsdlc update must reject arguments"
assert_contains "$update_arg_output" "unknown update option: --dry-run"

"$npm_cmd" uninstall -g hgsdlc --prefix "$npm_prefix" >/dev/null
hash -r
[[ ! -e "$npm_prefix/bin/hgsdlc" ]] || fail "npm uninstall must remove hgsdlc"
[[ ! -e "$npm_prefix/bin/gigacode" ]] || fail "npm uninstall must not leave npm gigacode shim"
post_uninstall_gigacode_version="$(gigacode --version)"
assert_contains "$post_uninstall_gigacode_version" "gigacode 0.0.0"

echo "hgsdlc npm CLI tests passed"
