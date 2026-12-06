# Operation Gateway Implementation Plan

**Goal:** Add the accepted Run/Gate operation contract to the cluster lab and both HTML specifications, with receipt replay before owner delivery.

**Architecture:** A small application gateway selects DB_READ, DB_COMMAND, ACCEPT_AND_WAKE or OWNER_IO. An HTTP adapter binds typed native DTOs and existing receipt formats. Short command acceptance owns one transaction; transport never holds that transaction. Existing execution, Git, debug, snapshot, Stop and per-worker cleanup handlers remain responsible for their work.

**Tech Stack:** Java 21, Spring Boot, PostgreSQL, Python unittest, browser JavaScript, self-contained HTML.

**Spec:** The accepted OperationGateway proposal in this chat; worker-execution-design.html and worker-execution-lab-design.html.

## Global Constraints

- Limit implementation to lab Run/Gate and the agreed documentation; preserve pre-existing changes.
- Assigned workers/PVCs do not change on offline or restart.
- Check current access before replay; check mutable phase/version only for a new command.
- Preserve existing receipt scopes and DTO serialization for compatibility; new policies declare their scope/hash binding explicitly.
- Do not hold a DB transaction while proxying HTTP; do not make a receipt promise exactly-once Git/ACP effects.
- Build candidate JARs outside live delivery paths and test against disposable PostgreSQL/JVMs. No screenshots.

## Review Focus

- Lost response after commit, followed by replay while owner is offline.
- Concurrent duplicates through two pods and rollback of the first command.
- Same key with different input and access revoked before replay.
- Ready receipt precedes current Gate phase and worker-incarnation checks.
- The client preserves the original key/body after an uncertain response.

### Task 1: Regression

- [x] Add runtime_operation_gateway_test.py: real Gate comment accepted by owner, replay through another pod while owner is offline returns its receipt.
- [x] Confirm the current runtime returns 503 for this regression.

### Task 2: Common gateway and adapters

- [x] Declare Run/Gate operations and their four execution policies with path-template bindings instead of Run/Gate URL regex lists.
- [x] Factor short atomic receipt acceptance into OperationGateway; reuse it from native Run creation and review receipts. Retain the existing long finalization protocol.
- [x] Authenticate/check resource access, decode typed commands and inspect completed receipts before resolving an owner. Reuse native response mappers and existing receipt/work tables.
- [x] Keep local/remote HTTP delivery in the existing adapter; apply assignment/incarnation checks only when actual owner I/O is required.
- [x] Preserve the lab client's pending key and original request body through uncertain delivery/reload using IndexedDB.

### Task 3: Verification

- [x] Test lost response/offline replay, duplicates, rollback, conflicting payload, revoked rights, durable Gate acceptance and representative Run/owner reads.
- [x] Build/test isolated candidate runtime and panel; run lab regressions and existing browser coverage with a focused retry assertion.

### Task 4: Documentation and delivery

- [x] Update readable and interactive HTML views with operation policies, transaction order, acceptance versus execution and replay tests.
- [x] Update audit and verification notes; check HTML navigation, links and layout.
- [x] Refresh the idle live lab only after verification, preserving DB/environment/PVCs.
