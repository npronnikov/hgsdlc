from contextlib import contextmanager
import json
from pathlib import Path
import tempfile
import unittest

from test_worker_recovery import DOCKER_ID, FixtureNode, INCARNATION, INTENT, STARTED
from worker_recovery import RecoveryError
import worker_recovery


class FixtureObserver:
    def __init__(self, node):
        self.node = node
        self.confirmed = False

    def confirm(self):
        if self.node.witness_lost:
            raise RecoveryError("observer lost before admission")
        self.confirmed = True

    def wait_for_exit(self):
        if not self.confirmed:
            raise AssertionError("waiting for exit without a live witness")
        if not self.node.kernel_exit:
            raise RecoveryError("no kernel exit observation")
        self.node.available = False


class ObservedNode(FixtureNode):
    def __init__(self):
        super().__init__()
        self.docker_pid = 400
        self.docker_started = STARTED
        self.kernel_exit = True
        self.witness_lost = False
        self.after_opening = None

    def epoch(self):
        return self.node_id, self.docker_pid, self.docker_started

    @contextmanager
    def exit_observer(self, observer_image, node_pid, worker_pid, worker_namespace):
        if (observer_image, node_pid, worker_pid, worker_namespace) != (
            "observer:test", 400, 824, self.namespace,
        ):
            raise AssertionError("the witness was opened for the wrong epoch or process")
        if self.after_opening is not None:
            self.after_opening()
        yield FixtureObserver(self)


class NodeExitObserverTest(unittest.TestCase):
    def setUp(self):
        self.root = Path(self.enterContext(tempfile.TemporaryDirectory())).resolve()
        self.bindings = self.root / "bindings"
        self.proofs = self.root / "proofs"
        self.admissions = self.proofs / "admissions"
        self.bindings.mkdir()
        self.proofs.mkdir()
        self.admissions.mkdir()
        self.proof = self.proofs / (INCARNATION + ".json")
        self.receipt = self.admissions / (INCARNATION + ".json")
        self.node = ObservedNode()

    def observe(self, on_armed=lambda *_: None):
        return worker_recovery.observe_node_exit(
            self.node, INTENT, self.bindings, self.admissions, self.proofs,
            "observer:test", on_armed,
        )

    def test_confirmed_kernel_exit_publishes_exact_worker_proof_even_when_cri_is_lost(self):
        def confirm_admission(incarnation, receipt):
            self.assertEqual(incarnation, INCARNATION)
            self.assertEqual(receipt, self.receipt)
            self.assertTrue(self.receipt.is_file())
            self.assertTrue((self.bindings / (INCARNATION + ".json")).is_file())
            self.assertFalse(self.proof.exists())

        self.assertEqual(self.observe(confirm_admission), self.proof)
        self.assertFalse(self.node.available)
        self.assertEqual(json.loads(self.proof.read_text()), {
            "version": 1,
            "kind": "CONTAINER_TERMINATED",
            "workerId": INTENT["workerId"],
            "incarnationId": INCARNATION,
            "volumeId": INTENT["volumeId"],
        })

    def test_loss_before_confirming_never_releases_admission(self):
        self.node.witness_lost = True
        with self.assertRaises(RecoveryError):
            self.observe()
        self.assertFalse(self.receipt.exists())
        self.assertFalse(self.proof.exists())

    def test_docker_or_cri_epoch_change_during_arming_never_releases_admission(self):
        for changed in (
            lambda: setattr(self.node, "node_id", "0" * 64),
            lambda: setattr(self.node, "docker_pid", 401),
            lambda: setattr(self.node, "docker_started", "2026-12-09T17:24:36Z"),
            lambda: self.node.record["info"].update(pid=825),
            lambda: self.node.record["status"].update(imageRef="new-image"),
        ):
            with self.subTest(changed=changed):
                self.node.after_opening = changed
                with self.assertRaises(RecoveryError):
                    self.observe()
                self.assertFalse(self.receipt.exists())
                self.assertFalse(self.proof.exists())
                self.node = ObservedNode()

    def test_loss_after_admission_never_publishes_termination(self):
        self.node.kernel_exit = False
        with self.assertRaises(RecoveryError):
            self.observe()
        self.assertTrue(self.receipt.is_file())
        self.assertFalse(self.proof.exists())

    def test_generation_already_admitted_cannot_rearm(self):
        self.node.kernel_exit = False
        with self.assertRaises(RecoveryError):
            self.observe()
        self.node.kernel_exit = True
        with self.assertRaises(RecoveryError):
            self.observe()
        self.assertFalse(self.proof.exists())

    def test_changed_durable_binding_after_admission_cannot_publish(self):
        def change_binding(incarnation, _):
            filename = self.bindings / (incarnation + ".json")
            binding = json.loads(filename.read_text())
            binding["nodeId"] = "0" * 64
            self.assertNotEqual(binding["nodeId"], DOCKER_ID)
            filename.write_text(json.dumps(binding))

        with self.assertRaises(RecoveryError):
            self.observe(change_binding)
        self.assertFalse(self.proof.exists())


if __name__ == "__main__":
    unittest.main()
