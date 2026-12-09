# Node-side worker recovery proof

This Docker Desktop lab tool uses containerd CRI on the local node. While a worker is waiting for writer admission, the trusted operator binds its incarnation to the live container and can issue a `LIVE_CONTAINER_BOUND` receipt. Once that container exits, the operator can publish a `CONTAINER_TERMINATED` proof from the saved binding. The worker reads receipts and proofs through a separate read-only mount.

## Trust boundary

The admission authority owns the binding directory and the proof directory. Both use canonical paths outside the worker workspace. The publisher has administrative access to the local Docker Desktop node. The worker has read access only to the proof directory, mounted separately and read-only without writable aliases. No Docker or CRI socket is exposed to the worker. The worker needs a read-only mount that exposes proof files directly as regular files. The Java fence rejects symlinks, including those used by Kubernetes projected ConfigMap volumes.

Before running `bind`, the authority must independently hold writer admission and establish the exact `workerId`, application `incarnationId`, logical `volumeId`, full CRI container ID, Pod UID, and node assignment. It must resolve the Pod's workspace mount to the Bound PVC and actual volume source. The `--admission-held` argument records an operator assertion about that external gate. A gated JVM durably records `PREPARING` and registers its incarnation as `STARTING`. Use that registration to identify the waiting JVM. Its readiness stays at HTTP 503 until the receipt for its own binding and all required predecessor proofs are available.

For Docker Desktop with the local-path provisioner, derive `volumeSource` from the exact PV host path after checking the PVC UID against the PV's claim reference. The tool checks the corresponding private, writable mount in CRI. It also checks the configured private PID namespace and observes the running Tini process as PID 1 in that namespace. The exact live container, Docker node identity, image, timestamps and PID namespace are saved before the authority releases admission. The kernel stops the remaining processes when the init of a private PID namespace exits. [Linux PID namespaces](https://man7.org/linux/man-pages/man7/pid_namespaces.7.html)

The external publisher needs the exact container record to remain available in CRI. It requires `CONTAINER_EXITED`, a zero live PID, the same container, Pod UID, volume and node identities, and a finish timestamp later than the durable binding. Missing CRI history, a mismatched binding, a live container, or an unverified namespace leaves recovery blocked. This tool relies on the Docker Desktop kind node layout and the verified containerd CRI v1 status format. [CRI v1](https://github.com/kubernetes/cri-api/blob/master/pkg/apis/runtime/v1/api.proto)

## Commands

Use Python 3.9 or later on the trusted operator's host. Use the local `desktop-linux` Docker context and create the state directories before running the tool. A publisher-owned mode-0700 directory is appropriate for bindings. The proof directory and its `admissions` subdirectory can be mode 0755 for the read-only worker mount. Point `hgsdlc.worker.previous-writer-proof-directory` at that mount, set `hgsdlc.worker.startup-binding-required=true` on the Linux worker, and supply `hgsdlc.worker.startup-binding-pod-uid` from the Downward API field `metadata.uid`. This gate is opt-in. The lab authority publishes into `admissions` only after fsyncing the private binding.

```sh
python3 tools/worker-recovery/worker_recovery.py \
  --node desktop-control-plane --bindings /trusted/bindings \
  bind --intent /trusted/requests/intent.json --admission-held --admissions /trusted/proofs/admissions

python3 tools/worker-recovery/worker_recovery.py \
  --node desktop-control-plane --bindings /trusted/bindings \
  publish --incarnation "$PREVIOUS_INCARNATION" --proofs /trusted/proofs
```

The operator supplies the intent as a JSON object with the following fields.

| Fields | Values |
| --- | --- |
| `version` | `1` |
| `workerId`, `incarnationId`, `volumeId` | Verified application worker ID, generation UUID and logical volume UUID |
| `containerId` | Full 64-character CRI ID without the `containerd://` prefix |
| `namespace`, `podName`, `podUid`, `containerName`, `nodeName` | Exact scheduled Pod and container identities |
| `volumeMount`, `volumeSource` | Canonical container workspace mount path and its trusted node-side source |

Binding and output records are fsynced and published atomically under the incarnation UUID. An equivalent existing record is accepted on retry. A conflicting existing record is preserved. Both files carry `version`, `kind`, `workerId`, `incarnationId` and `volumeId`. The current admission receipt also includes the full `containerId` and `podUid`. If an authority stages output separately, publish it on the mounted filesystem with the same atomic, durable write.

```sh
PYTHONDONTWRITEBYTECODE=1 python3 -m unittest discover -s tools/worker-recovery -v
```

## Acceptance boundary

The node-side proof was tested with a separate non-root Pod and a disposable PVC. The publisher refused proof while its container was running and issued it after the container exited with code 137. On the split lab, the app worker also restarted automatically with code 70 after losing its native supervisor during an ACP model probe. The new JVM stayed at HTTP 503 after receiving its own receipt. It returned to HTTP 200 after publication of the exact old container's exit proof. The previous probe's writer stopped modifying the workspace. The lab uses an operator-run publisher. A service to operate this authority continuously and target-cluster acceptance remain open.
