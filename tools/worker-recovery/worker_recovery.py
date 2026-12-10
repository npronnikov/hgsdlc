#!/usr/bin/env python3
"""Node-side CONTAINER_TERMINATED evidence for the Docker Desktop acceptance lab."""

import argparse
from contextlib import contextmanager
import datetime
import json
import os
from pathlib import Path, PurePosixPath
import re
import select
import stat
import subprocess
import sys
import time
import uuid


MAX_RECORD_BYTES = 4096
MAX_CRI_BYTES = 2 * 1024 * 1024
ID = re.compile(r"[0-9a-f]{64}")
NAME = re.compile(r"[a-z0-9][a-z0-9.\-]{0,251}[a-z0-9]|[a-z0-9]")
PID_NAMESPACE = re.compile(r"pid:\[[0-9]+\]")
STAMP = re.compile(r"([0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2})(?:\.([0-9]{1,9}))?Z")
INTENT_KEYS = {
    "version", "workerId", "incarnationId", "volumeId", "containerId", "namespace",
    "podName", "podUid", "containerName", "nodeName", "volumeMount", "volumeSource",
}
BINDING_KEYS = {"intent", "nodeId", "createdAt", "startedAt", "imageRef", "pidNamespace", "boundAtNs"}


class RecoveryError(Exception):
    """The available evidence does not authorize an operation."""


def require(condition, message):
    if not condition:
        raise RecoveryError(message)


def object_value(value):
    require(isinstance(value, dict), "expected an evidence object")
    return value


def string_matches(pattern, value):
    return isinstance(value, str) and pattern.fullmatch(value) is not None


def canonical_uuid(value):
    try:
        return isinstance(value, str) and str(uuid.UUID(value)) == value
    except ValueError:
        return False


def absolute_posix(value):
    if not isinstance(value, str) or not value.startswith("/") or value.startswith("//") or "\0" in value:
        return False
    path = PurePosixPath(value)
    return path != PurePosixPath("/") and str(path) == value and ".." not in path.parts


def authority_intent(value):
    value = object_value(value)
    require(value.keys() == INTENT_KEYS and type(value["version"]) is int and value["version"] == 1,
            "unsupported or incomplete admission intent")
    worker = value["workerId"]
    require(isinstance(worker, str) and 0 < len(worker) <= 160 and worker.strip() == worker
            and not any(ord(ch) < 32 for ch in worker), "invalid worker ID")
    for key in ("incarnationId", "volumeId", "podUid"):
        require(canonical_uuid(value[key]), f"invalid {key}")
    require(string_matches(ID, value["containerId"]), "a full container ID is required")
    for key in ("namespace", "podName", "containerName", "nodeName"):
        require(string_matches(NAME, value[key]), f"invalid {key}")
    for key in ("volumeMount", "volumeSource"):
        require(absolute_posix(value[key]), f"invalid {key}")
    return value


def instant_ns(value):
    require(string_matches(STAMP, value), "invalid CRI timestamp")
    base, fraction = STAMP.fullmatch(value).groups()
    try:
        date_time = datetime.datetime.fromisoformat(base).replace(tzinfo=datetime.timezone.utc)
    except ValueError:
        raise RecoveryError("invalid CRI timestamp") from None
    epoch = datetime.datetime(1970, 1, 1, tzinfo=datetime.timezone.utc)
    seconds = (date_time - epoch) // datetime.timedelta(seconds=1)
    return seconds * 1_000_000_000 + int((fraction or "").ljust(9, "0"))


def record_for(node, intent):
    require(node.name == intent["nodeName"], "admission intent belongs to another node")
    document = object_value(node.inspect(intent["containerId"]))
    status = object_value(document.get("status"))
    info = object_value(document.get("info"))
    require(status.get("id") == intent["containerId"], "CRI returned a different container ID")
    labels = object_value(status.get("labels"))
    for label, key in (
        ("io.kubernetes.pod.namespace", "namespace"), ("io.kubernetes.pod.name", "podName"),
        ("io.kubernetes.pod.uid", "podUid"), ("io.kubernetes.container.name", "containerName"),
    ):
        require(labels.get(label) == intent[key], f"CRI {key} mismatch")
    require(object_value(status.get("metadata")).get("name") == intent["containerName"],
            "CRI container metadata mismatch")
    mounts = status.get("mounts")
    require(isinstance(mounts, list), "CRI volume mounts unavailable")
    matching = [object_value(mount) for mount in mounts
                if object_value(mount).get("containerPath") == intent["volumeMount"]]
    require(len(matching) == 1, "CRI workspace mount is missing or ambiguous")
    mount = matching[0]
    require(mount.get("hostPath") == intent["volumeSource"] and mount.get("readonly") is False
            and mount.get("propagation") == "PROPAGATION_PRIVATE", "CRI workspace mount mismatch")
    spec = object_value(info.get("runtimeSpec"))
    namespaces = object_value(spec.get("linux")).get("namespaces")
    require(isinstance(namespaces, list), "CRI Linux namespaces unavailable")
    pid_namespaces = [object_value(namespace) for namespace in namespaces
                      if object_value(namespace).get("type") == "pid"]
    require(len(pid_namespaces) == 1 and pid_namespaces[0].get("path", "") == "",
            "CRI did not configure a private PID namespace")
    args = object_value(spec.get("process")).get("args")
    require(isinstance(args, list) and args[:2] == ["/usr/bin/tini", "--"],
            "unexpected container init command")
    require(0 < instant_ns(status.get("createdAt")) <= instant_ns(status.get("startedAt")),
            "invalid CRI creation/start sequence")
    require(isinstance(status.get("imageRef"), str) and status["imageRef"], "CRI image identity unavailable")
    return status, info


def check_running(node, intent):
    status, info = record_for(node, intent)
    pid = info.get("pid")
    require(status.get("state") == "CONTAINER_RUNNING" and type(pid) is int and pid > 1
            and status.get("finishedAt") in ("0001-01-01T00:00:00Z", "1970-01-01T00:00:00Z"),
            "can only bind a live running container")
    return status, pid


def check_saved_binding(record, incarnation):
    require(record.keys() == BINDING_KEYS, "invalid saved admission binding")
    intent = authority_intent(record["intent"])
    require(intent["incarnationId"] == incarnation, "binding belongs to another incarnation")
    bound = record["boundAtNs"]
    require(string_matches(ID, record["nodeId"]) and string_matches(PID_NAMESPACE, record["pidNamespace"])
            and type(bound) is int and 0 < instant_ns(record["createdAt"]) <= instant_ns(record["startedAt"]) <= bound
            and isinstance(record["imageRef"], str) and record["imageRef"], "invalid saved container identity")
    return intent


def bind(node, intent, bindings, now_ns=time.time_ns):
    """Record a binding for a live container whose admission is held by the trusted caller."""
    intent = authority_intent(intent)
    incarnation = intent["incarnationId"]
    with trusted_directory(bindings) as (directory, _):
        filename = incarnation + ".json"
        existing = read_record(directory, filename, missing_ok=True)
        node_id = node.identity()
        if existing is not None:
            require(check_saved_binding(existing, incarnation) == intent and existing["nodeId"] == node_id,
                    "an immutable binding already exists for a different admission")
            os.fsync(directory)
            return existing
        status, pid = check_running(node, intent)
        pid_namespace = node.verify_init(pid)
        confirmed, still_pid = check_running(node, intent)
        require(node_id == node.identity() and still_pid == pid
                and all(status[key] == confirmed[key] for key in ("createdAt", "startedAt", "imageRef")),
                "container changed while verifying its live init")
        binding = {
            "intent": intent,
            "nodeId": node_id,
            "createdAt": confirmed["createdAt"],
            "startedAt": confirmed["startedAt"],
            "imageRef": confirmed["imageRef"],
            "pidNamespace": pid_namespace,
            "boundAtNs": now_ns(),
        }
        check_saved_binding(binding, incarnation)
        publish_once(directory, filename, binding, 0o600)
        return binding


def publish_admission(node, incarnation, bindings, admissions):
    require(canonical_uuid(incarnation), "invalid incarnation ID")
    with trusted_directory(bindings) as (source, source_path), trusted_directory(admissions) as (target, target_path):
        require(separate_directories(source_path, target_path), "binding and admission directories must be separate")
        filename = incarnation + ".json"
        binding = read_record(source, filename)
        intent = check_saved_binding(binding, incarnation)
        require(node.identity() == binding["nodeId"], "the trusted node instance changed")
        live_binding_pid(node, intent, binding)
        publish_once(target, filename, admission_receipt(intent), 0o444)
        return target_path / filename


def publish(node, incarnation, bindings, proofs):
    require(canonical_uuid(incarnation), "invalid incarnation ID")
    with trusted_directory(bindings) as (source, source_path), trusted_directory(proofs) as (target, target_path):
        require(separate_directories(source_path, target_path), "binding and proof directories must be separate")
        filename = incarnation + ".json"
        binding = read_record(source, filename)
        intent = check_saved_binding(binding, incarnation)
        require(node.identity() == binding["nodeId"], "the trusted node instance changed")
        status, info = record_for(node, intent)
        require(status.get("state") == "CONTAINER_EXITED" and type(info.get("pid")) is int
                and info["pid"] == 0 and type(status.get("exitCode")) is int,
                "exact CRI container has no terminal exit evidence")
        require(all(status[key] == binding[key] for key in ("createdAt", "startedAt", "imageRef"))
                and instant_ns(status.get("finishedAt")) > binding["boundAtNs"]
                and node.identity() == binding["nodeId"], "termination does not match the saved live binding")
        publish_once(target, filename, termination_proof(intent), 0o444)
        return target_path / filename


def live_binding_pid(node, intent, binding):
    status, pid = check_running(node, intent)
    require(all(status[key] == binding[key] for key in ("createdAt", "startedAt", "imageRef")),
            "live container does not match the saved binding")
    return pid


def admission_receipt(intent):
    return {
        "version": 1,
        "workerId": intent["workerId"],
        "incarnationId": intent["incarnationId"],
        "volumeId": intent["volumeId"],
        "kind": "LIVE_CONTAINER_BOUND",
        "podUid": intent["podUid"],
        "containerId": intent["containerId"],
    }


def termination_proof(intent):
    return {
        "version": 1,
        "workerId": intent["workerId"],
        "incarnationId": intent["incarnationId"],
        "volumeId": intent["volumeId"],
        "kind": "CONTAINER_TERMINATED",
    }


def separate_directories(first, second):
    return not first.is_relative_to(second) and not second.is_relative_to(first)


def observe_node_exit(node, intent, bindings, admissions, proofs, observer_image, on_armed):
    """Issue a fresh admission with a live kernel witness and await exact node loss."""
    intent = authority_intent(intent)
    incarnation = intent["incarnationId"]
    filename = incarnation + ".json"
    with trusted_directory(bindings) as (source, source_path), \
            trusted_directory(admissions) as (admission, admission_path), \
            trusted_directory(proofs) as (target, target_path):
        require(separate_directories(source_path, target_path)
                and separate_directories(source_path, admission_path)
                and target_path != admission_path, "binding, admission and proof directories must be separate")
        require(read_record(admission, filename, missing_ok=True) is None,
                "cannot arm a witness for an already admitted incarnation")
        require(read_record(target, filename, missing_ok=True) is None,
                "cannot arm a witness for an incarnation with an existing proof")

        epoch = node.epoch()
        binding = bind(node, intent, source_path)
        require(binding["nodeId"] == epoch[0], "the trusted node instance changed")
        pid = live_binding_pid(node, intent, binding)
        with node.exit_observer(observer_image, epoch[1], pid, binding["pidNamespace"]) as observer:
            require(live_binding_pid(node, intent, binding) == pid and node.epoch() == epoch,
                    "Docker or CRI generation changed while arming the node exit observer")
            require(read_record(source, filename) == binding, "the saved live binding changed")
            require(read_record(admission, filename, missing_ok=True) is None,
                    "cannot arm a witness for an already admitted incarnation")
            observer.confirm()
            publish_once(admission, filename, admission_receipt(intent), 0o444)
            on_armed(incarnation, admission_path / filename)
            observer.wait_for_exit()
            require(read_record(source, filename) == binding, "the saved live binding changed")
            publish_once(target, filename, termination_proof(intent), 0o444)
            return target_path / filename


@contextmanager
def trusted_directory(path):
    path = Path(path).absolute()
    require(path == path.resolve(strict=True), "trusted directory must not contain symlinks or aliases")
    directory = os.open(path, os.O_RDONLY | os.O_DIRECTORY | os.O_NOFOLLOW)
    try:
        metadata = os.fstat(directory)
        require(metadata.st_uid == os.geteuid() and metadata.st_mode & 0o022 == 0,
                "trusted directory must belong to the publisher and have no group/other write access")
        yield directory, path
    finally:
        os.close(directory)


def unique_pairs(items):
    result = dict(items)
    require(len(result) == len(items), "duplicate evidence property")
    return result


def decode_record(contents):
    try:
        return object_value(json.loads(contents.decode("utf-8"), object_pairs_hook=unique_pairs))
    except (ValueError, RecursionError):
        raise RecoveryError("invalid evidence JSON") from None


def read_record(directory, filename, missing_ok=False):
    try:
        descriptor = os.open(filename, os.O_RDONLY | os.O_NOFOLLOW | os.O_NONBLOCK, dir_fd=directory)
    except FileNotFoundError:
        if missing_ok:
            return None
        raise RecoveryError("no trusted prior admission binding") from None
    except OSError:
        raise RecoveryError("cannot read trusted evidence") from None
    with os.fdopen(descriptor, "rb") as source:
        metadata = os.fstat(source.fileno())
        require(stat.S_ISREG(metadata.st_mode) and metadata.st_uid == os.geteuid()
                and metadata.st_mode & 0o022 == 0, "unsafe evidence file")
        contents = source.read(MAX_RECORD_BYTES + 1)
    require(len(contents) <= MAX_RECORD_BYTES, "evidence file is too large")
    return decode_record(contents)


def encode_record(value):
    return (json.dumps(value, separators=(",", ":"), sort_keys=True) + "\n").encode()


def publish_once(directory, filename, value, mode):
    encoded = encode_record(value)
    require(len(encoded) <= MAX_RECORD_BYTES, "evidence record is too large")
    pending = f".{uuid.uuid4()}.pending"
    descriptor = os.open(pending, os.O_WRONLY | os.O_CREAT | os.O_EXCL | os.O_NOFOLLOW, 0o600, dir_fd=directory)
    try:
        with os.fdopen(descriptor, "wb") as target:
            target.write(encoded)
            target.flush()
            os.fchmod(target.fileno(), mode)
            os.fsync(target.fileno())
        try:
            os.link(pending, filename, src_dir_fd=directory, dst_dir_fd=directory, follow_symlinks=False)
        except FileExistsError:
            require(encode_record(read_record(directory, filename)) == encoded,
                    "an immutable, different evidence record already exists")
    finally:
        os.unlink(pending, dir_fd=directory)
    os.fsync(directory)


class DockerDesktopNode:
    def __init__(self, name):
        require(string_matches(NAME, name), "invalid Docker Desktop node name")
        self.name = name

    def call(self, *arguments):
        try:
            result = subprocess.run(
                ["docker", "--context", "desktop-linux", *arguments],
                stdout=subprocess.PIPE, stderr=subprocess.DEVNULL, check=True, timeout=8,
            )
        except (OSError, subprocess.SubprocessError):
            raise RecoveryError("local Docker Desktop node or exact CRI status unavailable") from None
        require(len(result.stdout) <= MAX_CRI_BYTES, "node response is too large")
        return result.stdout

    def identity(self):
        value = self.call("inspect", "--type", "container", "--format", "{{.Id}}", self.name).decode().strip()
        require(string_matches(ID, value), "could not establish the Docker Desktop node identity")
        return value

    def epoch(self):
        template = ('{"id":{{json .Id}},"pid":{{json .State.Pid}},'
                    '"startedAt":{{json .State.StartedAt}},"running":{{json .State.Running}}}')
        state = decode_record(self.call("inspect", "--type", "container", "--format", template, self.name))
        node_id, pid, started = state.get("id"), state.get("pid"), state.get("startedAt")
        require(string_matches(ID, node_id) and type(pid) is int and pid > 1
                and state.get("running") is True and instant_ns(started) > 0,
                "could not establish a live Docker Desktop node epoch")
        return node_id, pid, started

    @contextmanager
    def exit_observer(self, image, node_pid, worker_pid, worker_namespace):
        require(image and not image.startswith("-"), "a local trusted observer image is required")
        process = subprocess.Popen(
            ["docker", "--context", "desktop-linux", "run", "--rm", "--interactive", "--pull=never",
             "--pid=host", "--cap-drop=ALL", "--cap-add=SYS_PTRACE", "--security-opt=no-new-privileges",
             "--network=none", "--read-only", "--user", "0:0", "--entrypoint", "/node-exit-observer",
             image, str(node_pid), str(worker_pid), worker_namespace],
            stdin=subprocess.PIPE, stdout=subprocess.PIPE,
        )
        with process:
            try:
                observer = NodeExitObserver(process)
                observer.expect(b"READY", timeout=20)
                yield observer
            finally:
                process.stdin.close()
                try:
                    process.wait(timeout=5)
                except subprocess.TimeoutExpired:
                    process.terminate()
                    try:
                        process.wait(timeout=5)
                    except subprocess.TimeoutExpired:
                        process.kill()

    def inspect(self, container):
        return decode_record(self.call("exec", self.name, "crictl", "inspect", "-o", "json", container))

    def verify_init(self, pid):
        process = f"/proc/{pid}"
        comm = self.call("exec", self.name, "cat", f"{process}/comm").decode().strip()
        status = self.call("exec", self.name, "cat", f"{process}/status").decode()
        namespace = self.call("exec", self.name, "readlink", f"{process}/ns/pid").decode().strip()
        outer = self.call("exec", self.name, "readlink", "/proc/self/ns/pid").decode().strip()
        nspid = next((line.split()[1:] for line in status.splitlines() if line.startswith("NSpid:")), [])
        require(comm == "tini" and len(nspid) > 1 and nspid[-1] == "1"
                and string_matches(PID_NAMESPACE, namespace) and string_matches(PID_NAMESPACE, outer)
                and namespace != outer, "node did not observe Tini as PID 1 of a private child namespace")
        return namespace


class NodeExitObserver:
    def __init__(self, process):
        self.process = process
        self.pending = b""

    def expect(self, message, timeout=None):
        deadline = None if timeout is None else time.monotonic() + timeout
        descriptor = self.process.stdout.fileno()
        while b"\n" not in self.pending:
            remaining = None if deadline is None else max(0, deadline - time.monotonic())
            ready, _, _ = select.select([descriptor], [], [], remaining)
            require(ready, "node exit observer stopped responding")
            chunk = os.read(descriptor, 64)
            require(chunk, "node exit observer was lost")
            self.pending += chunk
            require(len(self.pending) <= 64, "invalid response from the node exit observer")
        line, self.pending = self.pending.split(b"\n", 1)
        require(line == message, "unexpected response from the node exit observer")

    def confirm(self):
        self.process.stdin.write(b"CONFIRM\n")
        self.process.stdin.flush()
        self.expect(b"ARMED", timeout=10)
        require(self.process.poll() is None, "node exit observer stopped before admission")

    def wait_for_exit(self):
        self.expect(b"EXITED")
        try:
            require(self.process.wait(timeout=5) == 0, "node exit observer failed")
        except subprocess.TimeoutExpired:
            raise RecoveryError("node exit observer failed to close after exit") from None


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--node", required=True, help="local Docker Desktop node container name")
    parser.add_argument("--bindings", required=True, type=Path, help="trusted durable admission bindings directory")
    commands = parser.add_subparsers(dest="action", required=True)
    authenticate = commands.add_parser("bind", help="record a live container before a separately controlled admission")
    authenticate.add_argument("--intent", required=True, type=Path)
    authenticate.add_argument("--admissions", type=Path, help="export a receipt after the exact live binding is durable")
    authenticate.add_argument("--admission-held", required=True, action="store_true",
                              help="attest that a trusted authority still prevents this incarnation's writers")
    observer = commands.add_parser("observe-node-exit", help="admit a fresh binding and watch its exact node exit")
    observer.add_argument("--intent", required=True, type=Path)
    observer.add_argument("--admission-held", required=True, action="store_true",
                          help="attest that a trusted authority still prevents this incarnation's writers")
    observer.add_argument("--admissions", required=True, type=Path)
    observer.add_argument("--proofs", required=True, type=Path)
    observer.add_argument("--observer-image", required=True, help="trusted, locally built node observer image")
    evidence = commands.add_parser("publish", help="publish exit evidence for an existing exact binding")
    evidence.add_argument("--incarnation", required=True)
    evidence.add_argument("--proofs", required=True, type=Path)
    args = parser.parse_args()
    try:
        node = DockerDesktopNode(args.node)
        if args.action == "publish":
            print(publish(node, args.incarnation, args.bindings, args.proofs))
            return 0
        with trusted_directory(args.intent.parent) as (directory, _):
            intent = read_record(directory, args.intent.name)
        if args.action == "bind":
            binding = bind(node, intent, args.bindings)
            print(f"Bound {binding['intent']['incarnationId']} to {binding['intent']['containerId']}")
            if args.admissions is not None:
                print(publish_admission(node, binding["intent"]["incarnationId"], args.bindings, args.admissions))
        else:
            path = observe_node_exit(
                node, intent, args.bindings, args.admissions, args.proofs, args.observer_image,
                lambda incarnation, receipt: print(f"Armed {incarnation} {receipt}", flush=True),
            )
            print(path)
        return 0
    except (RecoveryError, OSError, UnicodeError) as error:
        print(f"Worker recovery refused: {error}", file=sys.stderr)
        return 1


if __name__ == "__main__":
    sys.exit(main())
