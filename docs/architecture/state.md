# State Diagrams — HGD SDLC Platform

## 1. Run Execution Lifecycle

```mermaid
stateDiagram-v2
    [*] --> CREATED : createRun()

    CREATED --> RUNNING : startRun() / markRunStarted()
    RUNNING --> RUNNING : applyTransition() — move to next node
    RUNNING --> WAITING_GATE : node reaches human gate
    WAITING_GATE --> RUNNING : gate approved / input submitted

    RUNNING --> WAITING_PUBLISH : completeTerminalNode() — all nodes done
    WAITING_PUBLISH --> COMPLETED : publish succeeds (BRANCH / PR / LOCAL)
    WAITING_PUBLISH --> PUBLISH_FAILED : push or PR creation fails

    PUBLISH_FAILED --> WAITING_PUBLISH : retryRun() — retry publish

    RUNNING --> FAILED : node fails + no implicit_failure transition
    WAITING_GATE --> FAILED : gate cancelled / validation error

    FAILED --> RUNNING : retryRun() — resetRunForAgentRetry()
    FAILED --> RUNNING : giveUpRun() — skip to failure_node_id via GiveUpTransitionResolver
    RUNNING --> CANCELLED : cancelRun()
    WAITING_GATE --> CANCELLED : cancelRun()

    COMPLETED --> [*]
    CANCELLED --> [*]
    FAILED --> [*]
```

---

## 2. Node Execution Lifecycle

```mermaid
stateDiagram-v2
    [*] --> CREATED : createNodeExecution()

    CREATED --> RUNNING : node executor starts

    state RUNNING {
        [*] --> Executing
        Executing --> Validating : executor returns result
        Validating --> [*]
    }

    RUNNING --> SUCCEEDED : validateOutputs() passes
    RUNNING --> WAITING_GATE : human gate opened (approval/input node)
    WAITING_GATE --> RUNNING : gate resolved, execution continues
    RUNNING --> FAILED : executor throws NodeFailureException

    FAILED --> CREATED : resetRunForAgentRetry() → new attempt (attemptNo++)

    SUCCEEDED --> [*]
    FAILED --> [*]
    CANCELLED --> [*]

    RUNNING --> CANCELLED : run cancelled
    WAITING_GATE --> CANCELLED : run cancelled
```

---

## 3. Gate Instance Lifecycle

```mermaid
stateDiagram-v2
    [*] --> AWAITING_INPUT : openGate(HUMAN_INPUT)
    [*] --> AWAITING_DECISION : openGate(HUMAN_APPROVAL)

    AWAITING_INPUT --> SUBMITTED : submitInput(payload)
    SUBMITTED --> AWAITING_DECISION : AI processes input, requests approval

    AWAITING_DECISION --> APPROVED : approveGate()
    AWAITING_DECISION --> REWORK_REQUESTED : requestRework(comment)

    REWORK_REQUESTED --> AWAITING_INPUT : re-opened for human to revise

    note right of REWORK_REQUESTED
        Chat message saved in
        gate_chat_messages for context
    end note

    AWAITING_DECISION --> FAILED_VALIDATION : payload validation error

    APPROVED --> [*]
    FAILED_VALIDATION --> [*]
    CANCELLED --> [*]

    AWAITING_INPUT --> CANCELLED : cancelRun()
    AWAITING_DECISION --> CANCELLED : cancelRun()
```

---

## 4. Flow (Catalog) Publication Lifecycle

```mermaid
stateDiagram-v2
    [*] --> DRAFT : createFlow()

    DRAFT --> DRAFT : updateFlow() — edit YAML, metadata
    DRAFT --> PENDING_APPROVAL : publishFlow() — submit for review

    PENDING_APPROVAL --> APPROVED : approvePublication() × requiredApprovals
    PENDING_APPROVAL --> REJECTED : rejectPublication()

    REJECTED --> DRAFT : createFlow() new version / edit

    APPROVED --> PUBLISHING : PublicationJob starts (async)

    state PUBLISHING {
        [*] --> PushBranch
        PushBranch --> OpenPR
        OpenPR --> [*]
    }

    PUBLISHING --> PUBLISHED : job COMPLETED — PR merged / branch pushed
    PUBLISHING --> FAILED : job FAILED — push/PR error

    FAILED --> PUBLISHING : retryPublication()

    PUBLISHED --> [*]
    RETIRED --> [*]

    PUBLISHED --> DEPRECATED : lifecycleStatus = DEPRECATED
    DEPRECATED --> RETIRED : lifecycleStatus = RETIRED
```

---

## 5. Benchmark Run Lifecycle

```mermaid
stateDiagram-v2
    [*] --> RUNNING : createBenchmarkRun()

    state RUNNING {
        [*] --> RunA
        RunA --> RunB : runA completes
        RunB --> [*]
    }

    RUNNING --> WAITING_COMPARISON : both runs complete, diffs computed

    note right of WAITING_COMPARISON
        Human reviews diffA vs diffB
        and diffOfDiffs in UI
    end note

    WAITING_COMPARISON --> COMPLETED : humanVerdict submitted
    RUNNING --> FAILED : runA or runB fails

    COMPLETED --> [*]
    FAILED --> [*]
```

---

## 6. Publication Request (Cross-Entity)

```mermaid
stateDiagram-v2
    [*] --> DRAFT : entity created (Flow/Skill/Rule)

    DRAFT --> PENDING_APPROVAL : submit for review

    PENDING_APPROVAL --> APPROVED : enough APPROVE decisions
    PENDING_APPROVAL --> REJECTED : any REJECT decision

    APPROVED --> PUBLISHING : PublicationJob enqueued

    state PUBLISHING {
        [*] --> PENDING
        PENDING --> RUNNING : job picked up
        RUNNING --> COMPLETED : push + PR success
        RUNNING --> FAILED : error
        FAILED --> RUNNING : retry
    }

    PUBLISHING --> PUBLISHED : job COMPLETED
    PUBLISHING --> FAILED : job permanently failed

    FAILED --> PUBLISHING : manual retry

    PUBLISHED --> [*]
    REJECTED --> [*]
```
