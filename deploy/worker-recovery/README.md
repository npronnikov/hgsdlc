# Node-side worker recovery proof

This Docker Desktop lab tool uses containerd CRI on the local node. While a worker is waiting for writer admission, the trusted operator binds its incarnation to the live container and can issue a `LIVE_CONTAINER_BOUND` receipt. Once that container exits, the operator can publish a `CONTAINER_TERMINATED` proof from the saved binding. The worker reads receipts and proofs through a separate read-only mount.

## Trust boundary

The admission authority owns the binding directory and the proof directory. Both use canonical paths outside the worker workspace. The publisher has administrative access to the local Docker Desktop node. The worker has read access only to the proof directory, mounted separately and read-only without writable aliases. No Docker or CRI socket is exposed to the worker. The worker needs a read-only mount that exposes proof files directly as regular files. The Java fence rejects symlinks, including those used by Kubernetes projected ConfigMap volumes.

Before running `bind`, the authority must independently hold writer admission and establish the exact `workerId`, application `incarnationId`, logical `volumeId`, full CRI container ID, Pod UID, and node assignment. It must resolve the Pod's workspace mount to the Bound PVC and actual volume source. The `--admission-held` argument records an operator assertion about that external gate. A gated JVM durably records `PREPARING` and registers its incarnation as `STARTING`. Use that registration to identify the waiting JVM. Its readiness stays at HTTP 503 until the receipt for its own binding and all required predecessor proofs are available.

For Docker Desktop with the local-path provisioner, derive `volumeSource` from the exact PV host path after checking the PVC UID against the PV's claim reference. The tool checks the corresponding private, writable mount in CRI. It also checks the configured private PID namespace and observes the running Tini process as PID 1 in that namespace. The exact live container, Docker node identity, image, timestamps and PID namespace are saved before the authority releases admission. The kernel stops the remaining processes when the init of a private PID namespace exits. [Linux PID namespaces](https://man7.org/linux/man-pages/man7/pid_namespaces.7.html)

The CRI publisher needs the exact container record to remain available in CRI. It requires `CONTAINER_EXITED`, a zero live PID, the same container, Pod UID, volume and node identities, and a finish timestamp later than the durable binding. A mismatched binding, a live container, or an unverified namespace leaves recovery blocked. When the CRI record is lost, the one-shot observer below can publish evidence if it witnessed the node exit for that admission. This tool relies on the Docker Desktop kind node layout and the verified containerd CRI v1 status format. [CRI v1](https://github.com/kubernetes/cri-api/blob/master/pkg/apis/runtime/v1/api.proto)

## Commands

Use Python 3.9 or later on the trusted operator's host. Use the local `desktop-linux` Docker context and create the state directories before running the tool. A publisher-owned mode-0700 directory is appropriate for bindings. The proof directory and its `admissions` subdirectory can be mode 0755 for the read-only worker mount. Point `hgsdlc.worker.previous-writer-proof-directory` at that mount, set `hgsdlc.worker.startup-binding-required=true` on the Linux worker, and supply `hgsdlc.worker.startup-binding-pod-uid` from the Downward API field `metadata.uid`. This gate is opt-in. The lab authority publishes into `admissions` only after fsyncing the private binding.

```sh
python3 deploy/worker-recovery/worker_recovery.py \
  --node desktop-control-plane --bindings /trusted/bindings \
  bind --intent /trusted/requests/intent.json --admission-held --admissions /trusted/proofs/admissions

python3 deploy/worker-recovery/worker_recovery.py \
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
PYTHONDONTWRITEBYTECODE=1 python3 -m unittest discover -s deploy/worker-recovery -v
```

## Observe abrupt node loss

Use this route for a fresh incarnation when abrupt loss of the Docker Desktop kind node may also erase the CRI history. Build the observer from the trusted checkout. It runs in its own container in the Docker Desktop Linux VM with host PID visibility and `SYS_PTRACE` for inspecting namespace identities in procfs. The helper has a read-only filesystem, no network, and no host mounts. It sends its observations to the operator process over the container's standard streams. The operator owns the admission and proof files.

```sh
docker --context desktop-linux build \
  -f deploy/worker-recovery/node-exit-observer.Dockerfile \
  -t hgsdlc-worker-node-exit:local deploy/worker-recovery

python3 deploy/worker-recovery/worker_recovery.py \
  --node desktop-control-plane --bindings /trusted/bindings \
  observe-node-exit --intent /trusted/requests/intent.json --admission-held \
  --admissions /trusted/proofs/admissions --proofs /trusted/proofs \
  --observer-image hgsdlc-worker-node-exit:local
```

Run the command before issuing any receipt for this incarnation. Wait for `Armed <incarnation> <receipt path>` before allowing the node-loss test to proceed. Keep the command running under the trusted operator. It returns after publishing the proof and prints the path. Pass the same proof directory through the worker's existing read-only mount.

Before publishing the admission receipt, the tool checks the live Docker container ID, process ID and start timestamp around the CRI observation. It pins the node and worker namespace init processes with Linux process handles and confirms the Tini namespace is a direct child of the node namespace through `NS_GET_PARENT`. Only kernel exit notifications for both pinned processes authorize the proof. If the observer is lost before publication, its observation cannot be reconstructed from Docker events or a missing CRI record. The CRI command remains available when the exact terminal record survives. [Linux namespace ioctls](https://man7.org/linux/man-pages/man2/NS_GET_PARENT.2const.html) · [Linux process handles](https://man7.org/linux/man-pages/man2/pidfd_open.2.html)

## Acceptance boundary

The node-side proof was tested with a separate non-root Pod and a disposable PVC. The publisher refused proof while its container was running and issued it after the container exited with code 137. On the split lab, the app worker also restarted automatically with code 70 after losing its native supervisor during an ACP model probe. The new JVM stayed at HTTP 503 after receiving its own receipt. It returned to HTTP 200 after publication of the exact old container's exit proof. The previous probe's writer stopped modifying the workspace. On single-node Docker Desktop, an operator armed the kernel observer before admitting a second probe worker. After forcibly stopping the Docker node, the exact old CRI record was gone. Before delivery of the observer's proof, the replacement stayed at HTTP 503 with the Run in `STOPPING`. The same replacement became ready and recorded one cancellation after proof delivery, with the old writer's counter unchanged. The observer must remain available outside the node's PID namespace. A loss of the Docker Desktop VM also loses this witness.
