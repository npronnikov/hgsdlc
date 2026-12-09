import copy
import json
from pathlib import Path
import tempfile
import unittest

from worker_recovery import publish_admission, RecoveryError, bind, publish


INCARNATION = "22222222-2222-4222-8222-222222222222"
VOLUME = "11111111-1111-4111-8111-111111111111"
POD_UID = "33333333-3333-4333-8333-333333333333"
NODE = "desktop-control-plane"
DOCKER_ID = "a" * 64
CONTAINER = "b" * 64
CREATED = "2026-12-09T17:24:35.248370589Z"
STARTED = "2026-12-09T17:24:35.284231797Z"
FINISHED = "2026-12-09T17:24:38.295413007Z"
BEFORE_EXIT = 1796837076000000000

INTENT = {
    "version": 1,
    "workerId": "fixture/worker-0",
    "incarnationId": INCARNATION,
    "volumeId": VOLUME,
    "containerId": CONTAINER,
    "namespace": "s8-fixture",
    "podName": "writer",
    "podUid": POD_UID,
    "containerName": "worker",
    "nodeName": NODE,
    "volumeMount": "/workspace",
    "volumeSource": "/var/local-path-provisioner/pvc-example_s8-fixture_workspace",
}


class FixtureNode:
    name = NODE

    def __init__(self):
        self.node_id = DOCKER_ID
        self.record = {
            "status": {
                "id": CONTAINER,
                "metadata": {"name": "worker"},
                "state": "CONTAINER_RUNNING",
                "createdAt": CREATED,
                "startedAt": STARTED,
                "finishedAt": "1970-01-01T00:00:00Z",
                "imageRef": "example.invalid/worker@sha256:" + "c" * 64,
                "labels": {
                    "io.kubernetes.pod.namespace": "s8-fixture",
                    "io.kubernetes.pod.name": "writer",
                    "io.kubernetes.pod.uid": POD_UID,
                    "io.kubernetes.container.name": "worker",
                },
                "mounts": [{
                    "containerPath": "/workspace",
                    "hostPath": INTENT["volumeSource"],
                    "readonly": False,
                    "propagation": "PROPAGATION_PRIVATE",
                }],
            },
            "info": {
                "pid": 824,
                "runtimeSpec": {
                    "process": {"args": ["/usr/bin/tini", "--", "/app/backend-entrypoint.sh"]},
                    "linux": {"namespaces": [{"type": "pid"}, {"type": "mount"}]},
                },
            },
        }
        self.namespace = "pid:[4026539999]"
        self.available = True

    def identity(self):
        return self.node_id

    def inspect(self, container):
        if not self.available or container != CONTAINER:
            raise RecoveryError("exact CRI status unavailable")
        return copy.deepcopy(self.record)

    def verify_init(self, pid):
        self.assert_pid = pid
        return self.namespace

    def exit(self):
        self.record["status"].update(state="CONTAINER_EXITED", finishedAt=FINISHED, exitCode=42)
        self.record["info"]["pid"] = 0


class WriterRecoveryTest(unittest.TestCase):
    def setUp(self):
        self.root = Path(self.enterContext(tempfile.TemporaryDirectory())).resolve()
        self.bindings = self.root / "bindings"
        self.proofs = self.root / "proofs"
        self.bindings.mkdir(mode=0o700)
        self.proofs.mkdir(mode=0o755)
        self.node = FixtureNode()

    def bind(self, intent=None):
        return bind(self.node, intent or INTENT, self.bindings, now_ns=lambda: BEFORE_EXIT)

    def publish(self):
        return publish(self.node, INCARNATION, self.bindings, self.proofs)

    def test_worker_admission_receipt_requires_a_durable_exact_live_binding(self):
        admissions = self.root / "admissions"
        admissions.mkdir()
        with self.assertRaises(RecoveryError):
            publish_admission(self.node, INCARNATION, self.bindings, admissions)
        self.bind()
        receipt = publish_admission(self.node, INCARNATION, self.bindings, admissions)
        self.assertEqual(receipt, admissions / (INCARNATION + ".json"))
        self.assertEqual(json.loads(receipt.read_text()), {
            "version": 1, "kind": "LIVE_CONTAINER_BOUND",
            "workerId": INTENT["workerId"], "volumeId": INTENT["volumeId"],
            "incarnationId": INCARNATION, "podUid": POD_UID, "containerId": CONTAINER,
        })
        self.node.exit()
        with self.assertRaises(RecoveryError):
            publish_admission(self.node, INCARNATION, self.bindings, admissions)

    def assert_no_proof(self):
        self.assertEqual(list(self.proofs.iterdir()), [])

    def test_running_container_is_bound_then_exact_exit_publishes_worker_schema(self):
        recorded = self.bind()
        self.assertEqual(recorded["pidNamespace"], self.node.namespace)
        self.assertEqual(self.node.assert_pid, 824)
        with self.assertRaises(RecoveryError):
            self.publish()
        self.assert_no_proof()

        self.node.exit()
        path = self.publish()
        self.assertEqual(path, self.proofs / (INCARNATION + ".json"))
        self.assertEqual(json.loads(path.read_text()), {
            "version": 1,
            "workerId": INTENT["workerId"],
            "incarnationId": INCARNATION,
            "volumeId": VOLUME,
            "kind": "CONTAINER_TERMINATED",
        })
        self.assertEqual(path.stat().st_mode & 0o777, 0o444)
        self.assertEqual(self.publish(), path)

    def test_crictl_running_container_may_use_a_year_one_zero_timestamp(self):
        self.node.record["status"]["finishedAt"] = "0001-01-01T00:00:00Z"
        self.assertEqual(self.bind()["intent"]["containerId"], CONTAINER)

    def test_terminated_container_cannot_be_bound_retroactively(self):
        self.node.exit()
        with self.assertRaises(RecoveryError):
            self.bind()
        self.assertEqual(list(self.bindings.iterdir()), [])

    def test_exit_without_trusted_binding_cannot_publish(self):
        self.node.exit()
        with self.assertRaises(RecoveryError):
            self.publish()
        self.assert_no_proof()

    def test_docker_node_replacement_and_cri_not_found_cannot_publish(self):
        self.bind()
        self.node.exit()
        self.node.node_id = "0" * 64
        with self.assertRaises(RecoveryError):
            self.publish()
        self.node.node_id = DOCKER_ID
        self.node.available = False
        with self.assertRaises(RecoveryError):
            self.publish()
        self.assert_no_proof()

    def test_a_prefix_or_other_container_id_cannot_be_used(self):
        with self.assertRaises(RecoveryError):
            self.bind(dict(INTENT, containerId=CONTAINER[:12]))
        self.bind()
        self.node.exit()
        self.node.record["status"]["id"] = "0" * 64
        with self.assertRaises(RecoveryError):
            self.publish()
        self.assert_no_proof()

    def test_mismatched_labels_volume_runtime_namespace_and_timestamp_fail_closed(self):
        self.bind()
        self.node.exit()
        good = copy.deepcopy(self.node.record)
        for modify in (
            lambda v: v["status"]["labels"].update({"io.kubernetes.pod.uid": VOLUME}),
            lambda v: v["status"]["mounts"][0].update(hostPath="/other/pvc"),
            lambda v: v["info"]["runtimeSpec"]["linux"]["namespaces"][0].update(path="/proc/1/ns/pid"),
            lambda v: v["info"]["runtimeSpec"]["process"].update(args=["/bin/sh"]),
            lambda v: v["status"].update(finishedAt=STARTED),
            lambda v: v["status"].update(finishedAt="2026-12-09T17:24:36.Z"),
            lambda v: v["status"].update(state="CONTAINER_UNKNOWN"),
            lambda v: v["status"].update(startedAt=FINISHED),
            lambda v: v["info"].update(pid=824),
        ):
            self.node.record = copy.deepcopy(good)
            modify(self.node.record)
            with self.assertRaises(RecoveryError):
                self.publish()
            self.assert_no_proof()

    def test_symlink_or_writable_binding_cannot_authorize_proof(self):
        self.bind()
        self.node.exit()
        binding = self.bindings / (INCARNATION + ".json")
        binding.chmod(0o666)
        with self.assertRaises(RecoveryError):
            self.publish()
        binding.chmod(0o600)
        target = self.root / "outside.json"
        binding.rename(target)
        binding.symlink_to(target)
        with self.assertRaises(RecoveryError):
            self.publish()
        self.assert_no_proof()

    def test_binding_and_proof_cannot_be_replaced(self):
        recorded = self.bind()
        self.assertEqual(self.bind(), recorded)
        with self.assertRaises(RecoveryError):
            self.bind(dict(INTENT, volumeId=POD_UID))
        self.node.exit()
        target = self.proofs / (INCARNATION + ".json")
        target.write_text('{"incorrect":"existing proof"}')
        with self.assertRaises(RecoveryError):
            self.publish()
        self.assertEqual(target.read_text(), '{"incorrect":"existing proof"}')
        self.assertEqual(list(self.proofs.iterdir()), [target])

    def test_existing_proof_must_also_use_the_exact_json_types(self):
        self.bind()
        self.node.exit()
        path = self.publish()
        invalid = json.loads(path.read_text())
        invalid["version"] = True
        path.chmod(0o644)
        path.write_text(json.dumps(invalid))
        with self.assertRaises(RecoveryError):
            self.publish()
        self.assertIs(json.loads(path.read_text())["version"], True)

    def test_containing_directories_must_be_distinct(self):
        self.bind()
        self.node.exit()
        with self.assertRaises(RecoveryError):
            publish(self.node, INCARNATION, self.bindings, self.bindings)
        self.assert_no_proof()


if __name__ == "__main__":
    unittest.main()
