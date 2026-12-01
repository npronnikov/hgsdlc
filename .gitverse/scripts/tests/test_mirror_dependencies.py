"""Run the workflow runtime check without package managers or release CLI tools."""

import os
from pathlib import Path
import subprocess
import tempfile
import textwrap
import unittest


ROOT = Path(__file__).resolve().parents[3]


class MirrorDependenciesTest(unittest.TestCase):
  def run_step(self, installed):
    workflow = (ROOT / ".gitverse/workflows/mirror-to-github.yaml").read_text()
    step = workflow.split("      - name: Check mirror runtime\n", 1)[1]
    step = step.split("        run: |\n", 1)[1].split("      - name:", 1)[0]
    with tempfile.TemporaryDirectory(prefix="mirror-runtime-test-") as temp:
      for tool in installed:
        path = Path(temp) / tool
        path.write_text("#!/bin/bash\nexit 0\n")
        path.chmod(0o755)
      return subprocess.run(["/bin/bash", "-c", textwrap.dedent(step)],
        cwd=ROOT, env=dict(os.environ, PATH=temp), capture_output=True, text=True, timeout=10)

  def test_runtime_requires_no_package_manager_or_release_cli(self):
    result = self.run_step(("python3", "git", "bash", "base64"))
    self.assertEqual(result.returncode, 0, result.stderr)

  def test_missing_python_fails_immediately_with_actionable_message(self):
    result = self.run_step(("git", "bash", "base64"))
    self.assertNotEqual(result.returncode, 0)
    self.assertIn("Missing commands in runner image: python3", result.stderr)


if __name__ == "__main__":
  unittest.main()
