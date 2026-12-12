"""Prepare only allowlisted desktop assets and publish them as one GitHub release."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import platform
import re
import shutil
import subprocess
import sys
import tomllib

ROOT = Path(__file__).resolve().parents[1]
REPO = "remygin/hgsdlc-desktop-releases"
URL = f"https://github.com/{REPO}/releases"
CONFIG = json.loads((ROOT / "src-tauri/tauri.conf.json").read_text())
VERSION = CONFIG["version"]
TARGETS = {
    "darwin-aarch64": ("macos", ".app.tar.gz"),
    "darwin-x86_64": ("macos", ".app.tar.gz"),
    "windows-x86_64": ("nsis", ".exe"),
    "linux-x86_64": ("appimage", ".AppImage"),
}


def validate(tag):
    if not re.fullmatch(r"(0|[1-9]\d*)\.(0|[1-9]\d*)\.(0|[1-9]\d*)", VERSION):
        raise ValueError("Stable version required")
    cargo = tomllib.loads((ROOT / "src-tauri/Cargo.toml").read_text())
    if tag != f"desktop-v{VERSION}" or cargo["package"]["version"] != VERSION:
        raise ValueError("GitVerse tag, Cargo.toml and tauri.conf.json must agree")
    updater = CONFIG["plugins"]["updater"]
    if updater["endpoints"] != [f"{URL}/latest/download/latest.json"] or not updater.get("requireSignedVersion"):
        raise ValueError("Invalid updater channel")
    return (ROOT / f"releases/{VERSION}.md").read_text(encoding="utf-8").strip()


def prefix(target):
    return f"HG-SDLC-Desktop-{VERSION}-{target}"


def stage(directory, target, bundle_dir=None):
    arch = platform.machine().lower()
    local = {"win32": "windows"}.get(sys.platform, sys.platform)
    arch = {"arm64": "aarch64", "amd64": "x86_64"}.get(arch, arch)
    if target != f"{local}-{arch}" and bundle_dir is None:
        raise ValueError("Cross builds must supply their target-specific --bundle-dir")
    folder, ext = TARGETS[target]
    bundle = (bundle_dir or ROOT / "src-tauri/target/release/bundle") / folder
    matches = list(bundle.glob(f"*{ext}"))
    if len(matches) != 1:
        raise ValueError(f"Expected one {ext} in {bundle}. Use a clean release build.")
    directory.mkdir(parents=True, exist_ok=True)
    for suffix in ("", ".sig"):
        shutil.copyfile(str(matches[0]) + suffix, directory / (prefix(target) + ext + suffix))
    if target.startswith("darwin-"):
        app = bundle / "HG SDLC Desktop.app"
        expected_arch = "arm64" if target == "darwin-aarch64" else "x86_64"
        subprocess.run(["lipo", "-verify_arch", expected_arch, app / "Contents/MacOS/hg-sdlc-desktop"], check=True)
        subprocess.run(["codesign", "--verify", "--deep", "--strict", app], check=True)
        # Build the installer from the same signed application as the update archive.
        import tempfile
        with tempfile.TemporaryDirectory(dir=ROOT / "build") as tmp:
            subprocess.run(["ditto", app, Path(tmp) / app.name], check=True)
            (Path(tmp) / "Applications").symlink_to("/Applications")
            subprocess.run(["hdiutil", "create", "-volname", "HG SDLC Desktop", "-srcfolder",
                            tmp, "-format", "UDZO", directory / (prefix(target) + ".dmg")], check=True)
        env = os.environ.copy()
        key = env.get("TAURI_SIGNING_PRIVATE_KEY", "")
        if key and len(key) < 260 and Path(key).is_file():
            env["TAURI_SIGNING_PRIVATE_KEY_PATH"] = env.pop("TAURI_SIGNING_PRIVATE_KEY")
        subprocess.run(["node", ROOT / "node_modules/@tauri-apps/cli/tauri.js", "signer", "sign",
                        "--app-version", VERSION, directory / (prefix(target) + ".dmg")],
                       check=True, env=env, stdout=subprocess.DEVNULL)


def manifest(directory, targets, notes):
    platforms = {}
    files = []
    for target in targets:
        name = prefix(target) + TARGETS[target][1]
        package = directory / name
        sig = directory / (name + ".sig")
        files.extend([package, sig])
        if target.startswith("darwin-"):
            files.extend(directory / (prefix(target) + ext) for ext in (".dmg", ".dmg.sig"))
        platforms[target] = {
            "signature": sig.read_text(encoding="ascii").strip(),
            "url": f"{URL}/download/v{VERSION}/{name}",
        }
        if not platforms[target]["signature"]:
            raise ValueError("Missing signature")
    for path in files:
        if path.is_symlink() or not path.is_file() or not path.stat().st_size:
            raise ValueError(f"Missing or unsafe asset: {path.name}")
    index = directory / "latest.json"
    index.write_text(json.dumps({"version": VERSION, "notes": notes, "platforms": platforms},
                                ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    files.append(index)
    sums = directory / "SHA256SUMS"
    sums.write_text("".join(f"{hashlib.sha256(p.read_bytes()).hexdigest()}  {p.name}\n" for p in files),
                    encoding="ascii")
    return [*files, sums]


def publish(files):
    def gh(*args):
        return subprocess.check_output(["gh", *args], text=True).strip()

    # Never move latest backwards or replace an existing published version.
    versions = gh("api", f"repos/{REPO}/releases", "--paginate", "--jq", ".[].tag_name")
    for old in versions.splitlines():
        if re.fullmatch(r"v\d+\.\d+\.\d+", old) and tuple(map(int, old[1:].split("."))) >= tuple(map(int, VERSION.split("."))):
            raise ValueError(f"Release {old} already exists or is newer")
    tag = f"v{VERSION}"
    gh("release", "create", tag, "--repo", REPO, "--target", "main", "--draft",
       "--title", f"HG SDLC Desktop {VERSION}", "--notes-file", ROOT / f"releases/{VERSION}.md", *files)
    assets = json.loads(gh("release", "view", tag, "--repo", REPO, "--json", "assets"))["assets"]
    if {a["name"]: a["size"] for a in assets} != {f.name: f.stat().st_size for f in files}:
        raise ValueError("Incomplete draft, refusing to publish")
    for asset in assets:
        path = next(f for f in files if f.name == asset["name"])
        if asset.get("digest") and asset["digest"] != "sha256:" + hashlib.sha256(path.read_bytes()).hexdigest():
            raise ValueError("Remote checksum mismatch")
    print(gh("release", "edit", tag, "--repo", REPO, "--draft=false", "--latest"))


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("action", choices=["validate", "stage", "publish"])
    parser.add_argument("--tag", required=True)
    parser.add_argument("--target", choices=TARGETS)
    parser.add_argument("--bundle-dir", type=Path, help="Tauri bundle directory for an explicit build target")
    parser.add_argument("--dir", type=Path, default=ROOT / "build/release")
    args = parser.parse_args()
    notes = validate(args.tag)
    if args.action == "stage":
        if not args.target:
            parser.error("stage requires --target")
        stage(args.dir, args.target, args.bundle_dir)
        manifest(args.dir, [args.target], notes)
    elif args.action == "publish":
        if args.target and (VERSION, args.target) != ("0.1.4", "darwin-aarch64"):
            parser.error("Only the initial Apple Silicon release may omit other platforms")
        publish(manifest(args.dir, [args.target] if args.target else TARGETS, notes))
