# Zeroshot source and licenses

The process-tree cleanup adapts MIT-licensed code from [the-open-engine/zeroshot at 53b0db223848af59f0d3a7c8ac111a43b9c8a847](https://github.com/the-open-engine/zeroshot/tree/53b0db223848af59f0d3a7c8ac111a43b9c8a847). The original [tree_supervisor.rs](https://github.com/the-open-engine/zeroshot/blob/53b0db223848af59f0d3a7c8ac111a43b9c8a847/zeroshot/src/execution/process/tree_supervisor.rs) has Git blob SHA `2b2f6728abd9e4ad93cef27938f2f409aab564b3`. Copyright (c) 2026 The Open Engine Company. The original notice is in [LICENSE-zeroshot](LICENSE-zeroshot).

| Upstream | HGSDLC adaptation |
| --- | --- |
| `enter`, `supervise`, `owner_stopped` | A standalone subreaper with explicit signal handling and an owner-controlled launch gate over a separate Unix socket. |
| `reap_children`, `kill_children`, `pause` | Bounded cleanup, kernel-verified direct-child signaling, `__WALL` waits, and proof gated on `ECHILD`. Root exit and exec failure are tracked separately. |
| `close_other_descriptors`, `close_descriptor_range`, `close_descriptors_from_proc` | Close extraneous descriptors before creating the helper's control descriptors. Retain the old-kernel procfs fallback and close the helper's stdio after fork. |
| [Tree tests](https://github.com/the-open-engine/zeroshot/blob/53b0db223848af59f0d3a7c8ac111a43b9c8a847/zeroshot/src/execution/process/tree_supervisor/tests.rs) | Separate lifecycle and concurrency tests cover detached descendants, owner loss, root status and inherited descriptors. |
| [Lease registry](https://github.com/the-open-engine/zeroshot/blob/53b0db223848af59f0d3a7c8ac111a43b9c8a847/zeroshot/src/execution/process/tree_supervisor/leases.rs) | Reviewed for descriptor inheritance. HGSDLC's Java owner manages tickets and workspace fencing. |

The locked Cargo dependency metadata declares MIT OR Apache-2.0 for `itoa`, `libc`, `proc-macro2`, `quote`, `serde`, `serde_core`, `serde_derive`, `serde_json` and `syn`. `memchr` is Unlicense OR MIT and `ryu` is Apache-2.0 OR BSL-1.0. `unicode-ident` is (MIT OR Apache-2.0) AND Unicode-3.0. Distribution should preserve the applicable license notices alongside the Zeroshot notice.
