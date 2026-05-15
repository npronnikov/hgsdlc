# Sequence Diagrams — HGD SDLC Platform

## 1. Flow Execution — Run Lifecycle

```mermaid
sequenceDiagram
    participant Client as Client (UI/API)
    participant CTL as RuntimeController
    participant LC as RunLifecycleService
    participant TX as RunStateTxService
    participant STEP as RunStepService
    participant ROUTER as NodeExecutionRouter
    participant AI as AiNodeExecutionService
    participant CMD as CommandNodeExecutionService
    participant GATE as RunGateOrchestrationService
    participant REPO as ExecutionRepositories
    participant DB as Database

    Client->>CTL: POST /api/runs {flowCanonicalName, featureRequest}
    CTL->>LC: createRun(CreateRunCommand, user)
    LC->>TX: createRun() @REQUIRES_NEW
    TX->>REPO: save(RunEntity[CREATED])
    TX->>DB: INSERT runs
    TX-->>LC: RunEntity
    LC->>LC: dispatchStart async
    LC-->>CTL: RunResponse

    note over LC: Async thread
    LC->>TX: markRunStarted() @REQUIRES_NEW
    TX->>DB: UPDATE runs SET status=RUNNING

    loop Each node in graph
        LC->>STEP: processRunStep(runId)
        STEP->>REPO: load RunEntity, resolve currentNode

        alt AI node
            STEP->>AI: execute(run, node, nodeExecution)
            AI->>AI: renderInstructionTemplate()
            AI->>AI: resolveReworkContext()
            AI->>ROUTER: invoke CodingAgentPort.materializeWorkspace()
            AI->>ROUTER: invoke ProcessExecutionPort.execute(agentCommand)
            ROUTER-->>AI: AgentResult (stdout, exit code)
            AI->>AI: validateOutputs()
            AI->>TX: markNodeExecutionSucceeded()
            TX->>DB: UPDATE node_executions SET status=SUCCEEDED

        else Command node
            STEP->>CMD: execute(run, node, nodeExecution)
            CMD->>ROUTER: ProcessExecutionPort.execute(shellCommand)
            ROUTER-->>CMD: CommandResult
            CMD->>CMD: extractStepSummary(stdout)
            CMD->>CMD: validateOutputs()
            CMD->>TX: markNodeExecutionSucceeded()

        else Human Gate node
            STEP->>GATE: skipOrOpenGate(run, node)
            alt skipGates=true
                GATE->>TX: applyTransition(on_approve)
            else
                GATE->>TX: openGate() → GateInstanceEntity[AWAITING_INPUT]
                TX->>DB: INSERT gate_instances
                GATE->>TX: markRunWaitingGate()
                TX-->>STEP: WAITING_GATE
                STEP-->>LC: suspend loop
            end

        else Terminal node
            STEP->>GATE: completeTerminalNode(run)
            GATE->>GATE: checkGiveUp(auditEvents)
            alt give_up requested
                GATE->>TX: failRun(FAILED)
            else normal completion
                GATE->>TX: completeRun(COMPLETED)
                GATE->>GATE: dispatchPublish async
            end
        end

        STEP->>TX: applyTransition(nextNodeId)
        TX->>DB: UPDATE runs SET currentNodeId
        TX->>DB: INSERT audit_events
    end

    LC-->>Client: Run reaches terminal state
```

---

## 2. Human Gate — Approval Flow

```mermaid
sequenceDiagram
    participant Agent as Agent (AI Process)
    participant STEP as RunStepService
    participant GATE as RunGateOrchestrationService
    participant GTX as GateTxService
    participant ATX as AuditTxService
    participant REPO as GateInstanceRepository
    participant Client as Human Approver (UI)
    participant CTL as RuntimeController
    participant LC as RunLifecycleService

    Agent-->>STEP: node execution completes
    STEP->>GATE: skipOrOpenGate(run, humanApprovalNode)
    GATE->>GTX: openGate(runId, nodeExecutionId, HUMAN_APPROVAL)
    GTX->>REPO: save GateInstance[AWAITING_DECISION]
    GTX->>ATX: appendAudit(gate_opened)
    GATE->>GTX: markNodeWaitingGate()
    GATE-->>STEP: WAITING_GATE
    STEP-->>STEP: suspend step loop

    note over Client: Human reviews in UI
    Client->>CTL: POST /runs/{runId}/gates/{gateId}/approve {comment}
    CTL->>GATE: approveGate(runId, gateId)
    GATE->>GTX: markGateApproved()
    GTX->>REPO: UPDATE gate_instances SET status=APPROVED
    GTX->>ATX: appendAudit(gate_approved)
    GATE->>LC: resumeRun(runId) async

    LC->>STEP: processRunStep(runId)
    STEP->>TX: applyTransition(on_approve)
    Note over STEP: run continues from next node
```

---

## 3. Human Gate — Input Submission + Rework

```mermaid
sequenceDiagram
    participant Client as Human (UI)
    participant CTL as RuntimeController
    participant GATE as RunGateOrchestrationService
    participant GTX as GateTxService
    participant REPO as GateInstanceRepository
    participant CHAT as GateChatMessageRepository
    participant LC as RunLifecycleService
    participant STEP as RunStepService

    note over REPO: Gate opened with AWAITING_INPUT
    Client->>CTL: POST /runs/{runId}/gates/{gateId}/input {payload}
    CTL->>GATE: submitInput(runId, gateId, payload)
    GATE->>GTX: markGateSubmitted(payload)
    GTX->>REPO: UPDATE status=SUBMITTED, payloadJson=...
    GATE->>LC: resumeRun async

    LC->>STEP: processRunStep(runId)
    STEP->>STEP: inject gate payload into node context
    STEP->>AI: execute(node with input payload)

    note over AI: AI processes human input, may produce artifact
    AI-->>STEP: NodeResult

    alt AI requests rework
        STEP->>GATE: requestRework check
        Client->>CTL: POST /runs/{runId}/gates/{gateId}/rework {comment}
        CTL->>GATE: requestRework(runId, gateId)
        GATE->>GTX: markGateRework()
        GTX->>REPO: UPDATE status=REWORK_REQUESTED
        GTX->>CHAT: save GateChatMessage(role=human, content=comment)
        GATE->>LC: resumeRun async
    end
```

---

## 4. Publication Pipeline

```mermaid
sequenceDiagram
    participant GATE as RunGateOrchestrationService
    participant PUB as RunPublishService
    participant PTX as PublishPipelineTxService
    participant GIT as SCM/Git (external)
    participant DB as Database

    GATE->>PUB: dispatchPublish(run) async
    PUB->>PTX: markRunWaitingPublish()
    PTX->>DB: UPDATE runs SET status=WAITING_PUBLISH

    PUB->>PUB: resolvePublishMode(run)

    alt publishMode = BRANCH
        PUB->>GIT: push workBranch to remote
        PUB->>PTX: markPushSucceeded(commitSha)
        PTX->>DB: UPDATE runs SET pushStatus=SUCCEEDED
    else publishMode = PR
        PUB->>GIT: push workBranch
        PUB->>GIT: createPullRequest(workBranch → targetBranch)
        GIT-->>PUB: PR URL, PR number
        PUB->>PTX: markPrCreated(prUrl, prNumber)
        PTX->>DB: UPDATE runs SET prStatus=SUCCEEDED, publishedPrUrl=...
    else publishMode = LOCAL
        note over PUB: no push, work stays local
    end

    PUB->>PTX: completeRun(COMPLETED)
    PTX->>DB: UPDATE runs SET status=COMPLETED, publishStatus=SUCCEEDED
```

---

## Workflow Status

| Workflow | Status | Notes |
|---|---|---|
| Flow Execution (Run Lifecycle) | ✅ Complete | Full loop with AI/Command/Gate/Terminal nodes |
| Human Gate — Approval | ✅ Complete | approve, rework, cancel all implemented |
| Human Gate — Input Submission | ✅ Complete | payload injection and rework loop implemented |
| Publication Pipeline | ✅ Complete | BRANCH, PR, LOCAL modes implemented |
| Retry / GiveUp | ✅ Complete | GiveUpTransitionResolver, retryRun implemented |
| Run Recovery on Startup | ✅ Complete | recoverActiveRuns() in RunLifecycleService |
