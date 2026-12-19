# Run execution process recovery and Worker compatibility

These fixtures exercise production Worker JARs on a disposable PostgreSQL split stand. They use a deterministic ACP peer, a local Git fixture, the existing Jenkins emulator, and the Linux process supervisor. They require Java 21 (including JDI), Node.js, Python 3, Docker with the repository's Worker runtime image, a Linux supervisor binary compatible with that image, and previously built production JARs. See `../run-execution-baseline/` for the shared stand and runtime configuration.

Supply the accepted P1 Worker and Control Plane artifacts and the immutable P2 candidate. The scripts record embedded build commits, checksums, process exits, incarnation IDs, independent PostgreSQL state, and physical fixture execution in a private output directory. Each invocation creates a distinct Docker network, database, and workspace volume and removes those resources on exit.

From the repository root, run process recovery against the candidate:

```bash
python3 testing/tools/run-execution-recovery/crashes.py \
  --api-jar /path/to/candidate-control-plane.jar \
  --worker-jar /path/to/candidate-worker.jar \
  --supervisor /path/to/linux/hgsdlc-process-supervisor \
  --output /tmp/hgsdlc-p2-crashes
```

Use `--scenario prompt|retry|route|shell|clarification` for a focused investigation. The five scenarios use the real prompt, restored checkpoint, committed route, completed shell or committed clarification Gate as their synchronization point. Test-only JDWP is bound to an ephemeral loopback port on the disposable Worker. It suspends the targeted execution thread so that the harness can independently inspect durable state before killing the container. A replacement Worker retains the original workspace volume and worker ID. Recovery confirmation requires independently recorded termination of the former container.

Run the packaged Linux tick and native boundaries using the same candidate artifacts:

```bash
python3 testing/tools/run-execution-recovery/mixed.py \
  --api-jar /path/to/candidate-control-plane.jar \
  --worker-jar /path/to/candidate-worker.jar \
  --supervisor /path/to/linux/hgsdlc-process-supervisor \
  --output /tmp/hgsdlc-p2-mixed
```

This verifies the mixed AI→AI→Command→AI→Human Gate→Command→Terminal task and ACP lifecycle, exact committed attempt before the physical ACP prompt, Stop with saturated Worker pools, and resource handoff at a Gate. `--scenario mixed|prompt|queue|handoff` selects a group. The prompt entry barrier identifies the full `RunWork` from the third production method argument and records independent PostgreSQL state before permitting the physical send.

The handoff scenario uses a separate stand with one Worker, one ACP slot and the production-sized eight-place Java execution pool. Run A holds the ACP slot while seven shell Runs occupy the other execution places. Run B remains queued until A opens its Gate, terminates its ACP process and closes its task. The harness verifies that B acquires both resources before the confirmed ten-minute queue poll, while all seven shell Runs remain active. When running all groups, its evidence is saved in the `handoff/` subdirectory.

Run the two real version replacement directions with the same stable Control Plane artifact:

```bash
python3 testing/tools/run-execution-recovery/compatibility.py \
  --api-jar /path/to/control-plane.jar \
  --baseline-worker /path/to/p1-worker.jar \
  --candidate-worker /path/to/p2-worker.jar \
  --supervisor /path/to/linux/hgsdlc-process-supervisor \
  --output /tmp/hgsdlc-p2-compatibility
```

Each direction verifies waiting Human Gate and AI clarification, an already accepted pending Human Gate command, a durably queued retry, and an external Gate awaiting its result. The harness verifies old and new incarnations, preserved workspace/attempt/session/checkpoint/Gate identities, stale wake rejection, one application of the accepted decisions and one physical invocation per intended attempt.

During P1 characterization, pass the same accepted P1 Worker artifact as both Worker arguments and set `--characterize-baseline`. This runs the assertions on existing behavior before the refactor. Version compatibility acceptance requires distinct P1 and P2 build commits without that option.
