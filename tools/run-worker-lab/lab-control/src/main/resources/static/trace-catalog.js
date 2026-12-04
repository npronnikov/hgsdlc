"use strict";

const flowStages = [
  ["request", "Запрос"], ["create-command", "CreateRunCommand"], ["project", "Ожидание проекта"], ["assign", "Назначение"], ["checkout", "Checkout"], ["ai1", "ИИ1"], ["input", "Ввод"],
  ["ai2", "ИИ2"], ["approval", "Одобрение"], ["command", "Команда Flow"], ["publish", "Git"],
  ["complete", "Завершён"], ["interrupt", "Stop / сбой"],
];

const coreLanes = {
  client: "Клиент",
  api: "Входной API-pod",
  database: "PostgreSQL",
  worker: "Воркер-владелец",
};
const optionalLanes = {
  acp: "ACP-агент",
  git: "Git remote",
  disk: "Диск владельца",
  command: "Командная JVM",
  scheduler: "Планировщик",
};
const laneLabels = {...coreLanes, ...optionalLanes};
const frame = (file, method, anchor, through) => ({file: file + ".java", name: file + "." + method, anchor, through});
const recordFrame = (file, anchor, through, explanation, name = "CreateRunCommand") =>
  ({file: file + ".java", name, anchor, through, kind: "record", explanation});
const backend = (file, method, anchor, through, explanation) =>
  ({...frame(file, method, anchor, through), file: "backend-" + file + ".java", explanation});
const tx = (method, anchor, through) => frame("RunStateTxService", method, anchor, through);
const placement = (method, anchor, through) => frame("RunPlacementTxService", method, anchor, through);
const command = (method, anchor, through) => frame("RunCommandService", method, anchor, through);
const query = (method, anchor, through) => frame("RunQueryService", method, anchor, through);
const repo = (method, anchor) => frame("RunRepositoryAdapter", method, anchor);
const gate = (method, anchor) => frame("GateRepositoryAdapter", method, anchor);
const appendEventFrame = frame("RunEventRepositoryAdapter", "append", "public void append(");
const turn = (method, anchor, through) => frame("AcpTurnRunner", method, anchor, through);
const tick = (method, anchor, through) => frame("RunTickService", method, anchor, through);

const endTurn = turn("run", "public boolean run(");
const gitPublish = frame("RunEffectService", "publish", "public void publish(");
const processFrame = (method, anchor) => frame("AcpProcessAdapter", "TurnProcess." + method, anchor);
const acpCall = processFrame("call", "private JsonNode call(");
const authorize = tx("authorizePublish", "public Effect authorizePublish(");
const fail = tx("executionFailure", "public void executionFailure(");

const event = (title, explanation, route, frames, stage, parents) =>
  ({title, explanation, route, frames, stage, parents});

const createRunCall = frame("RunWorkerControllerAdapter", "create", "commands.createRun(command,");
const createRunPath = [
  createRunCall,
  command("createRun", "return placement.createRun("),
  placement("createRun", "return receipts.once(", "() -> placeNewRun("),
  frame("RequestReceiptRepositoryAdapter", "once", "T response = action.get();", "return response;"),
];
const placeNewRunFrame = (anchor, through) =>
  ({...placement("placeNewRun", anchor, through), via: "action.get", preferred: true});

const poolFrames = [placement("selectWorker", "private Optional<WorkerSelection> selectWorker("),
  frame("WorkerRepositoryAdapter", "lockAll", "public void lockAll("),
  frame("WorkerRepositoryAdapter", "assignmentPool", "public WorkerPool assignmentPool("),
  frame("WorkerPool", "shortestQueue", "public Optional<String> shortestQueue()")];
const initialPlacement = placement("initialPlacement", "private Optional<WorkerSelection> initialPlacement(");
const eventAt = repo("eventAt", "private void eventAt(");
const saveNewRunFrames = [repo("saveNewRun", "public void saveNewRun("), repo("insert", "private void insert("),
  repo("addRepository", "private void addRepository("), eventAt];
const poolExplanation = "Транзакция читает реестр под блокировкой и выбирает READY-воркера со свежим heartbeat, ненулевой ёмкостью и самой короткой очередью. Наблюдение об отборе записывается вместе с назначением.";
const projectQueueScheduler = frame("RunQueueSchedulerAdapter", "admitProjectWaiters", "queue.admitProjectWaiters();");
const projectQueueLoop = frame("RunQueueService", "admitProjectWaiters",
  "for (UUID project : runs.projectsWithReadyWaiters())", "placement.admitWaitingProject(project).ifPresent(");
const afterWaitPool = event("Отбор воркера из пула", poolExplanation, ["scheduler", "database"], [
  projectQueueScheduler, projectQueueLoop,
  placement("admitWaitingProject", "public Optional<UUID> admitWaitingProject(", "if (selected.isEmpty())"),
  ...poolFrames,
], "assign", [-1, 0, 1, 2, 3, 3, 3]);
const wakeFrames = [command("wake", "var owner = registry.binding(id);", "routing.wake(id, owner);"),
  frame("RoutingRunWorkerAdapter", "wake", "public void wake("), command("receiveWake", "public void receiveWake(")];

const traceCatalog = {
  CREATE_REQUEST_RECEIVED: event("Пришёл запрос",
    "Контроллер собирает CreateRunCommand в памяти. Событие о приёме появится в журнале при записи Run.",
    ["client", "api"], [{...frame("RunWorkerControllerAdapter", "create", "var command = new CreateRunCommand("),
      explanation: "Выбирает проект из URL или тела и собирает CreateRunCommand в памяти. Сохранение начнётся внутри следующего вызова commands.createRun."},
      recordFrame("CreateRunCommand", "public record CreateRunCommand(", undefined, "Параметры прикладной команды создания Run в стенде.")], "request"),
  CREATE_RUN_COMMAND_VALIDATED: event("CreateRunCommand проверена",
    "RunCommandService проверяет параметры в памяти, затем вызывает транзакцию размещения в том же HTTP-потоке. Время проверки попадёт в журнал при записи Run.",
    ["api", "api"], [createRunCall,
      {...command("createRun", "createRunValidator.validate(command);", "return placement.createRun("), preferred: true},
      frame("CreateRunValidator", "validate", "public void validate("),
      frame("TextValidator", "requireNonBlankUtf8", "public void requireNonBlankUtf8(")], "create-command"),
  WAITING_PROJECT: event("Run ждёт освобождения проекта",
    "Транзакция создания сохраняет Run со статусом WAITING_PROJECT и исходные ветки в PostgreSQL. Планировщик назначит воркера при допуске из очереди.",
    ["api", "database"], [
      ...createRunPath,
      placeNewRunFrame("runs.saveNewRun(", "return new RunActionResult(id, WAITING_PROJECT);"),
      initialPlacement, placement("mustWaitForProject", "private boolean mustWaitForProject("),
      repo("lockProject", "public boolean lockProject("), repo("activeInProject", "public boolean activeInProject("),
      repo("firstProjectWaiter", "public Optional<UUID> firstProjectWaiter("),
      ...saveNewRunFrames, repo("event", "public void event("),
    ], "project", [-1, 0, 1, 2, 3, 4, 5, 6, 6, 6, 4, 10, 10, 10, 4]),
  WORKER_POOL_EVALUATED: event("Отбор воркера из пула", poolExplanation, ["api", "database"], [
    ...createRunPath,
    placeNewRunFrame("Optional<WorkerSelection> placement = initialPlacement("),
    initialPlacement,
    ...poolFrames,
  ], "assign", [-1, 0, 1, 2, 3, 4, 5, 6, 6, 6]),
  CREATED: event("Владелец закреплён",
    "Транзакция HTTP-запроса записывает Run с владельцем, исходные ветки и ответ для ключа повтора до ответа HTTP 201. Доставка wake ставится в очередь после COMMIT.",
    ["api", "database"], [
      ...createRunPath,
      placeNewRunFrame("runs.saveNewRun(", "return new RunActionResult(id, CREATED);"),
      ...saveNewRunFrames,
      repo("recordWorkerSelection", "public void recordWorkerSelection("), eventAt,
      repo("event", "public void event("),
      {file: "worker-lab.sql", name: "PostgreSQL.capture_run_event_snapshot", anchor: "CREATE FUNCTION lab_runtime.capture_run_event_snapshot"},
    ], "assign", [-1, 0, 1, 2, 3, 4, 5, 5, 5, 4, 9, 4, 11]),
  PROJECT_ADMITTED: event("Проект свободен, владелец назначен",
    "Планировщик выбрал первый ожидающий Run проекта. Транзакция повторно проверила допуск и перевела Run в CREATED. После COMMIT отправляется wake.",
    ["scheduler", "database"], [projectQueueScheduler, projectQueueLoop,
      repo("projectsWithReadyWaiters", "public List<UUID> projectsWithReadyWaiters("),
      placement("admitWaitingProject", "if (!runs.admitWaiting(", "runs.event(id, workerId, incarnation, \"PROJECT_ADMITTED\""),
      repo("admitWaiting", "public boolean admitWaiting("),
      repo("recordWorkerSelection", "public void recordWorkerSelection("), eventAt,
      repo("event", "public void event(")], "assign"),
  REASSIGNED: event("CREATED перенесён",
    "Heartbeat прежнего владельца истёк. Новое назначение получает следующую версию.",
    ["scheduler", "database"], [frame("RunQueueSchedulerAdapter", "scan", "queue.scan();"),
      frame("RunQueueService", "scan", "if (registry.transferCreated(id))"),
      frame("WorkerRegistryService", "transferCreated", "public boolean transferCreated("),
      repo("transfer", "public void transfer(")], "assign"),
  WAKE_ROUTED: event("Межподовый wake направлен владельцу",
    "После COMMIT пул lab-wake-* находит адрес владельца по реестру и отправляет wake через внутренний HTTP.",
    ["api", "worker"], wakeFrames, "assign"),
  SCHEDULER_WAKE_ROUTED: event("Планировщик направил wake владельцу",
    "После фиксации назначения планировщик RunQueueSchedulerAdapter ставит доставку wake в пул lab-wake-*. Пул отправляет сигнал владельцу через внутренний HTTP.",
    ["scheduler", "worker"], wakeFrames, "assign"),
  TICK_STARTED: event("Воркер начал тик",
    "Пул lab-run-* занял локальный слот. После сверки инкарнации и версии назначения воркер выбирает действие по сохранённому статусу Run.",
    ["worker", "worker"], [command("receiveWake", "admission.submit(id, slot -> ticks.tick("),
      frame("LocalRunAdmission", "submit", "executor.execute(() -> {", "again = task.execute(slot);"),
      {...tick("tick", "trace.record(id, \"TICK_STARTED\""), via: "task.execute", preferred: true}]),
  GIT_CHECKOUT_DONE: event("Checkout репозитория завершён",
    "Git подготовил указанный репозиторий во временном workspace. Очередь открывается после проверки всех репозиториев и манифеста.",
    ["worker", "git"], [frame("RunWorkspaceAdapter", "prepare", "git.run(staging, \"clone\"", "trace.record(run.id(), \"GIT_CHECKOUT_DONE\""),
      frame("GitCommandsAdapter", "run", "public String run(")], "checkout"),
  WORKSPACE_READY: event("Workspace подтверждён",
    "Владелец проверил манифест на томе и одним COMMIT сохранил фактические SHA checkout и статус QUEUED.",
    ["worker", "database"], [tick("prepare", "var bases = workspace.prepare(", "boolean ready = tx.workspaceReady("),
      frame("RunWorkspaceAdapter", "prepare", "public Map<String, String> prepare("),
      {...tx("workspaceReady", "runs.markReady(run.id());", "events.append(run.id(), \"WORKSPACE_READY\""), preferred: true},
      repo("pinBase", "public void pinBase("), repo("markReady", "public void markReady("), appendEventFrame], "checkout"),
  ACP_SESSION_READY: event("Сессия ACP готова",
    "Дочерняя JVM создала или загрузила сессию. Следующий транзакционный шаг сохранит попытку и разрешит промпт.",
    ["worker", "acp"], [turn("openSession", "private UUID openSession("),
      processFrame("createSession", "public UUID createSession("),
      processFrame("loadSession", "public void loadSession("),
      acpCall, frame("LabAgentMain", "dispatch", "case \"session/new\""),
      acpCall, frame("LabAgentMain", "dispatch", "case \"session/load\"")]),
  DELIVERY_PERMITTED: event("Старт попытки зафиксирован",
    "В PostgreSQL сохранены идентификаторы попытки, тика и сессии. Только после COMMIT разрешён промпт или команда.",
    ["worker", "database"], [turn("permit", "RunStateTxService.Attempt permit = tx.begin("), tx("begin", "public Attempt begin("),
      repo("markRunning", "public void markRunning(")]),
  ACP_RESULT: event("ACP вернул результат",
    "Агент ответил на session/prompt. Владелец определит следующий переход и при необходимости откроет Gate.",
    ["acp", "worker"], [turn("prompt", "process.prompt(session,", "trace.record(run.id(), \"ACP_RESULT\""),
      processFrame("prompt", "public void prompt("),
      acpCall, frame("LabAgentMain", "prompt", "private Object prompt(")]),
  ADJACENT_AI_PENDING: event("Выбрана соседняя AI-нода",
    "Движок завершил попытку ИИ1 и сохранил позицию AI_FOLLOWUP. Следующая попытка может использовать тот же процесс.",
    ["worker", "database"], [endTurn, tx("advanceAdjacent", "public boolean advanceAdjacent(")], "ai1"),
  GATE_OPENED: event("Открыт Gate",
    "Записан конкретный экземпляр Gate. Run ждёт решения, а при уточнении сохранён идентификатор возобновляемой попытки.",
    ["worker", "database"], [turn("run", "tx.finish(run, expected, permit, gate, instruction);"),
      tx("finish", "gates.open(gate,", "events.append(run.id(), \"GATE_OPENED\""), gate("open", "public void open(")]),
  PROCESS_EXITED: event("Дочерняя JVM завершилась",
    "Управляемый процесс вышел. Локальный слот освободится после выхода текущего тика.",
    ["acp", "worker"], [turn("run", "trace.record(runId, \"PROCESS_EXITED\""),
      frame("AcpProcessAdapter", "TurnProcess.close", "public void close(")]),
  GATE_COMMENTED: event("Комментарий записан",
    "Добавлено сообщение и увеличена версия обсуждения Gate.",
    ["api", "database"], [frame("GateDecisionService", "comment", "public Message comment("), gate("addMessage", "public void addMessage(")]),
  REVIEW_OPENED: event("Ревью открыто",
    "Для Gate сохранены исходный вердикт и цикл со своей версией.",
    ["api", "database"], [frame("GateDecisionService", "startReview", "public GateReview startReview("),
      frame("GateReviewRepositoryAdapter", "open", "public void open(")], "approval"),
  REVIEW_VOTE: event("Голос записан",
    "Сохранён голос роли и обновлена версия цикла. После второго голоса система сравнивает оба вердикта с исходным решением.",
    ["api", "database"], [frame("GateDecisionService", "vote", "public GateReviewDecisionResult vote("),
      frame("GateReview", "validate", "public void validate("), frame("GateReviewRepositoryAdapter", "vote", "public void vote(")], "approval"),
  REVIEW_RETURNED_TO_ASSIGNEE: event("Ревью ждёт решения исполнителя",
    "Один или оба вердикта разошлись с исходным решением. Gate ожидает отдельной команды approve или request-rework.",
    ["api", "database"], [frame("GateDecisionService", "vote", "if (!matched)", "return new GateReviewDecisionResult(reviews.get(gateId, false), null);"),
      frame("GateReviewRepositoryAdapter", "finish", "public void finish("), gate("close", "public void close(")], "approval", [-1, 0, 0]),
  GATE_ACCEPTED: event("Решение Gate принято",
    "Сохранены решение и принятый ввод. Run в QUEUED с gate_id ждёт, пока владелец применит решение.",
    ["api", "database"], [frame("GateDecisionService", "accept", "private RunActionResult accept("),
      gate("accept", "public void accept("),
      repo("enqueueGate", "public void enqueueGate("), appendEventFrame]),
  GATE_FILE_WRITTEN: event("Файл записан на том владельца",
    "Запись requirements.md уже завершилась. Строка artifact_versions появится после отдельной фиксации применения.",
    ["worker", "disk"], [tick("applyGate", "workspace.writeInput(", "trace.record(run.id(), \"GATE_FILE_WRITTEN\""),
      frame("RunWorkspaceAdapter", "writeInput", "public void writeInput(")], "input"),
  GATE_APPLIED: event("Решение применено",
    "Владелец сохранил следующую позицию. Для ввода файла транзакция также зафиксировала путь и SHA-256 артефакта.",
    ["worker", "database"], [tick("applyGate", "return tx.applyGate(", "input == null ? null : input.digest());"),
      tx("applyGate", "public boolean applyGate("),
      gate("markApplied", "public void markApplied("), repo("applyContinuation", "public void applyContinuation(")]),
  OWNER_FILE_READ: event("Query · Владелец прочитал файл",
    "Владелец сверяет назначение, читает файл со своего тома и добавляет OWNER_FILE_READ в журнал. Ответ возвращает содержимое или метаданные файла.",
    ["worker", "disk"], [frame("RunWorkerControllerAdapter", "file", "return mapper.toRunFileContentResponse(id, queries.findRunFile(id, path));"),
      query("findRunFile", "public FileView findRunFile("),
      frame("RoutingRunWorkerAdapter", "read", "public FileView read("),
      frame("RunWorkerControllerAdapter", "read", "return queries.receiveRead("),
      query("receiveRead", "public FileView receiveRead("),
      frame("RunWorkspaceAdapter", "read", "public FileView read("),
      frame("RuntimeRestMapper", "toRunFileContentResponse", "public RunFileContentResponse toRunFileContentResponse(")]),
  COMMAND_RESULT: event("Получен результат команды",
    "Владелец получил код возврата лабораторной команды. При успехе следующий COMMIT открывает публикацию.",
    ["command", "worker"], [turn("run", "process.executeCommand()", "trace.record(runId, \"COMMAND_RESULT\""),
      processFrame("executeCommand", "public int executeCommand("), acpCall,
      frame("LabAgentMain", "dispatch", "if (command)")], "command"),
  WAITING_PUBLISH: event("Команда завершена",
    "Попытка завершена. Run переведён в WAITING_PUBLISH, чтобы владелец мог обработать обе цели публикации.",
    ["worker", "database"], [turn("run", "return tx.finish(run, expected, permit, null, null);"),
      tx("finish", "runs.markWaitingPublish(", "events.append(run.id(), \"WAITING_PUBLISH\""),
      repo("markWaitingPublish", "public void markWaitingPublish(")], "publish"),
  PUBLISH_PERMITTED: event("Git-публикация разрешена",
    "Для репозитория зафиксированы прежний и целевой SHA. После COMMIT воркер сверяет ref и при необходимости отправляет push.",
    ["worker", "database"], [frame("RunEffectService", "publish", "String wanted = git.prepareCommit(", "effect = tx.authorizePublish("),
      frame("GitCommandsAdapter", "prepareCommit", "public String prepareCommit("),
      frame("GitCommandsAdapter", "readRemote", "public String readRemote("),
      authorize, repo("authorizeEffect", "public boolean authorizeEffect(")], "publish"),
  GIT_PUSH_RETURNED: event("Git push вернул успех",
    "Воркер сверит удалённый ref. До сверки эффект остаётся в состоянии PERMITTED.",
    ["git", "worker"], [frame("RunEffectService", "publish", "git.pushFixture(", "trace.record(run.id(), \"GIT_PUSH_RETURNED\""),
      frame("GitCommandsAdapter", "pushFixture", "public void pushFixture(")], "publish"),
  PUBLISH_CONFIRMED: event("Git ref подтверждён",
    "Удалённая ссылка совпала с целевым SHA. В PostgreSQL для этого репозитория зафиксирован CONFIRMED.",
    ["worker", "database"], [frame("RunEffectService", "publish", "tx.confirmPublish(run.id(), expected, alias);"),
      tx("confirmPublish", "runs.confirmEffect(", "events.append(id, \"PUBLISH_CONFIRMED\""),
      repo("confirmEffect", "public void confirmEffect(")], "publish"),
  COMPLETED: event("Run завершён",
    "Подтверждена публикация в оба репозитория. Итоговое состояние Run — COMPLETED.",
    ["worker", "database"], [tx("confirmPublish", "if (runs.allEffectsConfirmed(id))", "events.append(id, \"COMPLETED\""),
      repo("complete", "public void complete(")], "complete"),
  STOPPING: event("Stop принят",
    "Команда остановки записана в PostgreSQL. Владелец сигнализирует активному тику либо завершит остановку при свободном слоте.",
    ["api", "database"], [frame("RunWorkerControllerAdapter", "stop", "return runResponse(commands.stop("),
      command("stop", "public LabRunEntity stop("), tx("stop", "public LabRunEntity stop("),
      repo("stopping", "public void stopping(")], "interrupt"),
  CANCELLED: event("Run остановлен",
    "Воркер подтвердил остановку после освобождения слота или очистки процессов прежней инкарнации.",
    ["worker", "database"], [tx("cancelAfterExit", "public void cancelAfterExit("), repo("cancel", "public void cancel(")], "interrupt"),
  PROJECT_WAIT_CANCELLED: event("Ожидание проекта отменено",
    "API отменил ожидающий Run одним COMMIT. Следующий Run проекта сохраняет своё место в очереди.",
    ["api", "database"], [frame("RunWorkerControllerAdapter", "stop", "return runResponse(commands.stop("),
      command("stop", "public LabRunEntity stop("), tx("stop", "if (run.status() == WAITING_PROJECT)", "events.append(id, \"PROJECT_WAIT_CANCELLED\""),
      repo("cancelWaiting", "public void cancelWaiting(")], "interrupt"),
  CRASHED: event("Исполнение прервано",
    "Состояние текущей попытки сохранено как CRASHED. Продолжение требует явного решения о повторе.",
    ["worker", "database"], [frame("RunRecoveryService", "recover", "public void recover("), tx("recoverRunning", "public void recoverRunning(")], "interrupt"),
  CRASH_RETRY_AUTHORIZED: event("Повтор после сбоя разрешён",
    "POST /recover поставил Run в очередь. Для прерванной попытки сохранена ссылка retry_of.",
    ["api", "database"], [frame("RunWorkerControllerAdapter", "recover", "return runResponse(commands.recover("),
      command("recover", "public LabRunEntity recover("), tx("recover", "public LabRunEntity recover("),
      repo("enqueueRetry", "public void enqueueRetry(")]),
  NODE_RETRY_AUTHORIZED: event("Повтор узла поставлен в очередь",
    "POST /retry поставил упавший узел в очередь. Следующая попытка сохранит ссылку на предыдущую.",
    ["api", "database"], [frame("RunWorkerControllerAdapter", "retry", "return runResponse(commands.retry("),
      command("retry", "public LabRunEntity retry("), tx("retry", "public LabRunEntity retry("),
      repo("enqueueRetry", "public void enqueueRetry(")]),
  PUBLICATION_RETRY_AUTHORIZED: event("Публикация поставлена на повтор",
    "Run снова в WAITING_PUBLISH. Владелец начнёт со сверки ранее записанных целей.",
    ["api", "database"], [frame("RunWorkerControllerAdapter", "retryPublish", "return runResponse(commands.retryPublish("),
      command("retryPublish", "public LabRunEntity retryPublish("), tx("retryPublish", "runs.enqueuePublication("),
      repo("enqueuePublication", "public void enqueuePublication(")], "publish"),
  PUBLISH_FAILED: event("Публикация прервана",
    "Ошибка сохранена. Подтверждённые эффекты сохраняют своё состояние для следующей сверки.",
    ["worker", "database"], [gitPublish, fail], "interrupt"),
  START_INCOMPLETE: event("Тик отложен",
    "Ошибка старта сохранена. Run остался в очереди для следующего обхода.",
    ["worker", "database"], [tick("settleFailure", "private void settleFailure("), fail]),
  FAILED: event("Run завершился ошибкой",
    "Ошибка исполнения или подготовки сохранена в состоянии Run.",
    ["worker", "database"], [tick("settleFailure", "private void settleFailure("), fail], "interrupt"),
};

function describeEvent(row) {
  if (row.event === "WORKER_POOL_EVALUATED" && JSON.parse(row.detail ?? "null")?.afterProjectWait) return afterWaitPool;
  return traceCatalog[row.event] ?? event(row.event, "Событие журнала Run.", ["worker", "database"],
    [repo("event", "public void event(")]);
}

function eventRoute(row, step) {
  // The exit checkpoint is recorded after finish, which can already have advanced COMMAND to PUBLISH.
  if (row.event === "PROCESS_EXITED" && (row.position === "COMMAND" || row.position === "PUBLISH")) {
    return ["command", "worker"];
  }
  return step.route;
}

const createRequestEvents = new Set([
  "CREATE_REQUEST_RECEIVED", "CREATE_RUN_COMMAND_VALIDATED", "WORKER_POOL_EVALUATED", "WAITING_PROJECT", "CREATED",
]);
const tickEvents = new Set([
  "TICK_STARTED", "GIT_CHECKOUT_DONE", "WORKSPACE_READY", "ACP_SESSION_READY", "DELIVERY_PERMITTED", "ACP_RESULT",
  "ADJACENT_AI_PENDING", "GATE_OPENED", "PROCESS_EXITED", "GATE_FILE_WRITTEN", "GATE_APPLIED", "COMMAND_RESULT",
  "WAITING_PUBLISH", "PUBLISH_PERMITTED", "GIT_PUSH_RETURNED", "PUBLISH_CONFIRMED", "COMPLETED", "PUBLISH_FAILED",
  "START_INCOMPLETE", "FAILED",
]);
const schedulerEntrypoints = {
  WORKER_POOL_EVALUATED: "admitProjectWaiters",
  PROJECT_ADMITTED: "admitProjectWaiters",
  REASSIGNED: "scan",
};

const isStartupRecovery = row => row.event === "CRASHED"
  && (row.detail === "Previous worker incarnation exited" || row.detail === "Previous worker exited during delivery");

const runCommandRoutes = {
  STOPPING: "cancel",
  PROJECT_WAIT_CANCELLED: "cancel",
  CRASH_RETRY_AUTHORIZED: "recover",
  NODE_RETRY_AUTHORIZED: "retry",
  PUBLICATION_RETRY_AUTHORIZED: "publish/retry",
};

function eventExecution(row, from = eventRoute(row, describeEvent(row))[0]) {
  if (row.event === "SCHEDULER_WAKE_ROUTED") {
    return {label: "lab-wake-*", detail: "RunQueueSchedulerAdapter ставит доставку в пул lab-wake-*", background: true};
  }
  if (row.event === "WAKE_ROUTED") {
    return {label: "lab-wake-*", detail: "Пул RunCommandService.deliveries (lab-wake-*)", background: true};
  }
  const scheduler = schedulerEntrypoints[row.event];
  if (from === "scheduler" && scheduler) {
    return {label: "lab-scan-*", detail: "RunQueueSchedulerAdapter." + scheduler + " в пуле lab-scan-*", background: true};
  }
  if (isStartupRecovery(row)) {
    return {label: "Запуск воркера", detail: "RunRecoveryService.recover при запуске воркера", background: true};
  }
  if (tickEvents.has(row.event) || row.event === "CRASHED") {
    return {label: "lab-run-*", detail: "Пул LocalRunAdmission.executor (lab-run-*)", background: true};
  }
  if ((from === "client" || from === "api") && createRequestEvents.has(row.event)) {
    return {label: "POST · создание Run", detail: "Поток HTTP-запроса создания Run через /api/runs или /api/projects/{projectId}/runs"};
  }
  const commandRoute = runCommandRoutes[row.event];
  if (from === "api" && commandRoute) {
    return {label: "POST /" + commandRoute, detail: "Поток HTTP-запроса POST /api/runs/{id}/" + commandRoute};
  }
  if (from === "api" || row.event === "OWNER_FILE_READ") {
    return {label: "HTTP-запрос", detail: "Поток HTTP-запроса"};
  }
}

function stageFor(row) {
  const meta = describeEvent(row);
  if (meta.stage) return meta.stage;
  const detail = (row.detail ?? "").split(" ", 2)[1];
  if (row.event === "GATE_OPENED") {
    return {CLARIFICATION: "ai1", HUMAN_INPUT: "input", HUMAN_APPROVAL: "approval"}[detail] ?? "input";
  }
  if (row.event === "GATE_ACCEPTED") {
    return {ANSWER: "ai1", SUBMIT_INPUT: "input", APPROVE: "approval", REWORK: "approval"}[detail] ?? "approval";
  }
  if (row.run_status === "CREATED") return row.event === "WAKE_ROUTED" ? "assign" : "checkout";
  return {AI1: "ai1", AI_FOLLOWUP: "ai1", AI2: "ai2", COMMAND: "command", PUBLISH: "publish"}[row.position] ?? "assign";
}

// Fields written at each checkpoint. Observation events and worker heartbeats do not write Run state.
const stepWrites = {
  WAITING_PROJECT: {runs: "*", run_repositories: "*"},
  PROJECT_ADMITTED: {runs: ["worker_id", "assignment_version", "status", "queued_at"]},
  CREATED: {runs: "*", run_repositories: "*"},
  REASSIGNED: {runs: ["worker_id", "assignment_version"]},
  WORKSPACE_READY: {runs: ["status", "queued_at"], run_repositories: ["base_sha"]},
  DELIVERY_PERMITTED: {
    runs: ["status", "active_attempt", "shared_session", "retry_of"],
    node_executions: ["status", "tick_id"],
  },
  ADJACENT_AI_PENDING: {runs: ["position", "active_attempt"], node_executions: ["status"]},
  GATE_OPENED: {runs: ["status", "gate_id", "active_attempt"], node_executions: ["status"], gate_instances: "*"},
  GATE_COMMENTED: {gate_instances: ["discussion_version"], gate_messages: "*"},
  REVIEW_OPENED: {gate_instances: ["status", "version"], gate_review_cycles: "*"},
  REVIEW_VOTE: {gate_review_cycles: ["version"], gate_review_votes: "*"},
  REVIEW_RETURNED_TO_ASSIGNEE: {gate_instances: ["status", "version"], gate_review_cycles: ["state"]},
  GATE_ACCEPTED: {
    runs: ["status", "queued_at"],
    gate_instances: ["status", "version", "decision"],
    gate_review_cycles: ["state"],
    run_input_blob: "*",
  },
  GATE_APPLIED: {
    runs: ["position", "gate_id", "context"],
    gate_instances: ["status"],
    artifact_versions: "*",
  },
  WAITING_PUBLISH: {runs: ["status", "position", "active_attempt", "queued_at"], node_executions: ["status"]},
  PUBLISH_PERMITTED: {run_effect: "*"},
  PUBLISH_CONFIRMED: {run_effect: ["state"]},
  COMPLETED: {runs: ["status"]},
  STOPPING: {runs: ["status"], gate_instances: ["status", "version"], gate_review_cycles: ["state"]},
  CANCELLED: {runs: ["status"], node_executions: ["status"]},
  PROJECT_WAIT_CANCELLED: {runs: ["status"]},
  CRASHED: {runs: ["status", "error"], node_executions: ["status"]},
  CRASH_RETRY_AUTHORIZED: {runs: ["status", "retry_of", "active_attempt", "error", "queued_at"]},
  NODE_RETRY_AUTHORIZED: {runs: ["status", "retry_of", "active_attempt", "error", "queued_at"]},
  PUBLICATION_RETRY_AUTHORIZED: {runs: ["status", "error", "queued_at"]},
  PUBLISH_FAILED: {runs: ["status", "error"]},
  START_INCOMPLETE: {runs: ["error"]},
  FAILED: {runs: ["status", "error"], node_executions: ["status"]},
};

const tableKeys = {
  runs: ["id"],
  run_repositories: ["run_id", "alias"],
  node_executions: ["id"],
  gate_instances: ["id"],
  gate_messages: ["id"],
  gate_review_cycles: ["id"],
  gate_review_votes: ["cycle_id", "role_name"],
  run_input_blob: ["gate_id"],
  artifact_versions: ["gate_id"],
  run_effect: ["run_id", "effect_key"],
};

// Explicit parent indices for checkpoints with sibling calls. Other chains descend one frame at a time.
const backendTrace = {
  CREATE_REQUEST_RECEIVED: {
    frames: [
      backend("RuntimeController", "createRun", "return runCreationFacade.create(", undefined,
        "Получает аутентифицированного пользователя и выбирает источник запуска."),
      backend("RunCreationFacade", "create", "RunEntity run = commands.createRun(", undefined,
        "Через RuntimeRestMapper собирает CreateRunCommand и синхронно вызывает ExecutionCommandUseCase.createRun. Получает сохранённый Run и формирует ответ."),
      backend("RuntimeRestMapper", "toCreateRunCommand", "public CreateRunCommand toCreateRunCommand(", undefined,
        "Собирает команду приложения из запроса REST."),
      recordFrame("backend-CreateRunCommand", "public record CreateRunCommand(", ") {",
        "Команда основного backend содержит параметры Flow, окружения и репозиториев."),
    ],
  },
  CREATE_RUN_COMMAND_VALIDATED: {
    frames: [
      backend("RuntimeCommandService", "createRun", "public RunEntity createRun(", undefined,
        "Командный сервис делегирует создание Run сервису жизненного цикла."),
      backend("RunLifecycleService", "createRun", "public RunEntity createRun(", undefined,
        "Готовит Run и вызывает сохранение подготовленного запуска."),
      backend("RunLifecycleService", "prepareRun", "createRunValidator.validateCreateRunCommand(command);", "if (project.getStatus()",
        "Проверяет команду, права и проект до финальной транзакции."),
      backend("CreateRunValidator", "validateCreateRunCommand", "public void validateCreateRunCommand(", undefined,
        "Проверяет поля команды запуска основного приложения."),
    ],
  },
  WAITING_PROJECT: {
    frames: [
      backend("RunLifecycleService", "prepareRun", "if (!debugMode && !settingsService.isAllowParallelRuns())", "// REQ-02:",
        "При запрете параллельных запусков backend возвращает конфликт для активного Run с той же веткой. Очередь проекта реализована в стенде."),
    ],
  },
  CREATED: {
    frames: [
      backend("RunLifecycleService", "prepareRun", "return new PreparedRunCreation(runId, () -> {", "return run;",
        "Готовит параметры в памяти и файлы на диске. Возвращает PreparedRunCreation с лямбдой, которая при вызове persist передаёт данные в RunStateTxService.createRun для записи в БД."),
    ],
  },
  WAKE_ROUTED: {
    frames: [
      backend("RunCreationFacade", "create", "if (TransactionSynchronizationManager.isSynchronizationActive())", "return created;",
        "При создании Run старт диспетчеризуется после фиксации транзакции."),
      backend("RuntimeCommandService", "dispatchStartRun", "public void dispatchStartRun(", undefined,
        "Диспетчер помещает старт в локальный executor. Стенд отправляет сигнал закреплённому воркеру."),
    ],
  },
  OWNER_FILE_READ: {
    frames: [
      backend("RuntimeController", "runCodeFile", "public RunFileContentResponse runCodeFile(", undefined,
        "Передаёт чтение файла в ExecutionQueryUseCase.findRunFileContent и формирует HTTP-ответ."),
      backend("RuntimeQueryService", "findRunFileContent", "public RunFileContentResult findRunFileContent(", undefined,
        "Проверяет права на чтение и делегирует файловому сервису в read-only транзакции."),
    ],
  },
};

const frameParents = {
  PROJECT_ADMITTED: [-1, 0, 1, 1, 3, 3, 5, 3],
  WORKSPACE_READY: [-1, 0, 0, 2, 2, 2],
  ACP_SESSION_READY: [-1, 0, 0, 1, 3, 2, 5],
  REVIEW_VOTE: [-1, 0, 0],
  GATE_ACCEPTED: [-1, 0, 0, 0],
  GATE_APPLIED: [-1, 0, 1, 1],
  PUBLISH_PERMITTED: [-1, 0, 0, 0, 3],
};

// These pairs describe a method that is already on the stack at the preceding checkpoint.
const validatedRequestFrames = {
  "RunWorkerControllerAdapter.create": {event: "CREATE_RUN_COMMAND_VALIDATED"},
  "RunCommandService.createRun": {event: "CREATE_RUN_COMMAND_VALIDATED"},
};
const poolSelectionEvent = {event: "WORKER_POOL_EVALUATED"};
const framePredecessors = {
  CREATE_RUN_COMMAND_VALIDATED: {"RunWorkerControllerAdapter.create": {event: "CREATE_REQUEST_RECEIVED"}},
  WORKER_POOL_EVALUATED: validatedRequestFrames,
  WAITING_PROJECT: validatedRequestFrames,
  CREATED: {
    "RunWorkerControllerAdapter.create": poolSelectionEvent,
    "RunCommandService.createRun": poolSelectionEvent,
    "RunPlacementTxService.createRun": poolSelectionEvent,
    "RequestReceiptRepositoryAdapter.once": poolSelectionEvent,
    "RunPlacementTxService.placeNewRun": poolSelectionEvent,
  },
  PROJECT_ADMITTED: {"RunPlacementTxService.admitWaitingProject": poolSelectionEvent},
  GATE_APPLIED: {"RunTickService.applyGate": {event: "GATE_FILE_WRITTEN"}},
  WAITING_PUBLISH: {"AcpTurnRunner.run": {event: "COMMAND_RESULT"}},
  PROCESS_EXITED: {"AcpTurnRunner.run": {event: "WAITING_PUBLISH"}},
  GIT_PUSH_RETURNED: {"RunEffectService.publish": {event: "PUBLISH_PERMITTED", sameDetail: true}},
  PUBLISH_CONFIRMED: {"RunEffectService.publish": {event: "GIT_PUSH_RETURNED", sameDetail: true}},
  COMPLETED: {"RunStateTxService.confirmPublish": {event: "PUBLISH_CONFIRMED"}},
};

function framesFor(row, mode = "lab") {
  if (!row) return [];
  const reference = mode === "backend" ? backendTrace[row.event] : null;
  const step = describeEvent(row);
  let frames = reference?.frames ?? step.frames;
  if (row.event === "FAILED" && row.detail?.startsWith("Command exit ")) {
    frames = [endTurn, tx("failCommand", "public void failCommand(")];
  } else if (row.event === "CRASHED" && !isStartupRecovery(row)) {
    frames = [tick("settleFailure", "private void settleFailure("), fail];
  }
  const parents = reference ? null : step.parents ?? frameParents[row.event];
  const depths = [];
  return frames.map((entry, index) => {
    const parent = parents?.[index] ?? index - 1;
    const depth = parent < 0 ? 0 : depths[parent] + 1;
    depths.push(depth);
    return {...entry, index, parent, depth};
  });
}

const methodHints = {
  "AcpProcessAdapter.TurnProcess.call": "Отправляет команду агенту, читает его ответ и связывает ответ с запросом по идентификатору.",
  "AcpProcessAdapter.TurnProcess.close": "Останавливает запущенный процесс агента и ждёт, пока он освободит ресурсы.",
  "AcpProcessAdapter.TurnProcess.createSession": "Открывает сессию ACP в workspace Run.",
  "AcpProcessAdapter.TurnProcess.executeCommand": "Запускает лабораторную команду через процесс агента и читает код возврата.",
  "AcpProcessAdapter.TurnProcess.loadSession": "Возобновляет сохранённую сессию, если агент поддерживает её загрузку.",
  "AcpProcessAdapter.TurnProcess.prompt": "Формирует сообщение ACP и проверяет результат session/prompt.",
  "AcpTurnRunner.openSession": "Выбирает session ID текущей попытки или общей сессии Run. Загружает её через ACP либо открывает новую.",
  "AcpTurnRunner.permit": "При наличии сессии добавляет ACP_SESSION_READY в журнал. Через tx.begin фиксирует попытку, тик и RUNNING в PostgreSQL до промпта или команды.",
  "AcpTurnRunner.prompt": "Передаёт позицию Flow и контекст в session/prompt. Текст задачи агент читает из feature.txt. Затем воркер пишет ACP_RESULT в журнал и возвращает возможный вопрос.",
  "AcpTurnRunner.run": "Запускает дочерний процесс и передаёт результат AI-ноды или команды на фиксацию. При переходе на соседнюю AI-ноду может использовать тот же процесс.",
  "CreateRunValidator.validate": "Проверяет в памяти, что указаны projectId, режим сессии и допустимый текст задачи. Существование проекта проверяется при чтении строки проекта в транзакции размещения.",
  "GateDecisionService.accept": "В текущей транзакции сохраняет решение в gate_instances, переводит Run в QUEUED и пишет автора в журнал. Для ввода, уточнения и доработки кладёт байты и SHA-256 в run_input_blob.",
  "GateDecisionService.comment": "Проверяет текущий Gate и его обсуждение. В одной транзакции добавляет gate_messages, повышает discussion_version в gate_instances и сохраняет результат для ключа повтора.",
  "GateDecisionService.startReview": "Проверяет состояние и версию Gate. Сохраняет исходный вердикт в gate_review_cycles, переводит Gate в REVIEW и фиксирует ответ для ключа повтора.",
  "GateDecisionService.vote": "Пишет голос в gate_review_votes и повышает версию gate_review_cycles. После последнего голоса в той же транзакции либо принимает совпавший вердикт, либо ставит Gate в FINAL_DECISION.",
  "GateRepositoryAdapter.accept": "Записывает решение, ACCEPTED и новую версию Gate в gate_instances.",
  "GateRepositoryAdapter.addMessage": "Добавляет строку комментария и повышает версию обсуждения.",
  "GateRepositoryAdapter.markApplied": "Помечает решение Gate применённым после работы на стороне владельца.",
  "GateRepositoryAdapter.open": "Создаёт запись ожидания ответа для текущей попытки Run.",
  "GateReview.validate": "Сверяет версию ревью, допустимость решения и наличие предыдущего голоса этой роли.",
  "GateReviewRepositoryAdapter.open": "Вставляет цикл и исходное решение в gate_review_cycles, пишет REVIEW и новую версию в gate_instances.",
  "GateReviewRepositoryAdapter.vote": "Вставляет голос в gate_review_votes и повышает версию gate_review_cycles.",
  "GitCommandsAdapter.pushFixture": "Отправляет результат в тестовый Git-репозиторий, только если удалённый ref всё ещё имеет ожидаемое значение.",
  "GitCommandsAdapter.run": "Запускает команду Git в указанном каталоге и возвращает её вывод.",
  "GitCommandsAdapter.prepareCommit": "Добавляет изменённые файлы, при необходимости создаёт commit и возвращает SHA HEAD.",
  "GitCommandsAdapter.readRemote": "Читает SHA указанного ref на удалённой стороне.",
  "LabAgentMain.dispatch": "Выбирает, как обработать команду, полученную агентом по JSON-RPC.",
  "LabAgentMain.prompt": "Читает данные задачи из запроса и выполняет работу лабораторного агента над файлами.",
  "LocalRunAdmission.submit": "При свободном слоте резервирует его в памяти и передаёт RunTickService.tick в пул lab-run-*. Для Run с занятым слотом завершает вызов.",
  "PostgreSQL.capture_run_event_snapshot": "Триггер перед INSERT собирает видимые данные Run в поле snapshot новой строки lab_runtime.run_events.",
  "RequestReceiptRepositoryAdapter.once": "Пробует INSERT в lab_runtime.idempotency_keys. Для нового ключа синхронно выполняет action.get и сохраняет JSON-ответ в той же транзакции. При точном повторе возвращает сохранённый ответ.",
  "RoutingRunWorkerAdapter.wake": "Доставляет внутренний HTTP-сигнал воркеру-владельцу, если его адрес доступен.",
  "RunPlacementTxService.admitWaitingProject": "В транзакции планировщика проверяет допуск, обновляет владельца и статус ожидающего Run в lab_runtime.runs, затем записывает события в lab_runtime.run_events.",
  "RunPlacementTxService.createRun": "В транзакции HTTP-запроса передаёт лямбду placeNewRun в receipts.once. При новом ключе saveNewRun вставляет Run в lab_runtime.runs. Spring завершает COMMIT перед возвратом в RunCommandService.",
  "RunPlacementTxService.initialPlacement": "Проверяет проект под блокировкой. Если проект готов принять Run, читает пул и выбирает владельца.",
  "RunPlacementTxService.mustWaitForProject": "Блокирует проект и проверяет, должен ли новый Run встать за уже допущенным или ожидающим Run.",
  "RunPlacementTxService.placeNewRun": "Вызывается через action.get в уже открытой транзакции HTTP-запроса. Выбирает владельца или ожидание проекта. Через saveNewRun добавляет Run в lab_runtime.runs и ветки в lab_runtime.run_repositories, затем пишет события в lab_runtime.run_events.",
  "RunPlacementTxService.selectWorker": "Блокирует реестр, выбирает воркера с самой короткой очередью и фиксирует время выбора.",
  "RunQueueService.admitProjectWaiters": "Подбирает свободные проекты с очередью. После фиксации допуска будит назначенного владельца.",
  "RunEffectService.publish": "Фиксирует разрешение в run_effect до Git push. Сверяет удалённый ref и делает push, если цель ещё не достигнута. Через confirmPublish подтверждает результат в БД.",
  "RunEventRepositoryAdapter.append": "Добавляет строку в lab_runtime.run_events от имени текущей JVM. Внутри транзакции запись фиксируется вместе с операцией вызова.",
  "RunRecoveryService.recover": "При запуске воркера завершает процессы прежней инкарнации, переводит оставшиеся RUNNING в CRASHED и подтверждает отмену STOPPING.",
  "RunRepositoryAdapter.applyContinuation": "Сохраняет следующую позицию Flow и очищает gate_id.",
  "RunRepositoryAdapter.addRepository": "Вставляет в lab_runtime.run_repositories исходную ветку одного репозитория Run. Фактический SHA появится после checkout.",
  "RunRepositoryAdapter.admitWaiting": "Назначает владельца и записывает CREATED, если Run всё ещё ждёт допуска проекта.",
  "RunRepositoryAdapter.authorizeEffect": "Создаёт строку с ожидаемым прежним и целевым SHA результата.",
  "RunRepositoryAdapter.cancel": "Записывает CANCELLED в строку Run.",
  "RunRepositoryAdapter.cancelWaiting": "Пишет CANCELLED в строку ожидающего Run.",
  "RunRepositoryAdapter.complete": "Записывает COMPLETED после подтверждения всех публикаций.",
  "RunRepositoryAdapter.confirmEffect": "Помечает результат конкретного репозитория как подтверждённый.",
  "RunRepositoryAdapter.enqueueGate": "Переводит Run в QUEUED. По уже сохранённому gate_id воркер найдёт принятое решение.",
  "RunRepositoryAdapter.enqueuePublication": "Ставит Run обратно в очередь публикации и очищает прошлую ошибку публикации.",
  "RunRepositoryAdapter.enqueueRetry": "Ставит Run в очередь повтора и запоминает прежнюю попытку.",
  "RunRepositoryAdapter.event": "Выполняет INSERT в lab_runtime.run_events. Для событий с включённым триггером PostgreSQL вкладывает снимок строк в ту же запись.",
  "RunRepositoryAdapter.insert": "Выполняет INSERT в lab_runtime.runs. С назначенным владельцем пишет CREATED и версию назначения 1, для ожидания проекта — WAITING_PROJECT и версию 0.",
  "RunRepositoryAdapter.markReady": "Ставит QUEUED и записывает queued_at в lab_runtime.runs.",
  "RunRepositoryAdapter.markRunning": "Записывает RUNNING и связывает Run с новой или возобновлённой попыткой.",
  "RunRepositoryAdapter.markWaitingPublish": "Переводит Run на позицию публикации и снимает указатель текущей попытки.",
  "RunRepositoryAdapter.pinBase": "Записывает фактический SHA checkout в поле base_sha таблицы lab_runtime.run_repositories.",
  "RunRepositoryAdapter.projectsWithReadyWaiters": "Выбирает проекты с ожидающими Run. Сначала исключает занятые проекты с запретом параллелизма, затем применяет лимит.",
  "RunRepositoryAdapter.recordWorkerSelection": "Добавляет результат отбора в lab_runtime.run_events после записи Run или обновления назначения. Для времени события использует момент выбора воркера.",
  "RunRepositoryAdapter.saveNewRun": "Вставляет Run в lab_runtime.runs и исходные ветки app и lib в lab_runtime.run_repositories. Затем добавляет события приёма и проверки с ранее снятыми отметками времени в lab_runtime.run_events.",
  "RunRepositoryAdapter.stopping": "Записывает STOPPING в lab_runtime.runs.",
  "RunRepositoryAdapter.transfer": "Записывает нового владельца Run и увеличивает версию назначения.",
  "RunStateTxService.advanceAdjacent": "Завершает попытку ИИ1 и сохраняет переход на соседнюю AI-ноду.",
  "RunStateTxService.applyGate": "В PostgreSQL переводит Gate в APPLIED и записывает следующую позицию Flow в runs. Для ввода файла сохраняет путь и SHA-256 в artifact_versions после записи файла на диск.",
  "RunStateTxService.authorizePublish": "Сверяет назначение и статус WAITING_PUBLISH. Записывает ожидаемый и целевой SHA в run_effect перед Git push или читает ранее сохранённое разрешение.",
  "RunStateTxService.begin": "Сверяет назначение и статус. Создаёт или возобновляет node_executions, связывает попытку с тиком и записывает RUNNING в runs до промпта или команды.",
  "RunStateTxService.cancelAfterExit": "Проверяет назначение и STOPPING. Записывает CANCELLED в runs и, если она есть, в текущую попытку node_executions.",
  "RunStateTxService.confirmPublish": "Ставит CONFIRMED для одного репозитория в run_effect. Когда подтверждены все репозитории, той же транзакцией пишет COMPLETED в runs.",
  "RunStateTxService.executionFailure": "Сохраняет ошибку и подходящий статус в runs. Для прерванного исполнения также пишет CRASHED в текущую попытку.",
  "RunStateTxService.failCommand": "Завершает попытку и Run со статусом FAILED, если команда вернула ненулевой код.",
  "RunStateTxService.finish": "Сохраняет результат попытки. При необходимости открывает Gate или передаёт Run на публикацию.",
  "RunStateTxService.recoverRunning": "Помечает незавершённый RUNNING как CRASHED после ухода старого процесса.",
  "RunStateTxService.recover": "Проверяет статус CRASHED и ставит прерванную попытку в очередь. В строке Run сохраняется retry_of.",
  "RunStateTxService.retry": "Проверяет статус FAILED, наличие попытки и допуск проекта. Ставит упавший узел в очередь.",
  "RunStateTxService.retryPublish": "Проверяет статус PUBLISH_FAILED и возвращает Run в очередь публикации.",
  "RunStateTxService.stop": "Пишет CANCELLED для ожидания проекта или STOPPING для допущенного Run. В той же транзакции записывает оператора в журнал и при необходимости отменяет Gate и ревью.",
  "RunStateTxService.workspaceReady": "В потоке lab-run-* записывает SHA checkout в lab_runtime.run_repositories и QUEUED в lab_runtime.runs. Изменения фиксируются одним COMMIT.",
  "RunTickService.applyGate": "Читает решение и принятый ввод из БД. Для ввода сначала пишет requirements.md на томе владельца, затем вызывает отдельную транзакцию tx.applyGate.",
  "RunTickService.prepare": "Запускает checkout и после проверки манифеста на томе передаёт базовые SHA в транзакцию подготовки.",
  "RunTickService.settleFailure": "Передаёт ошибку на фиксацию и повторяет запись, пока БД временно недоступна.",
  "RunTickService.tick": "Проверяет назначение воркера и выбирает действие по текущему состоянию Run.",
  "RunCommandService.createRun": "Проверяет команду в памяти и синхронно вызывает RunPlacementTxService.createRun. Run сохраняется внутри этого вызова в том же HTTP-потоке. Результат возвращается контроллеру после COMMIT.",
  "RunCommandService.dispatchStartRun": "После COMMIT передаёт доставку wake в отдельный пул lab-wake-*.",
  "RunCommandService.receiveWake": "Сверяет назначение. Для STOPPING сигнализирует текущему тику или фиксирует отмену через tx.cancelAfterExit. Для работы в очереди передаёт следующий тик локальному исполнителю.",
  "RunCommandService.recover": "Через tx.recover ставит прерванный Run в очередь. После COMMIT ставит доставку wake владельцу в пул lab-wake-*.",
  "RunCommandService.retry": "Передаёт команду повтора в транзакцию и будит владельца после COMMIT.",
  "RunCommandService.retryPublish": "Через tx.retryPublish переводит Run в WAITING_PUBLISH. После COMMIT ставит доставку wake владельцу в пул lab-wake-*.",
  "RunCommandService.stop": "Фиксирует отмену или запрос остановки через tx.stop. После COMMIT ставит доставку wake в очередь, если у Run есть владелец.",
  "RunCommandService.wake": "В пуле lab-wake-* проверяет владельца и вызывает его локально или через внутренний HTTP. Перед межподовой отправкой пытается добавить маршрут в журнал.",
  "RunQueueSchedulerAdapter.admitProjectWaiters": "Запускает допуск ожидающих Run по таймеру в пуле lab-scan-*.",
  "RunQueueSchedulerAdapter.scan": "В пуле lab-scan-* запускает обход очереди и проверку назначений с просроченным heartbeat.",
  "RunQueueService.scan": "Проверяет STOPPING, отмечает просроченных воркеров в реестре и передаёт перенос их CREATED-запусков в transferCreated. Затем подбирает очередь текущего воркера.",
  "RunWorkerControllerAdapter.create": "Собирает CreateRunCommand и синхронно вызывает commands.createRun. Получает результат после COMMIT, ставит wake в очередь для назначенного владельца и возвращает HTTP 201.",
  "RunWorkerControllerAdapter.stop": "Обрабатывает POST /cancel. Синхронно вызывает commands.stop и возвращает состояние Run из транзакции.",
  "RunWorkerControllerAdapter.recover": "Обрабатывает POST /recover. В потоке HTTP-запроса вызывает commands.recover, который сохраняет постановку CRASHED в очередь.",
  "RunWorkerControllerAdapter.retry": "Обрабатывает POST /retry. В потоке HTTP-запроса вызывает commands.retry для повтора упавшей попытки.",
  "RunWorkerControllerAdapter.retryPublish": "Обрабатывает POST /publish/retry. В потоке HTTP-запроса вызывает commands.retryPublish для повторной публикации.",
  "RunWorkerControllerAdapter.file": "Передаёт чтение файла в ExecutionQueryPort, затем преобразует результат в публичный HTTP-ответ.",
  "RunWorkerControllerAdapter.read": "Принимает внутренний запрос с версией назначения и передаёт его сервису чтения владельца.",
  "RuntimeRestMapper.toRunFileContentResponse": "Формирует ответ с размером файла. Для текста включает содержимое и SHA-256, для двоичного файла ставит is_binary.",
  "RunQueryService.findRunFile": "Читает назначение в PostgreSQL и выбирает локальное или межподовое чтение файла на томе владельца.",
  "RunQueryService.receiveRead": "Сверяет назначение и читает файл с тома владельца. Запись в БД здесь — диагностическое событие OWNER_FILE_READ в lab_runtime.run_events.",
  "RoutingRunWorkerAdapter.read": "Передаёт запрос на чтение владельцу, если его адрес доступен.",
  "RunWorkspaceAdapter.prepare": "Готовит рабочие копии исходных веток, считывает фактические SHA и проверяет манифест.",
  "RunWorkspaceAdapter.read": "Проверяет относительный путь, открывает файл на томе владельца и вычисляет SHA-256.",
  "RunWorkspaceAdapter.writeInput": "Записывает принятый файл на томе владельца и сверяет хеш содержимого.",
  "TextValidator.requireNonBlankUtf8": "Проверяет, что текст заполнен и занимает не больше 64 КиБ в UTF-8.",
  "WorkerRegistryService.transferCreated": "При просроченном heartbeat проверяет назначение и выбирает нового владельца для CREATED.",
  "WorkerRepositoryAdapter.assignmentPool": "Читает статус, heartbeat, ёмкость и длину очереди каждого воркера. Сортирует по очереди и имени.",
  "WorkerRepositoryAdapter.lockAll": "Блокирует реестр воркеров, пока транзакция выбирает владельца и записывает назначение.",
  "WorkerPool.shortestQueue": "Берёт первого подходящего воркера из отсортированного пула. Пропускает тех, у кого есть основание для исключения.",
};
