import {readPending, writePending} from "./lab-operation-pending.js";
import {createEditor} from "./lab-editor.js";
import {databaseView, renderAttempts, renderNodes, requestView} from "./lab-monitor.js";
import {renderRecords, renderSnapshot, tableLabel} from "./lab-records.js";
import {workerName} from "./lab-workers.js";
import {workspaceView} from "./lab-workspace.js";
import {workerStateView} from "./lab-worker-state.js";

const byId = id => document.getElementById(id);
const buttons = {ai_clarification: "Ответить", human_input: "Передать файл", human_approval: "Одобрить"};
const retries = {CRASHED: ["recover", "Восстановить Run"], FAILED: ["retry", "Повторить ноду"],
  PUBLISH_FAILED: ["publish/retry", "Повторить публикацию"]};
const points = {
  WAKE: "Пропустить адресное пробуждение и проверить, что таймер владельца подберёт Run.",
  HEARTBEAT: "Приостановить heartbeat: назначенные Run ждут этого worker, а новые получают другого доступного владельца.",
  BEFORE_WORKSPACE: "Остановиться до создания папки Run: проверить вложения в БД и их восстановление после рестарта владельца.",
  BEFORE_READY: "Задержать запись готовности workspace. Здесь можно остановить Run или проверить ожидание своего воркера.",
  AFTER_ACP_SPAWN: "Остановиться после системного запуска агента, до регистрации PID и initialize.",
  BEFORE_ATTEMPT: "Остановиться перед записью попытки и ACP-сессии.",
  BEFORE_PROMPT: "Остановиться после записи попытки и до отправки ACP prompt.",
  AFTER_PROMPT: "Остановиться после ответа модели и до продолжения ноды.",
  AFTER_INPUT_WRITE: "Остановиться после записи файла Gate и до подтверждения применения.",
  AFTER_PUSH: "Остановиться после Git push и до подтверждения опубликованного ref.",
  AFTER_EXTERNAL_TRIGGER: "Остановиться после ответа Jenkins на запуск сборки и до записи готовности внешнего Gate.",
  BEFORE_EXTERNAL_CALLBACK: "Остановиться у владельца после приёма callback и до применения результата.",
};
const keys = new Map(await readPending());
async function saveKeys() {
  await writePending([...keys]);
  byId("noticeRetry").hidden = keys.size === 0;
}
const drafts = new Map();
const presets = {
  command: {file: "/command-flow.yaml", feature: "Проверить публикацию результата"},
  qwen: {file: "/fixture-flow.yaml", feature: "Проверить поведение при пустой строке"},
  jenkins: {file: "/external-gate-flow.yaml", feature: "Проверить callback Jenkins через другой worker"},
};
const presetCache = new Map();
const tabs = [...document.querySelectorAll("[role=tab]")];
const presetButtons = [...document.querySelectorAll("[data-preset]")];
let busy = false;
let refreshing = false;
let currentGate;
let externalGate;
let review;
let lastObservation;
let currentRun;
let currentEvent;
let currentTrace;
let tab = "launch";
let yamlDraft = "";
let yamlEditor;
let yamlLoading;
let yamlRevision = 0;
let savedYaml = "";
let revision = 0;
const selected = () => byId("selected").value;
const gateWorker = () => byId("gateIngress").value || byId("ingress").value;
const workspace = workspaceView(ingress);
const traceView = requestView({request, selected, observation: () => lastObservation, notify, openRun(id) {
  selectRun(id);
  setTab("journal");
}});
const dbView = databaseView({request, selected, selectRun, notify});
const workerState = workerStateView({request, ingress: () => byId("ingress").value});

for (const point of Object.keys(points)) byId("point").add(new Option(point, point));

async function request(path, method = "GET", body) {
  const response = await fetch(path, {method, ...(body === undefined ? {} : {
    headers: {"Content-Type": "application/json"}, body: JSON.stringify(body),
  })});
  const raw = await response.text();
  let payload;
  try { payload = raw ? JSON.parse(raw) : null; }
  catch { payload = raw; }
  const traceId = response.headers.get("X-Lab-Request-Id");
  if (!response.ok) throw Object.assign(new Error(payload?.error?.message || payload?.error || `HTTP ${response.status}`),
    {status: response.status, traceId});
  return {data: payload?.data ?? payload, worker: response.headers.get("X-Lab-Ingress"),
    executor: response.headers.get("X-Lab-Executed-By"), traceId};
}

async function ingress(path, method = "GET", body, {worker = byId("ingress").value, file, keyField, trace = false, withReply = false} = {}) {
  const input = {worker, method, path, body, file, trace};
  const fingerprint = JSON.stringify({method, path, body});
  if (keyField) {
    const key = keys.get(fingerprint)?.key || crypto.randomUUID();
    if (keyField === "client_request_id") input.body = {...body, client_request_id: key};
    else input.key = key;
    keys.set(fingerprint, {key, input: structuredClone(input), createdAt: keys.get(fingerprint)?.createdAt || Date.now()});
    await saveKeys();
  }
  try {
    const reply = await request("/lab/request", "POST", input);
    if (keys.delete(fingerprint)) await saveKeys();
    if (method !== "GET") notify(`Команду принял ${workerName(reply.worker)}`, {trace: reply.traceId});
    else if (trace) notify(`Ответил ${workerName(reply.executor || reply.worker)}`, {trace: reply.traceId});
    return withReply ? reply : reply.data;
  } catch (error) {
    if ([400, 403, 404, 410, 422].includes(error.status)) keys.delete(fingerprint);
    await saveKeys();
    throw error;
  }
}

function notify(message, {error = false, trace = null} = {}) {
  currentTrace = trace;
  byId("notice").textContent = message;
  byId("noticeLine").hidden = !message && keys.size === 0;
  byId("noticeLine").dataset.error = error;
  byId("noticeTrace").hidden = !trace;
}

function setTab(name, {sync = true} = {}) {
  const next = tabs.find(button => button.dataset.tab === name)?.dataset.tab || "launch";
  tab = next;
  for (const button of tabs) {
    const active = button.dataset.tab === next;
    button.setAttribute("aria-selected", active);
    button.tabIndex = active ? 0 : -1;
    byId(button.getAttribute("aria-controls")).hidden = !active;
  }
  if (sync && location.hash !== "#" + next) history.pushState(null, "", "#" + next);
  refreshTab();
  refresh();
}

function refreshTab() {
  if (tab === "requests") traceView.refresh();
  if (tab === "journal") dbView.refresh();
}

function updateLaunch() {
  const ready = Boolean(yamlDraft.trim() && byId("ingress").value);
  byId("loadYaml").disabled = busy || !ready;
  byId("create").disabled = busy || !ready || !byId("project").value;
}

function updateYaml(text, preset) {
  if (text !== null) {
    yamlDraft = text;
    if (yamlEditor && yamlEditor.getValue() !== text) {
      yamlEditor.setValue(text);
      yamlDraft = yamlEditor.getValue();
    }
  }
  savedYaml = "";
  byId("flow").value = "";
  for (const button of presetButtons) button.setAttribute("aria-pressed", button.dataset.preset === preset);
  updateLaunch();
}

function loadYamlEditor() {
  if (!byId("yamlBox").open || yamlLoading) return;
  byId("yamlStatus").textContent = "Загружаем редактор…";
  yamlLoading = createEditor(byId("yaml"), "Редактор YAML", {language: "yaml", value: yamlDraft},
    () => byId("loadYaml").click()).then(({editor}) => {
    yamlEditor = editor;
    if (editor.getValue() !== yamlDraft) editor.setValue(yamlDraft);
    editor.onDidChangeModelContent(() => {
      const value = editor.getValue();
      if (value === yamlDraft) return;
      yamlDraft = value;
      yamlRevision++;
      updateYaml(null);
    });
    byId("yamlStatus").textContent = "";
  }).catch(error => {
    byId("yamlStatus").textContent = error.message;
  });
}

async function choosePreset(preset) {
  const choice = ++yamlRevision;
  const source = presets[preset];
  if (byId("feature").value === "" || Object.values(presets).some(value => value.feature === byId("feature").value)) {
    byId("feature").value = source.feature;
  }
  updateYaml("", preset);
  try {
    if (!presetCache.has(preset)) presetCache.set(preset, await request(source.file));
    if (choice === yamlRevision) updateYaml(presetCache.get(preset).data, preset);
  } catch (error) {
    if (choice === yamlRevision) notify(error.message, {error: true});
  }
}

function options(id, choices, placeholder) {
  const select = byId(id);
  const old = select.value;
  const items = placeholder ? [["", placeholder], ...choices] : choices;
  if (items.length === select.options.length &&
      items.every(([value, name], i) => select.options[i].value === String(value) && select.options[i].text === name)) return;
  select.replaceChildren(...items.map(([value, name]) => new Option(name, value)));
  if ([...select.options].some(option => option.value === old)) select.value = old;
}

function displayGate(gate) {
  const changed = currentGate?.gate_id !== gate?.gate_id;
  currentGate = gate;
  byId("gateBox").hidden = !gate;
  byId("gateIdle").hidden = Boolean(gate);
  if (!gate) return;
  if (changed) {
    byId("draft").value = drafts.get(gate.gate_id) || "";
    byId("inputFile").value = "";
    byId("comments").textContent = "";
    byId("votes").textContent = "";
  }
  const approval = gate.gate_kind === "human_approval";
  const waitingReview = gate.status === "review_in_progress";
  byId("prompt").textContent = gate.payload?.question || gate.payload?.user_instructions || gate.node_id;
  byId("version").textContent = [`Gate ${gate.gate_id}`, `версия ${gate.resource_version}`, gate.status,
    approval ? `обсуждение ${gate.discussion_version}` : ""].filter(Boolean).join(" / ");
  byId("answer").textContent = buttons[gate.gate_kind] || "";
  byId("answer").hidden = waitingReview || !buttons[gate.gate_kind];
  byId("rework").hidden = !approval || waitingReview;
  byId("startReview").hidden = !approval || gate.status !== "awaiting_assignee_decision" || !gate.payload?.reviewers?.length;
  byId("initialReviewChoice").hidden = byId("startReview").hidden;
  byId("comment").parentElement.hidden = !approval;
  byId("inputUpload").hidden = gate.gate_kind !== "human_input";
  byId("draftLabel").textContent = gate.gate_kind === "human_input" ? "Содержимое файла" :
    gate.gate_kind === "ai_clarification" ? "Ответ" : "Комментарий или инструкция для Rework";
  byId("reviewBox").hidden = !waitingReview;
}

function displayExternalGate(execution) {
  externalGate = execution;
  byId("jenkinsBox").hidden = !execution;
  byId("jenkinsBox").dataset.executionId = execution?.id ?? "";
  if (!execution) return;
  byId("gateIdle").hidden = true;
  const ingress = execution.callback_received_by ? `Callback принял ${workerName(execution.callback_received_by)}` : "";
  byId("jenkinsState").textContent = [execution.node_id, execution.status, ingress].filter(Boolean).join(" / ");
  const available = ["DISPATCHING", "WAITING", "DELIVERY_UNKNOWN", "RESOLVING"].includes(execution.status);
  for (const result of ["FAILURE", "SUCCESS"]) byId("jenkins" + result).disabled = !available;
}

async function loadGate(runId, currentRevision, trace = false) {
  const worker = gateWorker();
  const gate = await ingress(`/api/runs/${runId}/gates/current`, "GET", undefined, {worker, trace});
  if (currentRevision !== revision || runId !== selected()) return;
  const previous = currentGate;
  displayGate(gate);
  if (!gate || gate.gate_kind !== "human_approval" ||
      previous?.gate_id === gate.gate_id && previous?.status === gate.status &&
      previous?.discussion_version === gate.discussion_version) return;
  const path = `/api/runtime/gates/${gate.gate_id}`;
  const comments = await ingress(path + "/review-comments", "GET", undefined, {worker});
  if (currentGate?.gate_id !== gate.gate_id) return;
  byId("comments").textContent = comments.map(comment => `${comment.author_username ?? ""} ${comment.body}`).join("\n");
  review = gate.status === "review_in_progress" ? await ingress(path + "/review", "GET", undefined, {worker}) : null;
  byId("votes").textContent = review ? JSON.stringify(review, null, 2) : "";
}

async function refreshBarrier() {
  const worker = byId("target").value;
  const selectedPoint = byId("point").value;
  byId("barrierPointHelp").textContent = points[selectedPoint];
  if (!worker) return;
  try {
    const point = await ingress(`/api/lab/internal/barriers/${selectedPoint}`, "GET", undefined, {worker});
    if (worker !== byId("target").value || selectedPoint !== byId("point").value) return;
    const text = {OFF: "Снят", ARMED: "Поставлен, ждёт границы", REACHED: "Граница достигнута"};
    byId("barrierStatus").textContent = [text[point.status],
      point.run_id ? `${selectedPoint === "HEARTBEAT" ? "JVM" : "Run"} ${point.run_id}` : ""].filter(Boolean).join(" / ");
    byId("arm").disabled = point.status !== "OFF";
    byId("release").disabled = point.status === "OFF";
  } catch (error) {
    if (worker !== byId("target").value || selectedPoint !== byId("point").value) return;
    byId("barrierStatus").textContent = error.status === 404
      ? "Барьеры выключены. Включение при запуске — LAB_WORKER_TEST_CONTROLS=true." : error.message;
    byId("arm").disabled = true;
    byId("release").disabled = true;
  }
}

async function refresh() {
  if (refreshing || busy) return;
  refreshing = true;
  const currentRevision = revision;
  try {
    const [nodes, projects, listed] = await Promise.all([
      request("/lab/nodes"), request("/lab/projects"), request("/lab/trace/runs"),
    ]);
    if (currentRevision !== revision) return;
    const {processes, registry} = nodes.data;
    const names = processes.map(({workerId}) => [workerId, workerName(workerId)]);
    for (const id of ["ingress", "gateIngress", "fileIngress", "target"]) options(id, names);
    options("project", projects.data.map(project => [project.id, project.name]));
    const runs = listed.data.map(run => [run.id, `${run.status} ${run.current_node_id} / ${run.id}`]);
    if (selected() && !runs.some(([id]) => id === selected())) runs.push([selected(), selected()]);
    options("selected", runs, "Выберите Run");
    updateLaunch();
    renderNodes(processes, registry);
    workerState.update(registry);
    if (tab === "worker-state") workerState.refresh();
    if (tab === "pool") await refreshBarrier();
    const runId = selected();
    if (!runId) return;
    const [observed, trace] = await Promise.all([
      request(`/lab/runs/${runId}/observations`),
      tab === "journal" ? request(`/lab/runs/${runId}/trace`) : null,
    ]);
    if (currentRevision !== revision || runId !== selected()) return;
    lastObservation = observed.data;
    showTable();
    if (trace) {
      options("events", trace.data.slice().reverse().map(event => [event.seq,
        [event.seq, workerName(event.worker_id), event.event, event.gate_id, event.acp_session_id].filter(Boolean).join(" / ")]),
      "Выберите запись");
      if (currentEvent) byId("events").value = currentEvent;
    }
    const run = observed.data.runs[0];
    if (!run) {
      selectRun("");
      return;
    }
    byId("runEmpty").hidden = true;
    byId("runDetails").hidden = false;
    currentRun = runId;
    const owner = workerName(run.worker_id) || "—";
    byId("gateOwner").textContent = `Владелец ${owner} / назначение ${run.assignment_version}`;
    workspace.update(run, tab === "run");
    renderAttempts(observed.data);
    byId("runState").textContent = [run.status, run.current_node_id, `владелец ${owner}`,
      `назначение ${run.assignment_version}`, run.error_code, run.error_message].filter(Boolean).join(" / ");
    byId("runState").dataset.tone = retries[run.status] ? "error" : "working";
    const retry = retries[run.status];
    byId("retry").hidden = !retry;
    if (retry) {
      byId("retry").dataset.command = retry[0];
      byId("retry").textContent = retry[1];
    }
    byId("cancel").disabled = ["STOPPING", "COMPLETED", "FAILED", "CANCELLED"].includes(run.status);
    byId("gateIdle").textContent = ["COMPLETED", "FAILED", "CANCELLED"].includes(run.status)
      ? "Run завершён." : "Действий оператора пока нет.";
    if (run.status === "WAITING_GATE") await loadGate(runId, currentRevision);
    else displayGate(null);
    displayExternalGate(run.status === "WAITING_EXTERNAL_GATE"
      ? observed.data.external_gate_execution.findLast(execution => execution.node_id === run.current_node_id)
      : null);
  } catch (error) {
    byId("runState").textContent = error.message;
    if (tab === "launch" && !byId("project").value) notify(error.message, {error: true});
  } finally { refreshing = false; }
}

function showTable() {
  if (!lastObservation) return;
  if (byId("table").options.length === 0) options("table", Object.keys(lastObservation).map(name => [name, tableLabel(name)]));
  const name = byId("table").value;
  const rows = lastObservation[name] || [];
  renderRecords(name, rows);
  byId("dbSelection").textContent = `${rows.length} строк / Run ${selected()}`;
}

function bind(id, action) {
  byId(id).onclick = async () => {
    if (busy) return;
    busy = true;
    revision++;
    notify("");
    updateLaunch();
    try { await action(); }
    catch (error) { notify(error.message, {error: true, trace: error.traceId}); }
    finally { busy = false; updateLaunch(); refresh(); refreshTab(); }
  };
}

async function saveFlow() {
  const yaml = yamlDraft;
  const choice = yamlRevision;
  if (savedYaml === yaml && byId("flow").value) return byId("flow").value;
  const id = /^id: +["']?([a-zA-Z0-9_-]+)["']?\s*$/m.exec(yaml)?.[1];
  if (!id) throw new Error("Укажите id Flow в YAML");
  const path = "/api/flows/" + encodeURIComponent(id);
  const current = await ingress(path).catch(error => {
    if (error.status !== 404) throw error;
    return null;
  });
  const result = await ingress(path + "/save", "POST", {flow_id: id, flow_yaml: yaml, scope: "team", coding_agent: "qwen",
    platform_code: "BACK", lifecycle_status: "active", publish: true, release: false,
    resource_version: current?.status === "draft" ? current.resource_version : 0}, {keyField: "header"});
  if (choice !== yamlRevision) throw new Error("Сценарий изменился во время сохранения. Запустите его ещё раз.");
  savedYaml = yaml;
  byId("flow").value = result.canonical_name;
  return result.canonical_name;
}

bind("loadYaml", saveFlow);

bind("create", async () => {
  const files = [...byId("launchFiles").files];
  if (files.length > 10) throw new Error("Можно приложить до 10 файлов.");
  if (files.some(file => file.size > 5 * 1024 * 1024)) throw new Error("Размер одного вложения — до 5 МБ.");
  if (files.reduce((total, file) => total + file.size, 0) > 10 * 1024 * 1024) throw new Error("Общий размер вложений — до 10 МБ.");
  const userFiles = await Promise.all(files.map(async file => ({name: file.name,
    content_base64: base64(new Uint8Array(await file.arrayBuffer()))})));
  const flow = await saveFlow();
  const projectId = byId("project").value;
  let externalGateBindings;
  if (flow.startsWith("run-worker-lab-jenkins@")) {
    const adapter = await request("/lab/jenkins/adapter", "POST", {worker: byId("ingress").value, projectId});
    externalGateBindings = {jenkins: adapter.data.adapter_id};
  }
  const run = await ingress(`/api/projects/${projectId}/runs`, "POST", {
    flow_canonical_name: flow, feature_request: byId("feature").value,
    ai_session_mode: byId("session").value, publish_mode: byId("publish").value,
    debug_mode: false, repository_aliases: ["app", "lib"], flow_repository_alias: "app",
    external_gate_bindings: externalGateBindings,
    user_files: userFiles,
  }, {keyField: "header"});
  selectRun(run.run_id);
  setTab("run");
});

for (const action of ["cancel", "wake"]) bind(action, () => selected() && ingress(`/api/runs/${selected()}/${action}`, "POST"));

for (const result of ["FAILURE", "SUCCESS"]) bind("jenkins" + result, async () => {
  if (!externalGate || externalGate.run_id !== selected()) return;
  const worker = gateWorker();
  const reply = await request("/lab/jenkins/callback", "POST", {worker, executionId: externalGate.id, result});
  notify(`Callback ${result} принял ${workerName(worker)}`, {trace: reply.traceId});
});

bind("retry", async () => {
  const runId = selected();
  if (!runId || lastObservation?.runs[0]?.id !== runId) return;
  const action = byId("retry").dataset.command;
  await ingress(`/api/runs/${runId}/${action}`, "POST");
});

async function decide(action, fields) {
  if (!currentGate) return;
  const gate = currentGate;
  try {
    await ingress(`/api/gates/${gate.gate_id}/${action}`, "POST",
      {expected_gate_version: gate.resource_version, ...fields}, {worker: gateWorker(), keyField: "header"});
  } catch (error) {
    if (action === "request-rework" && error.status === 409) {
      drafts.delete(gate.gate_id);
      if (currentGate?.gate_id === gate.gate_id) byId("draft").value = "";
      error.message = "Данные обновились. Обновите страницу.";
    }
    throw error;
  }
  drafts.delete(gate.gate_id);
  displayGate(null);
}

function base64(bytes) {
  let binary = "";
  for (let offset = 0; offset < bytes.length; offset += 8192) {
    binary += String.fromCharCode(...bytes.subarray(offset, offset + 8192));
  }
  return btoa(binary);
}

bind("answer", async () => {
  const text = byId("draft").value;
  if (currentGate?.gate_kind === "ai_clarification") return decide("answer", {text});
  if (currentGate?.gate_kind === "human_approval") return decide("approve", {comment: text});
  const artifact = currentGate?.payload?.human_input_artifacts?.[0];
  if (!artifact) throw new Error("В Gate нет входного артефакта");
  const file = byId("inputFile").files[0];
  const bytes = file ? new Uint8Array(await file.arrayBuffer()) : new TextEncoder().encode(text);
  return decide("submit-input", {artifacts: [{artifact_key: artifact.artifact_key, path: artifact.path,
    scope: artifact.scope, content_base64: base64(bytes)}]});
});

function rework() {
  const shared = lastObservation?.runs[0]?.ai_session_mode?.toLowerCase() === "shared_run_session";
  return {instruction: byId("draft").value, keep_changes: true, session_policy: shared ? "resume_previous_session" : "new_session"};
}
bind("rework", () => decide("request-rework", {...rework(), expected_discussion_version: currentGate?.discussion_version}));
bind("refreshGate", () => selected() && loadGate(selected(), revision, true));
bind("startReview", async () => {
  const initial_verdict = byId("initialReviewVerdict").value;
  await ingress(`/api/runtime/gates/${currentGate.gate_id}/start-review`, "POST", {
    expected_gate_version: currentGate.resource_version, initial_verdict,
    ...(initial_verdict === "REWORK" ? {rework: rework()} : {comment: byId("draft").value}),
  }, {worker: gateWorker(), keyField: "client_request_id"});
  displayGate(null);
});
bind("vote", async () => {
  if (!review) return;
  await ingress(`/api/runtime/gates/${currentGate.gate_id}/review-decision`, "POST", {
    expected_cycle_version: review.cycle.version, reviewer_role: byId("reviewRole").value,
    verdict: byId("reviewDecision").value, comment: byId("draft").value,
  }, {worker: gateWorker(), keyField: "client_request_id"});
  displayGate(null);
});
bind("comment", async () => {
  await ingress(`/api/runtime/gates/${currentGate.gate_id}/review-comments`, "POST",
    {body: byId("commentText").value}, {worker: gateWorker(), keyField: "client_request_id"});
  byId("commentText").value = "";
  displayGate(null);
});
for (const action of ["start", "stop", "restart"]) bind(action, () => request("/lab/nodes/" + action, "POST",
  {worker: byId("target").value, crash: false}));
for (const [action, method] of [["arm", "POST"], ["release", "DELETE"]]) bind(action,
  () => ingress(`/api/lab/internal/barriers/${byId("point").value}`, method, undefined, {worker: byId("target").value}));
bind("resetLab", async () => {
  if (!window.confirm("Удалить все Run, их каталоги на всех воркерах, данные в PostgreSQL и журнал запросов? Активные Run будут остановлены.")) return;
  const button = byId("resetLab");
  button.disabled = true;
  notify("Останавливаем Run, удаляем данные и ждём очистки каталогов на всех воркерах…");
  try {
    const {data} = await request("/lab/reset", "POST", {});
    keys.clear();
    await saveKeys();
    drafts.clear();
    options("selected", [], "Выберите Run");
    selectRun("");
    byId("traceFilter").value = "all";
    byId("dbScope").value = "all";
    notify(`Очистка завершена. Удалено Run — ${data.deleted_runs}.`);
  } finally {
    button.disabled = false;
  }
});

byId("draft").oninput = () => currentGate && drafts.set(currentGate.gate_id, byId("draft").value);
byId("yamlFile").onchange = async () => {
  const file = byId("yamlFile").files[0];
  if (!file) return;
  const choice = ++yamlRevision;
  const yaml = await file.text();
  if (choice === yamlRevision) updateYaml(yaml);
};
byId("yamlBox").ontoggle = loadYamlEditor;
byId("table").onchange = showTable;
byId("events").onchange = () => showSnapshot(selected(), byId("events").value);

async function showSnapshot(id, seq) {
  currentEvent = String(seq || "");
  const observed = currentEvent;
  try {
    const result = observed ? (await request(`/lab/runs/${id}/trace/${observed}`)).data : {};
    if (selected() !== id || currentEvent !== observed) return;
    byId("condition").textContent = result.condition ?? "";
    renderSnapshot(observed ? result : null);
  } catch (error) {
    if (selected() === id && currentEvent === observed) notify(error.message, {error: true});
  }
}

function selectRun(id, seq) {
  const select = byId("selected");
  if (id && ![...select.options].some(option => option.value === id)) select.add(new Option(id, id));
  select.value = id;
  const url = new URL(location.href);
  if (id) url.searchParams.set("run", id);
  else url.searchParams.delete("run");
  history.replaceState(null, "", url);
  if (id !== currentRun) {
    revision++;
    currentEvent = null;
    lastObservation = null;
    displayGate(null);
    displayExternalGate(null);
    byId("runEmpty").hidden = Boolean(id);
    byId("runDetails").hidden = !id;
    options("events", [], "Выберите запись");
    for (const field of ["condition", "dbSelection", "runState", "gateOwner"]) {
      byId(field).textContent = "";
    }
    renderRecords("", []);
    renderSnapshot(null);
    workspace.update(null, false);
    renderAttempts({});
    currentRun = null;
  }
  if (seq) {
    byId("events").value = String(seq);
    showSnapshot(id, seq);
  }
  refresh();
}

byId("selected").onchange = () => { selectRun(selected()); refreshTab(); };
for (const id of ["ingress", "gateIngress", "fileIngress", "target", "point", "project"]) byId(id).onchange = () => {
  revision++;
  if (id === "ingress") {
    const worker = byId("ingress").value;
    byId("gateIngress").value = worker;
    byId("fileIngress").value = worker;
  }
  updateLaunch();
  refresh();
};

byId("noticeRetry").onclick = async () => {
  const pending = [...keys.entries()].at(-1);
  if (!pending) return;
  const [fingerprint, saved] = pending;
  try {
    const reply = await request("/lab/request", "POST", {...saved.input, worker: byId("ingress").value});
    if (keys.delete(fingerprint)) await saveKeys();
    await refresh();
    if (reply.data?.run_id) selectRun(reply.data.run_id);
    setTab("run");
    notify("Получен ответ на исходную команду", {trace: reply.traceId});
  } catch (error) {
    notify(error.message, {error: true, trace: error.traceId});
  }
};
if (keys.size) {
  byId("noticeRetry").hidden = false;
  notify("Сохранён запрос без подтверждённого ответа. Можно повторить его с прежним ключом.");
}
byId("noticeTrace").onclick = () => {
  if (currentTrace) traceView.focus(currentTrace);
  setTab("requests");
};
for (const button of presetButtons) button.onclick = () => choosePreset(button.dataset.preset);
for (const button of document.querySelectorAll("[data-go]")) button.onclick = () => setTab(button.dataset.go);

function fromLocation() {
  const run = new URLSearchParams(location.search).get("run");
  setTab(location.hash.slice(1) || (run ? "run" : "launch"), {sync: false});
}

for (const [index, button] of tabs.entries()) {
  button.onclick = () => setTab(button.dataset.tab);
  button.onkeydown = event => {
    const next = {ArrowLeft: (index + tabs.length - 1) % tabs.length, ArrowRight: (index + 1) % tabs.length,
      Home: 0, End: tabs.length - 1}[event.key];
    if (next === undefined) return;
    event.preventDefault();
    setTab(tabs[next].dataset.tab);
    tabs[next].focus();
  };
}
window.addEventListener("popstate", fromLocation);
window.addEventListener("hashchange", fromLocation);

const linked = new URLSearchParams(location.search).get("run");
if (/^[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}$/.test(linked || "")) selectRun(linked);
fromLocation();
choosePreset("command");
renderRecords("", []);
renderSnapshot(null);
setInterval(() => { refresh(); refreshTab(); }, 1400);
