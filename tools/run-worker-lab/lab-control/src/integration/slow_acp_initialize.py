"""Hold a Run's first initialize and keep a descendant alive through SIGTERM."""

import json
import os
import subprocess
import sys
import time
from pathlib import Path


control, fixture = Path(sys.argv[1]), sys.argv[2]
armed = control / "hold-next-initialize"
if not Path.cwd().name.startswith("assignment-"):
    os.execv(sys.executable, [sys.executable, fixture])
try:
    armed.unlink()
except FileNotFoundError:
    os.execv(sys.executable, [sys.executable, fixture])

request = json.loads(sys.stdin.readline())
assert request["method"] == "initialize"
child = subprocess.Popen(
    [sys.executable, "-c", "import signal,time; signal.signal(signal.SIGTERM,signal.SIG_IGN); print('ready',flush=True); time.sleep(120)"],
    stdin=subprocess.DEVNULL, stdout=subprocess.PIPE,
)
assert child.stdout.readline() == b"ready\n"
marker = control / "held.tmp"
marker.write_text(json.dumps({
    "run_id": os.environ["HGSDLC_ACP_RUN_ID"], "pid": os.getpid(),
    "child_pid": child.pid, "group": os.getpgrp(), "child_group": os.getpgid(child.pid),
}))
marker.replace(control / "held.json")
time.sleep(120)
