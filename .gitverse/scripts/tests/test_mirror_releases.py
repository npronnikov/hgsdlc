"""Exercise the Python mirror through real HTTP against disposable API fixtures."""

import copy
import hashlib
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import importlib.util
import json
from pathlib import Path
import threading
import unittest
from urllib.parse import parse_qs, unquote, urlsplit


SCRIPT = Path(__file__).resolve().parents[1] / "mirror-releases.py"


class MirrorReleasesTest(unittest.TestCase):
  def setUp(self):
    self.assertTrue(SCRIPT.exists(), "Python release mirror has not been implemented")
    spec = importlib.util.spec_from_file_location("mirror_releases", SCRIPT)
    self.module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(self.module)
    self.source = [self.release()]
    self.inventory = None
    self.target = []
    self.assets = {1: []}
    self.files = {}
    self.requests = []
    self.failures = {}
    self.on_download = None
    self.next_id = 100
    fixture = self

    class Handler(BaseHTTPRequestHandler):
      def log_message(self, *_):
        pass

      def do_GET(self):
        self.dispatch("GET")

      def do_POST(self):
        self.dispatch("POST")

      def do_PATCH(self):
        self.dispatch("PATCH")

      def do_DELETE(self):
        self.dispatch("DELETE")

      def dispatch(self, method):
        body = self.rfile.read(int(self.headers.get("Content-Length", 0)))
        fixture.requests.append((method, self.path, dict(self.headers), body))
        status, response, headers = fixture.respond(method, self.path, body)
        binary = isinstance(response, bytes)
        def metadata(value):
          if isinstance(value, dict):
            return {k: metadata(v) for k, v in value.items() if k != "content"}
          if isinstance(value, list):
            return [metadata(v) for v in value]
          return value
        payload = response if binary else json.dumps(metadata(response)).encode()
        self.send_response(status)
        self.send_header("Content-Type", "application/octet-stream" if binary else "application/json")
        self.send_header("Content-Length", str(len(payload)))
        for key, value in headers.items():
          self.send_header(key, value)
        self.end_headers()
        self.wfile.write(payload)

    self.server = self.start_server(Handler)
    self.base = f"http://127.0.0.1:{self.server.server_port}"
    self.gv = self.module.Api(self.base + "/gv", "source-token", "source/repo", "gitverse")
    self.gh = self.module.Api(self.base + "/gh", "target-token", "target/repo", "github",
                              uploads=self.base + "/uploads")

  def start_server(self, handler):
    server = ThreadingHTTPServer(("127.0.0.1", 0), handler)
    thread = threading.Thread(target=server.serve_forever, daemon=True)
    thread.start()
    self.addCleanup(self.close_server, server, thread)
    return server

  @staticmethod
  def close_server(server, thread):
    server.shutdown()
    server.server_close()
    thread.join()

  @staticmethod
  def release(tag="v1", id=1, **overrides):
    return dict(id=id, tag_name=tag, name="Релиз", body="notes\n\n", draft=False,
                prerelease=False, is_authorized_only=False,
                published_at="2026-12-01T10:00:00Z", **overrides)

  def add_asset(self, name="app.zip", content=b"binary", id=10, release=1):
    self.files[id] = content
    asset = dict(id=id, name=name, size=len(content),
                 browser_download_url=f"{self.base}/gv/download/{id}")
    self.assets.setdefault(release, []).append(asset)
    return asset

  def respond(self, method, url, body):
    parts = urlsplit(url)
    path = unquote(parts.path)
    query = parse_qs(parts.query)
    failure = self.failures.get((method, url), self.failures.get((method, path)))
    if isinstance(failure, list):
      failure = failure.pop(0) if failure else None
    if failure:
      return failure, {"message": "server error"}, {}
    if path.startswith("/gv/download/"):
      if self.on_download:
        self.on_download()
      return 200, self.files[int(path.rsplit("/", 1)[1])], {}
    if path.startswith("/cdn/"):
      return 200, b"binary", {}
    source = path.startswith("/gv/")
    if path == "/gh/repos/target/repo" and method == "GET":
      return 200, {"full_name": "target/repo"}, {}
    endpoint = path.split("/repos/", 1)[-1].split("/", 2)[-1]
    releases = self.source if source else self.target
    if endpoint == "releases" and method == "GET":
      data = self.inventory if source and self.inventory is not None else releases
      page = int(query.get("page", ["1"])[0])
      per_page = int(query.get("per_page", ["30"])[0])
      return 200, data[(page - 1) * per_page:page * per_page], {}
    if endpoint.startswith("releases/tags/"):
      tag = endpoint[len("releases/tags/"):]
      item = next((r for r in releases if r["tag_name"] == tag), None)
      return (200, item, {}) if item else (404, {}, {})
    if endpoint.startswith("git/ref/tags/"):
      return 200, {"ref": endpoint}, {}
    if endpoint == "releases" and method == "POST":
      self.next_id += 1
      item = dict(json.loads(body), id=self.next_id, assets=[])
      self.target.append(item)
      return 201, item, {}
    if endpoint.startswith("releases/assets/"):
      id = int(endpoint.rsplit("/", 1)[1])
      for release in self.target:
        for asset in release["assets"]:
          if asset["id"] == id:
            if method == "DELETE":
              release["assets"].remove(asset)
              return 204, b"", {}
            if asset.get("redirect"):
              return 302, b"", {"Location": asset["redirect"]}
            return 200, asset["content"], {}
      return 404, {}, {}
    if endpoint.startswith("releases/"):
      id = int(endpoint.split("/")[1])
      release = next((r for r in releases if r["id"] == id), None)
      if endpoint.endswith("/assets") and method == "GET":
        items = self.assets.get(id, []) if source else release["assets"]
        page = int(query.get("page", ["1"])[0])
        per_page = int(query.get("per_page", ["30"])[0])
        public = [{k: v for k, v in a.items() if k != "content"} for a in items]
        return 200, public[(page - 1) * per_page:page * per_page], {}
      if endpoint.endswith("/assets") and method == "POST":
        name = query["name"][0]
        if any(a["name"] == name for a in release["assets"]):
          return 422, {}, {}
        self.next_id += 1
        asset = dict(id=self.next_id, name=name, label=query["label"][0], content=body,
                     digest="sha256:" + hashlib.sha256(body).hexdigest())
        release["assets"].append(asset)
        return 201, {k: v for k, v in asset.items() if k != "content"}, {}
      if method == "PATCH" and release:
        release.update(json.loads(body))
        return 200, {k: v for k, v in release.items() if k != "assets"}, {}
      if method == "DELETE" and release:
        releases.remove(release)
        return 204, b"", {}
    return 404, {}, {}

  def sync(self):
    self.module.Mirror(self.gv, self.gh).run()

  def test_repository_configuration_uses_exact_github_route(self):
    self.assertEqual(self.gh.json("")["full_name"], "target/repo")

  def test_api_error_identifies_request_and_page_without_exposing_credentials(self):
    self.failures[("GET", "/gv/repos/source/repo/releases")] = 404
    with self.assertRaises(self.module.ApiError) as failure:
      self.gv.json("releases?page=2&per_page=30&access_token=private-query-value")
    message = str(failure.exception)
    self.assertIn("gitverse API returned HTTP 404", message)
    self.assertIn("GET /gv/repos/source/repo/releases?page=2&per_page=30", message)
    self.assertNotIn("source-token", message)
    self.assertNotIn("private-query-value", message)

  def test_short_release_page_does_not_request_missing_next_page(self):
    self.source = [self.release(f"v{id}", id) for id in range(1, 6)]
    self.failures[("GET", "/gv/repos/source/repo/releases?page=2&per_page=30")] = 404
    self.sync()
    self.assertEqual({r["tag_name"] for r in self.target},
                     {r["tag_name"] for r in self.source})
    self.assertFalse(any(p.endswith("releases?page=2&per_page=30")
                         for _, p, *_ in self.requests))

  def test_short_asset_pages_do_not_request_missing_next_page(self):
    self.add_asset()
    self.sync()
    self.failures[("GET", "/gv/repos/source/repo/releases/1/assets?page=2&per_page=30")] = 404
    target_id = self.target[0]["id"]
    self.failures[("GET", f"/gh/repos/target/repo/releases/{target_id}/assets?page=2&per_page=30")] = 404
    self.sync()
    self.assertEqual(self.target[0]["assets"][0]["content"], b"binary")

  def test_release_inventory_reads_multiple_full_pages_and_short_last_page(self):
    self.source = [self.release(f"v{id}", id) for id in range(1, 62)]
    for api in (self.gv, self.gh):
      with self.subTest(service=api.service):
        self.target = copy.deepcopy(self.source)
        self.assertEqual(api.pages("releases"), self.source)

  def test_asset_inventory_reads_multiple_pages(self):
    for id in range(1, 32):
      self.add_asset(f"app-{id}.zip", id=id)
    self.target = [dict(id=1, assets=copy.deepcopy(self.assets[1]))]
    for api in (self.gv, self.gh):
      with self.subTest(service=api.service):
        self.assertEqual(api.pages("releases/1/assets"), self.assets[1])

  def test_missing_inventory_page_fails_before_target_mutations(self):
    for page in (1, 2):
      with self.subTest(page=page):
        self.source = [self.release(f"v{id}", id) for id in range(1, 32)]
        self.target = [dict(id=100, tag_name="old", assets=[])]
        self.failures = {("GET", f"/gv/repos/source/repo/releases?page={page}&per_page=30"): 404}
        self.requests = []
        with self.assertRaises(self.module.ApiError):
          self.sync()
        self.assertEqual([r["tag_name"] for r in self.target], ["old"])
        self.assertTrue(all(method == "GET" for method, *_ in self.requests))

  def test_import_preserves_notes_binaries_and_is_idempotent(self):
    self.add_asset()
    self.sync()
    target = copy.deepcopy(self.target)
    self.assertEqual(len(target), 1)
    self.assertEqual(target[0]["body"], "notes\n\n")
    self.assertFalse(target[0]["draft"])
    self.assertEqual(target[0]["make_latest"], "true")
    self.assertEqual(target[0]["assets"][0]["content"], b"binary")
    before = len(self.requests)
    self.sync()
    self.assertEqual(self.target, target)
    self.assertFalse(any(m in ("POST", "DELETE") for m, *_ in self.requests[before:]))
    self.assertTrue(all("Authorization" in h for _, p, h, _ in self.requests if p.startswith("/gv/")))

  def test_replaces_changed_and_prunes_obsolete_assets(self):
    self.add_asset()
    self.add_asset("old.zip", b"old", id=11)
    self.sync()
    self.assets[1] = self.assets[1][:1]
    self.files[10] = b"update"
    self.sync()
    self.assertEqual([(a["name"], a["content"]) for a in self.target[0]["assets"]],
                     [("app.zip", b"update")])

  def test_digestless_existing_asset_is_downloaded_and_kept(self):
    self.add_asset()
    self.sync()
    asset = self.target[0]["assets"][0]
    del asset["digest"]
    id = asset["id"]
    self.sync()
    self.assertEqual(self.target[0]["assets"][0]["id"], id)

  def test_unsafe_names_and_legacy_normalized_collisions_converge(self):
    self.add_asset("app.zip", b"plain", id=11)
    self.add_asset(".app.zip", b"dot", id=12)
    self.target = [dict(id=100, tag_name="v1", assets=[
      dict(id=90, name="app.zip", label="gitverse:.app.zip", content=b"dot")])]
    self.sync()
    names = {a["name"] for a in self.target[0]["assets"]}
    self.assertEqual(names, {"app.zip",
      "gitverse-" + hashlib.sha256(b".app.zip").hexdigest() + ".zip"})
    target = copy.deepcopy(self.target)
    self.sync()
    self.assertEqual(self.target, target)

  def test_restricted_and_deleted_releases_are_removed(self):
    self.sync()
    self.source[0]["is_authorized_only"] = True
    self.sync()
    self.assertEqual(self.target, [])
    self.source[0]["is_authorized_only"] = False
    self.sync()
    self.source = []
    self.sync()
    self.assertEqual(self.target, [])

  def test_pagination_gap_does_not_remove_live_release(self):
    self.sync()
    self.inventory = []
    self.sync()
    self.assertEqual(len(self.target), 1)

  def test_lookup_error_does_not_block_independent_revocation(self):
    self.source = [dict(self.release(), is_authorized_only=True)]
    self.target = [dict(id=100, tag_name="deleted", assets=[]), dict(id=101, tag_name="v1", assets=[])]
    self.failures[("GET", "/gv/repos/source/repo/releases/tags/deleted")] = 403
    with self.assertRaises(self.module.MirrorError):
      self.sync()
    self.assertEqual([r["tag_name"] for r in self.target], ["deleted"])

  def test_stale_public_inventory_does_not_publish_restricted_files(self):
    self.inventory = copy.deepcopy(self.source)
    self.source[0]["is_authorized_only"] = True
    self.add_asset()
    self.sync()
    self.assertEqual(self.target, [])
    self.assertFalse(any("/download/" in p for _, p, *_ in self.requests))

  def test_visibility_change_during_download_prevents_publication(self):
    self.add_asset()
    self.on_download = lambda: self.source[0].update(is_authorized_only=True)
    self.sync()
    self.assertEqual(self.target, [])

  def test_size_mismatch_leaves_existing_target_intact(self):
    self.add_asset()
    self.sync()
    before = copy.deepcopy(self.target)
    self.files[10] = b"truncated"
    with self.assertRaises(self.module.MirrorError):
      self.sync()
    self.assertEqual(self.target, before)

  def test_missing_tag_stops_before_creating_release(self):
    self.failures[("GET", "/gh/repos/target/repo/git/ref/tags/v1")] = 404
    with self.assertRaises(self.module.MirrorError):
      self.sync()
    self.assertEqual(self.target, [])

  def test_failed_upload_leaves_new_release_draft(self):
    self.add_asset()
    self.failures[("POST", "/uploads/repos/target/repo/releases/101/assets")] = 502
    with self.assertRaises(self.module.MirrorError):
      self.sync()
    self.assertTrue(self.target[0]["draft"])
    posts = [p for m, p, *_ in self.requests if m == "POST" and p.startswith("/uploads/")]
    self.assertEqual(len(posts), 1, "Unsafe upload retries may create duplicates")

  def test_malformed_inventory_stops_before_mutations(self):
    self.sync()
    self.inventory = [dict(self.source[0], draft="false")]
    before = len(self.requests)
    with self.assertRaises(self.module.MirrorError):
      self.sync()
    self.assertFalse(any(m != "GET" for m, *_ in self.requests[before:]))

  def test_foreign_download_url_is_rejected_without_sending_token(self):
    self.add_asset()["browser_download_url"] = "https://example.invalid/stolen"
    with self.assertRaises(self.module.MirrorError):
      self.sync()
    self.assertEqual(self.target, [])

  def test_binary_redirect_to_other_origin_does_not_forward_token(self):
    self.add_asset()
    self.sync()
    asset = self.target[0]["assets"][0]
    del asset["digest"]
    cdn_server = self.start_server(self.server.RequestHandlerClass)
    asset["redirect"] = f"http://127.0.0.1:{cdn_server.server_port}/cdn/asset"
    self.sync()
    cdn = [h for _, p, h, _ in self.requests if p == "/cdn/asset"]
    self.assertEqual(len(cdn), 1)
    self.assertNotIn("Authorization", cdn[0])

  def test_latest_uses_source_publication_date_and_excludes_prereleases(self):
    self.source += [dict(self.release("v2", 2), published_at="2026-12-02T10:00:00Z"),
                    dict(self.release("v3-beta", 3), prerelease=True, published_at="2026-12-03T10:00:00Z")]
    self.sync()
    latest = next(r for r in self.target if r["make_latest"] == "true")
    self.assertEqual(latest["tag_name"], "v2")
    self.assertTrue(next(r for r in self.target if r["tag_name"] == "v3-beta")["prerelease"])

  def test_transient_read_failure_is_retried(self):
    self.failures[("GET", "/gv/repos/source/repo/releases")] = [503]
    self.sync()
    self.assertEqual(len(self.target), 1)

  def test_starter_asset_from_failed_upload_is_replaced(self):
    self.add_asset()
    self.target = [dict(id=100, tag_name="v1", assets=[
      dict(id=90, name="app.zip", label="gitverse:app.zip", content=b"", state="starter")])]
    self.failures[("GET", "/gh/repos/target/repo/releases/assets/90")] = 404
    self.sync()
    self.assertEqual(self.target[0]["assets"][0]["content"], b"binary")

  def test_large_binary_is_uploaded_without_encoding_changes(self):
    content = bytes(range(256)) * 8192
    self.add_asset(content=content)
    self.sync()
    self.assertEqual(self.target[0]["assets"][0]["content"], content)

  def test_known_revocation_runs_before_unrelated_manifest_failure(self):
    self.target = [dict(id=100, tag_name="revoked", assets=[])]
    self.failures[("GET", "/gv/repos/source/repo/releases/1/assets")] = 403
    with self.assertRaises(self.module.MirrorError):
      self.sync()
    self.assertEqual(self.target, [])


if __name__ == "__main__":
  unittest.main()
