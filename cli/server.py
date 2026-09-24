#!/usr/bin/env python3
"""Small local distribution server for hgsdlc CLI experiments."""

from __future__ import annotations

import argparse
import gzip
import hashlib
import io
import json
import mimetypes
import re
import sys
import tarfile
import zipfile
from dataclasses import dataclass
from http import HTTPStatus
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from urllib.parse import urlparse


APP_ARTIFACT_ID = "human-guided-sdlc"
GROUP_PATH = "ru/hgd"
MANIFEST_PATH = "META-INF/MANIFEST.MF"
SPRING_BOOT_LAUNCHER = "org/springframework/boot/loader/launch/JarLauncher.class"


def sha256(payload: bytes) -> str:
    return hashlib.sha256(payload).hexdigest()


def npm_cli_version(cli_dir: Path) -> str:
    package_json = json.loads((cli_dir / "npm" / "hgsdlc-cli" / "package.json").read_text())
    return str(package_json["version"])


def gzip_tar(entries: dict[str, tuple[bytes, int]]) -> bytes:
    raw = io.BytesIO()
    with gzip.GzipFile(fileobj=raw, mode="wb", mtime=0) as gzip_file:
        with tarfile.open(fileobj=gzip_file, mode="w") as tar:
            for name, (payload, mode) in entries.items():
                info = tarfile.TarInfo(name)
                info.size = len(payload)
                info.mode = mode
                info.mtime = 0
                tar.addfile(info, io.BytesIO(payload))
    return raw.getvalue()


def npm_cli_tarball(cli_dir: Path, base_url: str) -> bytes:
    package_dir = cli_dir / "npm" / "hgsdlc-cli"
    entries: dict[str, tuple[bytes, int]] = {}
    for path in sorted(package_dir.rglob("*")):
        if not path.is_file():
            continue
        relative = path.relative_to(package_dir).as_posix()
        payload = path.read_bytes()
        if relative == "bin/hgsdlc.js":
            payload = payload.replace(b"__DISTRIBUTION_BASE_URL__", base_url.encode())
        mode = 0o755 if relative.startswith("bin/") else 0o644
        entries[f"package/{relative}"] = (payload, mode)
    return gzip_tar(entries)


def gigacode_source_dir(source: Path) -> Path:
    source = source.resolve()
    if source.is_file() or (not source.is_dir() and source.name == "cli.js"):
        return source.parent
    return source


def build_gigacode_archive(source_dir: Path) -> bytes:
    cli_js = source_dir / "cli.js"
    if not cli_js.is_file():
        raise FileNotFoundError(f"gigacode cli.js not found: {cli_js}")

    entries: dict[str, tuple[bytes, int]] = {}
    for path in sorted(source_dir.rglob("*")):
        if not path.is_file():
            continue
        relative = path.relative_to(source_dir).as_posix()
        mode = 0o755 if path.stat().st_mode & 0o111 else 0o644
        entries[relative] = (path.read_bytes(), mode)
    return gzip_tar(entries)


def stub_gigacode_archive() -> bytes:
    cli_js = f"""#!/usr/bin/env node
'use strict';

const version = 'gigacode 0.0.1';
const arg = process.argv[2] || '';
if (arg === '-v' || arg === '--version' || arg === 'version') {{
  console.log(version);
}} else {{
  console.log(`${{version}} stub`);
}}
""".encode()
    return gzip_tar({
        "cli.js": (cli_js, 0o755),
    })


def gigacode_manifest(gigacode_archive_payload: bytes, base_url: str) -> bytes:
    payload = {
        "assets": {
            "universal": {
                "url": f"{base_url}/cli/gigacode/download/universal/gigacode.tar.gz",
                "sha256": sha256(gigacode_archive_payload),
            }
        },
    }
    return json.dumps(payload, separators=(",", ":")).encode()


def cli_manifest(cli_dir: Path, base_url: str) -> bytes:
    tarball = npm_cli_tarball(cli_dir, base_url)
    version = npm_cli_version(cli_dir)
    payload = {
        "version": version,
        "tarballUrl": f"{base_url}/cli/hgsdlc-cli-latest.tgz",
        "sha256": sha256(tarball),
    }
    return json.dumps(payload, separators=(",", ":")).encode()


def maven_metadata(jar_version: str) -> bytes:
    return f"""<?xml version="1.0" encoding="UTF-8"?>
<metadata>
  <groupId>{GROUP_PATH.replace("/", ".")}</groupId>
  <artifactId>{APP_ARTIFACT_ID}</artifactId>
  <versioning>
    <latest>{jar_version}</latest>
    <release>{jar_version}</release>
    <versions>
      <version>{jar_version}</version>
    </versions>
  </versioning>
</metadata>
""".encode()


@dataclass(frozen=True)
class BackendArtifact:
    version: str
    path: Path
    checksum: str


def manifest_attributes(payload: bytes) -> dict[str, str]:
    attrs: dict[str, str] = {}
    logical_lines: list[str] = []
    current = ""
    for line in payload.decode("utf-8", errors="replace").replace("\r\n", "\n").split("\n"):
        if line.startswith(" "):
            current += line[1:]
            continue
        if current:
            logical_lines.append(current)
        current = line
    if current:
        logical_lines.append(current)
    for line in logical_lines:
        if ":" not in line:
            continue
        key, value = line.split(":", 1)
        attrs[key.strip()] = value.strip()
    return attrs


def version_key(version: str) -> tuple[tuple[int, object], ...]:
    parts: list[tuple[int, object]] = []
    for token in re.split(r"(\d+)", version):
        if not token:
            continue
        if token.isdigit():
            parts.append((0, int(token)))
        else:
            parts.append((1, token.lower()))
    return tuple(parts)


def read_backend_artifact(path: Path) -> BackendArtifact | None:
    if not path.is_file() or not zipfile.is_zipfile(path):
        return None
    try:
        with zipfile.ZipFile(path) as jar:
            names = set(jar.namelist())
            if MANIFEST_PATH not in names:
                return None
            attrs = manifest_attributes(jar.read(MANIFEST_PATH))
            version = attrs.get("Implementation-Version", "")
            title = attrs.get("Implementation-Title", "")
            has_boot_layout = (
                SPRING_BOOT_LAUNCHER in names
                and attrs.get("Main-Class") == "org.springframework.boot.loader.launch.JarLauncher"
                and attrs.get("Spring-Boot-Classes", "").startswith("BOOT-INF/classes")
            )
            if title != APP_ARTIFACT_ID or not version or not has_boot_layout:
                return None
    except (OSError, KeyError, zipfile.BadZipFile):
        return None
    return BackendArtifact(version=version, path=path, checksum=sha256(path.read_bytes()))


def discover_dist_artifact(cli_dir: Path) -> BackendArtifact:
    dist_dir = cli_dir / "dist"
    if not dist_dir.is_dir():
        raise FileNotFoundError(f"backend dist directory not found: {dist_dir}")
    artifacts = [
        artifact
        for artifact in (read_backend_artifact(path) for path in sorted(dist_dir.iterdir()))
        if artifact is not None
    ]
    if not artifacts:
        raise FileNotFoundError(f"no valid {APP_ARTIFACT_ID} JAR found in {dist_dir}")
    return max(artifacts, key=lambda artifact: (version_key(artifact.version), artifact.path.name))


def resolve_backend_artifact(cli_dir: Path) -> BackendArtifact:
    return discover_dist_artifact(cli_dir)


class DistributionHandler(BaseHTTPRequestHandler):
    server: "DistributionServer"

    def do_GET(self) -> None:
        path = urlparse(self.path).path
        if path == "/cli/health":
            self.send_bytes(b"ok", "text/plain; charset=utf-8")
            return
        if path in ("/", "/index.html"):
            self.send_file(self.server.cli_dir / "index.html")
            return
        if path == "/cli/manifest.json":
            self.send_bytes(cli_manifest(self.server.cli_dir, self.public_base_url()), "application/json; charset=utf-8")
            return
        if path == "/cli/hgsdlc-cli-latest.tgz":
            self.send_bytes(npm_cli_tarball(self.server.cli_dir, self.public_base_url()), "application/gzip")
            return
        if path in (
            "/cli/gigacode/manifest.json",
            "/cli/gigacode/download/universal/gigacode.tar.gz",
        ) and self.server.gigacode_archive_payload is None:
            self.send_error(HTTPStatus.NOT_FOUND, "GigaCode distribution is unavailable: cli.js not found")
            return
        if path == "/cli/gigacode/manifest.json":
            self.send_bytes(
                gigacode_manifest(self.server.gigacode_archive_payload, self.public_base_url()),
                "application/json; charset=utf-8",
            )
            return
        if path == "/cli/gigacode/download/universal/gigacode.tar.gz":
            self.send_bytes(self.server.gigacode_archive_payload, "application/gzip")
            return
        if path == f"/cli/repository/hgsdlc/{GROUP_PATH}/{APP_ARTIFACT_ID}/maven-metadata.xml":
            artifact = self.resolve_backend_artifact()
            if artifact is None:
                return
            self.send_bytes(maven_metadata(artifact.version), "application/xml; charset=utf-8")
            return
        checksum_version = self.artifact_jar_checksum_version(path)
        if checksum_version is not None:
            artifact = self.resolve_backend_artifact()
            if artifact is None:
                return
            if checksum_version != artifact.version:
                self.send_error(HTTPStatus.NOT_FOUND, "not found")
                return
            self.send_bytes(artifact.checksum.encode(), "text/plain; charset=utf-8")
            return
        artifact_version = self.artifact_jar_version(path)
        if artifact_version is not None:
            artifact = self.resolve_backend_artifact()
            if artifact is None:
                return
            if artifact_version != artifact.version:
                self.send_error(HTTPStatus.NOT_FOUND, "not found")
                return
            self.send_file(artifact.path)
            return
        self.send_error(HTTPStatus.NOT_FOUND, "not found")

    def log_message(self, fmt: str, *args: object) -> None:
        if self.server.verbose:
            super().log_message(fmt, *args)

    def send_file(self, path: Path) -> None:
        if not path.is_file():
            self.send_error(HTTPStatus.NOT_FOUND, "not found")
            return
        content_type = mimetypes.guess_type(path.name)[0] or "application/octet-stream"
        self.send_bytes(path.read_bytes(), content_type)

    def send_bytes(self, payload: bytes, content_type: str) -> None:
        self.send_response(HTTPStatus.OK)
        self.send_header("Content-Type", content_type)
        self.send_header("Content-Length", str(len(payload)))
        self.end_headers()
        self.wfile.write(payload)

    def resolve_backend_artifact(self) -> BackendArtifact | None:
        try:
            return resolve_backend_artifact(self.server.cli_dir)
        except (FileNotFoundError, ValueError) as error:
            self.send_error(HTTPStatus.NOT_FOUND, str(error))
            return None

    def public_base_url(self) -> str:
        host = self.headers.get("X-Forwarded-Host") or self.headers.get("Host")
        if host:
            proto = self.headers.get("X-Forwarded-Proto") or "http"
            return f"{proto}://{host}"
        server_host, server_port = self.server.server_address
        return f"http://{server_host}:{server_port}"

    @staticmethod
    def artifact_jar_version(path: str) -> str | None:
        pattern = (
            rf"^/cli/repository/hgsdlc/{GROUP_PATH}/{APP_ARTIFACT_ID}/"
            rf"([^/]+)/{APP_ARTIFACT_ID}-\1\.jar$"
        )
        match = re.match(pattern, path)
        if match is None:
            return None
        return match.group(1)

    @staticmethod
    def artifact_jar_checksum_version(path: str) -> str | None:
        pattern = (
            rf"^/cli/repository/hgsdlc/{GROUP_PATH}/{APP_ARTIFACT_ID}/"
            rf"([^/]+)/{APP_ARTIFACT_ID}-\1\.jar\.sha256$"
        )
        match = re.match(pattern, path)
        if match is None:
            return None
        return match.group(1)


class DistributionServer(ThreadingHTTPServer):
    def __init__(
        self,
        server_address: tuple[str, int],
        handler_class: type[BaseHTTPRequestHandler],
        cli_dir: Path,
        gigacode_archive_payload: bytes | None,
        verbose: bool,
    ) -> None:
        super().__init__(server_address, handler_class)
        self.cli_dir = cli_dir
        self.gigacode_archive_payload = gigacode_archive_payload
        self.verbose = verbose


def parse_args() -> argparse.Namespace:
    parser = argparse.ArgumentParser(description="Serve hgsdlc install assets and a local Maven-compatible repository.")
    parser.add_argument("--host", default="127.0.0.1", help="Host to bind (default: 127.0.0.1)")
    parser.add_argument("--port", type=int, default=8081, help="Port to bind (default: 8081)")
    parser.add_argument("--cli-js", type=Path, help="GigaCode cli.js or directory to package (default: dist/gigacode/cli.js); warns if missing")
    parser.add_argument("--test", action="store_true", help="Serve stub gigacode data without checking local gigacode installation")
    parser.add_argument("--verbose", action="store_true", help="Print HTTP access logs")
    return parser.parse_args()


def main() -> None:
    args = parse_args()
    cli_dir = Path(__file__).resolve().parent
    if args.test:
        gigacode_source = None
        gigacode_archive_payload = stub_gigacode_archive()
    else:
        gigacode_source = gigacode_source_dir(args.cli_js or (cli_dir / "dist" / "gigacode"))
        cli_js = gigacode_source / "cli.js"
        try:
            if cli_js.is_file():
                gigacode_archive_payload = build_gigacode_archive(gigacode_source)
            else:
                gigacode_archive_payload = None
                print(
                    f"[WARN] GigaCode cli.js not found: {cli_js}; GigaCode distribution is unavailable. "
                    "Place the distribution in this directory and restart the server.",
                    file=sys.stderr,
                    flush=True,
                )
        except OSError as error:
            raise SystemExit(f"gigacode packaging failed: {error}") from error

    server = DistributionServer(
        (args.host, args.port),
        DistributionHandler,
        cli_dir,
        gigacode_archive_payload,
        args.verbose,
    )
    host, port = server.server_address
    print(f"Serving hgsdlc CLI server on http://{host}:{port}", flush=True)
    print(f"Resolving {APP_ARTIFACT_ID} JAR from {cli_dir / 'dist'} on demand", flush=True)
    if args.test:
        print("Serving stub gigacode", flush=True)
    elif gigacode_archive_payload is not None:
        print(f"Serving gigacode from {gigacode_source}", flush=True)
    print(
        f"Install npm CLI with: npm exec --yes --package=http://{host}:{port}/cli/hgsdlc-cli-latest.tgz -- hgsdlc install",
        flush=True,
    )
    if gigacode_archive_payload is not None:
        print("Optional managed agent setup: hgsdlc setup", flush=True)
    try:
        server.serve_forever()
    except KeyboardInterrupt:
        pass
    finally:
        server.server_close()


if __name__ == "__main__":
    main()
