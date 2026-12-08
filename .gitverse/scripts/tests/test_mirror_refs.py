"""Run the shipped ref script against disposable local Git repositories."""

import os
from pathlib import Path
import subprocess
import tempfile
import unittest


SCRIPT = Path(__file__).resolve().parents[1] / "mirror-refs.sh"


class MirrorRefsTest(unittest.TestCase):
  def git(self, directory, *args):
    result = subprocess.run(["git", "-C", str(directory), *args], text=True, capture_output=True)
    self.assertEqual(result.returncode, 0, result.stderr)
    return result.stdout.strip()

  def test_branches_tags_and_namespace_transitions_are_mirrored(self):
    with tempfile.TemporaryDirectory(prefix="mirror-refs-test-") as temp:
      root = Path(temp)
      source, target = root / "source", root / "target"
      source.mkdir()
      target.mkdir()
      self.git(source, "init", "-b", "master")
      self.git(target, "init", "--bare")
      self.git(source, "config", "user.name", "Mirror test")
      self.git(source, "config", "user.email", "test@example.invalid")
      (source / "file").write_text("data")
      self.git(source, "add", ".")
      self.git(source, "-c", "commit.gpgsign=false", "commit", "-m", "initial")
      self.git(source, "branch", "a")
      self.git(source, "tag", "--no-sign", "a")
      self.git(source, "tag", "--no-sign", "-a", "annotated", "-m", "tag message")
      for index, name in enumerate(("a", "a/b", "a")):
        if index:
          previous = "a" if name == "a/b" else "a/b"
          self.git(source, "branch", "-D", previous)
          self.git(source, "tag", "-d", previous)
          self.git(source, "branch", name)
          self.git(source, "tag", "--no-sign", name)
        job = root / f"job-{index}"
        job.mkdir()
        self.git(job, "init")
        self.git(job, "remote", "add", "origin", str(source))
        self.git(job, "config", f"url.{target}.insteadOf", "https://github.com/test/mirror.git")
        result = subprocess.run(["bash", str(SCRIPT)], cwd=job,
          env=dict(os.environ, GH_TOKEN="dummy", GH_REPO="test/mirror"),
          capture_output=True, text=True, timeout=15)
        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
        args = ("for-each-ref", "--format=%(refname) %(objectname)", "refs/heads/", "refs/tags/")
        self.assertEqual(self.git(source, *args), self.git(target, *args))


if __name__ == "__main__":
  unittest.main()
