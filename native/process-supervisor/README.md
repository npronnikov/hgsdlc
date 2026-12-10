# HGSDLC Process Supervisor

`hgsdlc-process-supervisor` is a Linux child subreaper for one launch ticket. The owner starts a new helper for each ticket. The helper keeps the local process tree within its cleanup scope when descendants detach with `setsid` or double-fork.

## Build and check

Run these commands from this directory with Rust 1.84.0.

```sh
cargo fmt -- --check
cargo test --locked
cargo build --release --locked
target/release/hgsdlc-process-supervisor --version
target/release/hgsdlc-process-supervisor self-check
```

The tests use real Linux processes and require procfs. `self-check` starts two real supervisors through private Unix sockets. Each must fork and exec `/bin/cat`, echo bytes, and confirm complete cleanup after `STOP`. The second launch must still echo bytes after the first has exited. The worker supplies an empty directory it owns with mode `0700` under its control root via `HGSDLC_SUPERVISOR_CHECK_DIRECTORY`. The check removes its sockets from that directory. For direct CLI use it creates and removes its own directory in the temporary directory (`/tmp` by default). The check runs without extra privileges. Both `run` and `self-check` must run as child processes because an init process can adopt unrelated processes. When packaging the worker image, install the release binary at `/usr/local/bin/hgsdlc-process-supervisor` and include [the upstream MIT notice](LICENSE-zeroshot).

## Owner handshake

```text
hgsdlc-process-supervisor run --ticket <uuid> --control <unix-socket-path> -- <program> [args...]
```

The owner binds a Unix stream listener before launching the helper. Use a unique absolute path that fits in 107 bytes, in a local directory owned by the worker UID with mode `0700`. The owner removes the socket after use. Set `HGSDLC_SUPERVISOR_NONCE` to a new random 128-bit value encoded as 32 hexadecimal characters. The helper consumes that variable before the payload starts. It checks the peer UID with `SO_PEERCRED`. The owner checks the nonce, ticket, protocol version, and the `HELLO` PID against its process handle. This identifies the launch across concurrent runs by the same UID.

The socket carries UTF-8 JSON objects, one per line. Each frame, including its terminating LF, is at most 4,096 bytes. Both sides include `v: 1`, `type`, `ticket`, and `nonce` on every frame. Owner commands consist of exactly these four fields. Fragmentation is allowed. A partial input frame and each outbound write have a two-second deadline. The helper allows ten seconds for `START` or `STOP` after `READY`. An idle socket stays open while the payload runs.

| Direction | Type | Additional fields and meaning |
| --- | --- | --- |
| Helper → owner | `HELLO` | `pid` identifies the helper. |
| Helper → owner | `READY` | The subreaper and signal handling are ready. |
| Owner → helper | `START` | Authorizes the single fork for this ticket. Send only after `READY`. |
| Helper → owner | `STARTED` | `rootPid` identifies the registered root. A later `execError` can still report that exec failed. |
| Owner → helper | `STOP` | Permanently closes admission and requests cleanup. Repeated `STOP` frames are idempotent. |
| Helper → owner | `EXIT_CONFIRMED` | `reason`, `rootExit`, and `allChildrenReaped: true`. `rootExit` is null only before fork, otherwise it carries a `kind` and numeric `value`. |
| Helper → owner | `ERROR` | `message` gives a diagnostic, with a nonzero helper exit. |

Confirmation reasons are `NEVER_STARTED` before fork, `STOP_REQUESTED` after an owner stop, `SIGNAL` after TERM, INT, or HUP to a running helper, `ROOT_EXITED` after a natural root exit, and `EXEC_FAILED` after an exec error surfaced by the root. Root kinds are `exitCode`, `signal` and `execError`. The exec error value is a Linux errno. A legitimate payload exit of 127 arrives as `exitCode`.

A STOP, control disconnect, or managed signal observed before START is consumed prevents the fork. The helper also checks for queued STOP, disconnect and signals immediately before the fork. After fork, losing the socket or failing to send `STARTED` starts cleanup. There is one control connection per launch and one attempt to fork.

## Process and cleanup semantics

The payload inherits cwd, argv, environment and stdio from the owner launch of the helper, with the control nonce consumed by the helper. The helper passes the arguments directly to exec and uses PATH to resolve bare executable names. The payload cannot inherit the control socket, the signal descriptor, or unrelated inherited descriptors. The helper closes its copies of payload stdin, stdout and stderr immediately after fork. Run diagnostics travel on the control socket.

Cleanup starts after a stop, control disconnect, protocol error, or root exit. The helper gives verified direct children up to two seconds after TERM, then uses KILL and repeats enumeration as descendants are adopted. It stops waiting after a five-second cleanup budget. Only `waitpid(-1, WNOHANG | __WALL)` returning `ECHILD` after admission closes enables positive confirmation. Procfs supplies candidate PIDs, which the kernel verifies as direct children before signaling. A missing procfs entry, a signal sent successfully, or a root exit alone does not establish that the tree is empty.

The helper exits successfully once it has proved cleanup and sent `EXIT_CONFIRMED`. The owner needs a valid confirmation and the corresponding successful helper exit. For example, an owner disconnect results in a nonzero helper exit even when the kernel confirms cleanup, because the helper can no longer deliver the evidence. The owner controls worker admission and recycle when proof is unavailable.
