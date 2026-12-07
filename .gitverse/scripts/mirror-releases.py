#!/usr/bin/env python3
"""Mirror public GitVerse releases using only the Python standard library."""

import argparse
from contextlib import ExitStack
import hashlib
from http.client import HTTPException
import json
import os
from pathlib import Path
import re
import shutil
import sys
import tempfile
import time
from urllib.error import HTTPError, URLError
from urllib.parse import parse_qsl, quote, urlencode, urlsplit
from urllib.request import HTTPRedirectHandler, Request, build_opener


class MirrorError(Exception):
  """A failure safe to display in CI (no credentials or response bodies)."""


class ApiError(MirrorError):
  def __init__(self, service, status, method, url):
    self.status = status
    parsed = urlsplit(url)
    # Download URLs may contain signed credentials. Report only the path and
    # pagination parameters, never headers, userinfo, arbitrary queries or bodies.
    pagination = urlencode([(key, value) for key, value in parse_qsl(parsed.query)
                            if key in ("page", "per_page")])
    endpoint = parsed.path + (f"?{pagination}" if pagination else "")
    super().__init__(f"{service} API returned HTTP {status} ({method} {endpoint})")


def origin(url):
  parsed = urlsplit(url)
  return parsed.scheme, parsed.hostname, parsed.port


class SafeRedirects(HTTPRedirectHandler):
  def redirect_request(self, request, response, code, message, headers, url):
    if urlsplit(url).scheme not in ("http", "https") or (
        urlsplit(request.full_url).scheme == "https" and urlsplit(url).scheme != "https"):
      raise MirrorError("Refusing an unsafe download redirect")
    if request.get_method() != "GET":
      raise MirrorError("Refusing to redirect an API write")
    redirected = super().redirect_request(request, response, code, message, headers, url)
    if redirected and origin(request.full_url) != origin(url):
      redirected.remove_header("Authorization")
    return redirected


class Api:
  def __init__(self, base, token, repository, service, uploads="https://uploads.github.com"):
    if not token:
      raise MirrorError(f"Missing {service} token")
    if not re.fullmatch(r"[\w.-]+/[\w.-]+", repository):
      raise MirrorError(f"Invalid {service} repository: expected owner/name")
    self.base = base.rstrip("/")
    self.uploads = uploads.rstrip("/")
    self.repository = repository
    self.service = service
    self.headers = {
      "Authorization": f"Bearer {token}",
      "Accept": ("application/vnd.gitverse.object+json;version=latest" if service == "gitverse"
                 else "application/vnd.github+json"),
      "User-Agent": "hgsdlc-repository-mirror",
    }
    self.opener = build_opener(SafeRedirects())

  def url(self, endpoint, upload=False):
    base = self.uploads if upload else self.base
    repository_url = f"{base}/repos/{self.repository}"
    return f"{repository_url}/{endpoint}" if endpoint else repository_url

  def request(self, method, url, data=None, destination=None, binary=False):
    headers = dict(self.headers)
    if destination is not None:
      headers["Accept"] = "application/octet-stream"
    if data is not None:
      headers["Content-Type"] = "application/octet-stream" if binary else "application/json"
      headers["Content-Length"] = str(data.stat().st_size if binary else len(data))
    for attempt in range(4):
      try:
        with ExitStack() as stack:
          payload = stack.enter_context(data.open("rb")) if binary else data
          request = Request(url, data=payload, headers=headers, method=method)
          response = stack.enter_context(self.opener.open(request, timeout=60))
          if destination is not None:
            output = stack.enter_context(destination.open("wb"))
            shutil.copyfileobj(response, output, length=1024 * 1024)
            return None
          content = response.read()
          if not content:
            return None
          try:
            return json.loads(content)
          except (ValueError, UnicodeError) as error:
            raise MirrorError(f"Invalid JSON from {self.service} API") from error
      except HTTPError as error:
        status = error.code
        error.close()
        if method != "GET" or status not in (429, 500, 502, 503, 504) or attempt == 3:
          raise ApiError(self.service, status, method, url) from None
      except (URLError, OSError, HTTPException):
        if method != "GET" or attempt == 3:
          raise MirrorError(f"Network failure contacting {self.service} API") from None
      time.sleep(2 ** attempt)

  def json(self, endpoint, method="GET", data=None):
    encoded = json.dumps(data, ensure_ascii=False).encode() if data is not None else None
    return self.request(method, self.url(endpoint), data=encoded)

  def pages(self, endpoint):
    result = []
    per_page = 30
    for page in range(1, 10001):
      items = self.json(f"{endpoint}?{urlencode({'page': page, 'per_page': per_page})}")
      require(isinstance(items, list), f"Invalid {self.service} inventory")
      result.extend(items)
      # GitVerse can return 404 rather than [] past the last inventory page.
      if len(items) < per_page:
        return result
    raise MirrorError(f"Too many {self.service} inventory pages")

  def download(self, url, destination):
    parsed = urlsplit(url)
    require(origin(url) == origin(self.base) and not parsed.username and not parsed.password,
            "Asset download URL is outside the source API")
    self.request("GET", url, destination=destination)

  def upload(self, release_id, name, label, file):
    endpoint = f"releases/{release_id}/assets?{urlencode({'name': name, 'label': label})}"
    return self.request("POST", self.url(endpoint, upload=True), data=file, binary=True)


def require(condition, message):
  if not condition:
    raise MirrorError(message)


def integer(value, minimum=1):
  return type(value) is int and value >= minimum


def validate_releases(items, source=True):
  seen = set()
  for item in items:
    require(isinstance(item, dict) and integer(item.get("id")) and
            isinstance(item.get("tag_name"), str) and item["tag_name"], "Invalid release inventory")
    require(item["tag_name"] not in seen, "Duplicate release tag")
    seen.add(item["tag_name"])
    if source:
      require(all(type(item.get(key)) is bool for key in ("draft", "prerelease", "is_authorized_only"))
              and all(item.get(key) is None or isinstance(item[key], str) for key in
                      ("name", "body", "published_at", "created_at")), "Invalid source release")


def public(release):
  return release is not None and not release["draft"] and not release["is_authorized_only"]


def asset_name(name):
  if not name.startswith("gitverse-") and re.fullmatch(r"[A-Za-z0-9](?:[A-Za-z0-9._-]*[A-Za-z0-9])?", name):
    return name
  suffix = name.rsplit(".", 1)[-1] if "." in name else ""
  if not re.fullmatch(r"[A-Za-z0-9]{1,16}", suffix):
    suffix = "bin"
  return f"gitverse-{hashlib.sha256(name.encode()).hexdigest()}.{suffix}"


def digest(path):
  sha = hashlib.sha256()
  with path.open("rb") as file:
    for block in iter(lambda: file.read(1024 * 1024), b""):
      sha.update(block)
  return "sha256:" + sha.hexdigest()


class Mirror:
  def __init__(self, source, target):
    self.source = source
    self.target = target

  def current(self, tag):
    try:
      release = self.source.json("releases/tags/" + quote(tag, safe=""))
    except ApiError as error:
      if error.status == 404:
        return None
      raise
    validate_releases([release])
    require(release["tag_name"] == tag, "Source returned a different release tag")
    return release

  def remove(self, release):
    print(f"Removing obsolete release: {release['id']}")
    self.target.json(f"releases/{release['id']}", "DELETE")

  def manifest(self, release):
    assets = self.source.pages(f"releases/{release['id']}/assets")
    seen = set()
    for asset in assets:
      require(isinstance(asset, dict) and integer(asset.get("id")) and
              integer(asset.get("size"), 0), "Invalid source asset")
      name, url = asset.get("name"), asset.get("browser_download_url")
      require(isinstance(name, str) and name not in ("", ".", "..") and
              not re.search(r"[/\x00-\x1f]", name), "Invalid source asset name")
      require(name not in seen, "Duplicate source asset name")
      seen.add(name)
      require(isinstance(url, str) and origin(url) == origin(self.source.base) and
              not urlsplit(url).username and not urlsplit(url).password,
              "Asset download URL is outside the source API")
    return assets

  def stage(self, assets, directory):
    staged = []
    for index, asset in enumerate(assets):
      file = directory / str(index)
      self.source.download(asset["browser_download_url"], file)
      require(file.stat().st_size == asset["size"], "Asset size mismatch")
      staged.append((asset_name(asset["name"]), "gitverse:" + asset["name"], file, digest(file)))
    return staged

  def sync_assets(self, release_id, staged, directory):
    existing = self.target.pages(f"releases/{release_id}/assets")
    require(all(isinstance(a, dict) and integer(a.get("id")) and isinstance(a.get("name"), str)
                and (a.get("label") is None or isinstance(a["label"], str)) for a in existing),
            "Invalid target asset inventory")
    # Remove legacy normalized names before uploading any sibling that needs that name.
    names = {label: name for name, label, *_ in staged}
    for asset in list(existing):
      if asset.get("label") in names and asset["name"] != names[asset["label"]]:
        self.target.json(f"releases/assets/{asset['id']}", "DELETE")
        existing.remove(asset)
    retained = set()
    for name, label, file, sha in staged:
      old = next((a for a in existing if a.get("label") == label), None)
      if old is None:
        old = next((a for a in existing if a["name"] == name and
                    not (a.get("label") or "").startswith("gitverse:")), None)
      old_sha = old.get("digest") if old else None
      if old and not old_sha and old.get("state") != "starter":
        previous = directory / "existing"
        self.target.download(self.target.url(f"releases/assets/{old['id']}"), previous)
        old_sha = digest(previous)
      if old and old_sha == sha:
        retained.add(old["id"])
        print(f"Unchanged asset: {name}")
        continue
      # An obsolete asset may occupy the desired name under a different source label.
      conflicts = [a for a in existing if a["name"] == name or a is old]
      for asset in conflicts:
        self.target.json(f"releases/assets/{asset['id']}", "DELETE")
        existing.remove(asset)
      print(f"Uploading asset: {name}")
      uploaded = self.target.upload(release_id, name, label, file)
      require(isinstance(uploaded, dict) and integer(uploaded.get("id")), "Invalid uploaded asset")
      retained.add(uploaded["id"])
    for asset in existing:
      if asset["id"] not in retained:
        self.target.json(f"releases/assets/{asset['id']}", "DELETE")

  def sync_release(self, release, assets, target):
    tag = release["tag_name"]
    current = self.current(tag)
    if not public(current):
      if target:
        self.remove(target)
      return None
    require(current["id"] == release["id"], "Source release was replaced during synchronization")
    self.target.json("git/ref/tags/" + quote(tag, safe=""))
    with tempfile.TemporaryDirectory(prefix="mirror-release-") as temp:
      directory = Path(temp)
      staged = self.stage(assets, directory)
      # Authenticated downloads can succeed after visibility changes. Recheck before any upload.
      current = self.current(tag)
      if not public(current):
        if target:
          self.remove(target)
        return None
      require(current["id"] == release["id"], "Source release was replaced during synchronization")
      payload = dict(tag_name=tag, name=current["name"] if current.get("name") is not None else tag,
                     body=current.get("body") or "", draft=False,
                     prerelease=current["prerelease"], make_latest="false")
      if target is None:
        target = self.target.json("releases", "POST", dict(payload, draft=True))
        require(isinstance(target, dict) and integer(target.get("id")), "Invalid created release")
      self.sync_assets(target["id"], staged, directory)
      current = self.current(tag)
      if not public(current):
        self.remove(target)
        return None
      require(current["id"] == release["id"], "Source release was replaced during synchronization")
      payload.update(name=current["name"] if current.get("name") is not None else tag,
                     body=current.get("body") or "", prerelease=current["prerelease"])
      self.target.json(f"releases/{target['id']}", "PATCH", payload)
      return current, target["id"]

  def run(self):
    source = self.source.pages("releases")
    target = self.target.pages("releases")
    validate_releases(source)
    validate_releases(target, source=False)
    public_source = {r["tag_name"]: r for r in source if public(r)}
    # Complete independent revocations even when another lookup is unavailable.
    errors = []
    for release in target:
      if release["tag_name"] in public_source:
        continue
      try:
        current = self.current(release["tag_name"])
        if public(current):
          public_source[current["tag_name"]] = current
        else:
          self.remove(release)
      except MirrorError as error:
        errors.append(str(error))
    require(not errors, "; ".join(errors))
    manifests = {r["id"]: self.manifest(r) for r in public_source.values()}
    by_tag = {r["tag_name"]: r for r in target}
    synced = []
    for release in public_source.values():
      result = self.sync_release(release, manifests[release["id"]], by_tag.get(release["tag_name"]))
      if result and not result[0]["prerelease"]:
        synced.append(result)
    if synced:
      _, latest_id = max(synced, key=lambda pair: pair[0].get("published_at") or
                         pair[0].get("created_at") or "")
      self.target.json(f"releases/{latest_id}", "PATCH", {"make_latest": "true"})
    print("Release synchronization completed")


def main():
  parser = argparse.ArgumentParser(description=__doc__)
  parser.add_argument("--check-config", action="store_true", help="validate credentials without writing")
  args = parser.parse_args()
  try:
    source = Api("https://api.gitverse.ru", os.environ.get("GV_TOKEN"), os.environ.get("GV_REPO", ""), "gitverse")
    target = Api("https://api.github.com", os.environ.get("GH_TOKEN"), os.environ.get("GH_REPO", ""), "github")
    if args.check_config:
      repository = target.json("")
      require(isinstance(repository, dict) and isinstance(repository.get("full_name"), str),
              "Invalid GitHub repository response")
      print(repository["full_name"])
    else:
      Mirror(source, target).run()
  except (MirrorError, ValueError) as error:
    print(f"Mirror failed: {error}", file=sys.stderr)
    return 1
  return 0


if __name__ == "__main__":
  sys.exit(main())
