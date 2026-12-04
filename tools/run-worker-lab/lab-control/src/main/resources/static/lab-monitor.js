import {lockDuration} from "./lab-records.js";
import {workerName} from "./lab-workers.js";

const byId = id => document.getElementById(id);
const clock = new Intl.DateTimeFormat("ru-RU", {hour: "2-digit", minute: "2-digit", second: "2-digit"});
const samples = new Map();

function time(value = Date.now()) {
  const date = new Date(value);
  return Number.isNaN(date.getTime()) ? "—" : clock.format(date);
}

function element(tag, text, className) {
  const item = document.createElement(tag);
  if (text !== undefined) item.textContent = text;
  if (className) item.className = className;
  return item;
}

export function renderNodes(processes, registry) {
  const healthy = processes.filter(process => process.alive &&
    registry.some(worker => worker.worker_id === process.workerId && worker.available));
  const connections = byId("clusterState");
  connections.textContent = processes.length ? `${healthy.length} из ${processes.length} готовы` : "Ожидаем JVM";
  connections.dataset.ready = healthy.length > 0 && healthy.length === processes.length;
  const alive = new Set(healthy.map(process => process.workerId));
  byId("poolUpdated").textContent = processes.length ? `Опрос в ${time()}` : "";
  byId("workers").replaceChildren(...processes.map(process => {
    const row = element("tr");
    row.dataset.worker = process.workerId;
    const worker = registry.find(candidate => candidate.worker_id === process.workerId);
    const ready = alive.has(process.workerId);
    const state = process.alive ? (ready ? "READY" : worker?.ready ? "Heartbeat просрочен" : "Стартует") : "Остановлен";
    const stateClass = ready ? "badge" : process.alive ? "badge pending" : "badge neutral";
    row.insertCell().textContent = workerName(process.workerId);
    row.insertCell().append(element("span", state, stateClass));
    const values = [worker ? `${Number(worker.heartbeat_age).toFixed(1)} с` : null,
      ready ? `${worker.executor_active} / ${worker.executor_threads} / ${worker.capacity}` : null,
      ready ? worker.executor_queued : null, worker?.queued, ready ? worker.executor_completed : null,
      process.alive ? process.pid : null];
    for (const value of values) row.insertCell().textContent = value ?? "—";
    return row;
  }));

  byId("poolMeters").replaceChildren(...processes.map(process => {
    const worker = registry.find(candidate => candidate.worker_id === process.workerId);
    const live = alive.has(process.workerId);
    const card = element("section", undefined, "surface");
    card.dataset.workerMeter = process.workerId;
    const title = element("div", undefined, "meter-head");
    const strength = live && worker.capacity ? Math.min(1, worker.executor_active / worker.capacity) : 0;
    const name = workerName(process.workerId);
    title.append(element("span", name, "meter-worker"),
      element("span", live ? `${worker.executor_active} из ${worker.capacity} занято` : "Ожидаем heartbeat", "meter-label"));
    card.append(title);
    if (!live) {
      samples.delete(process.workerId);
      return card;
    }

    const track = element("div", undefined, "meter-track");
    track.setAttribute("role", "meter");
    track.setAttribute("aria-label", `Загрузка ${name}`);
    track.setAttribute("aria-valuemin", "0");
    track.setAttribute("aria-valuemax", worker.capacity);
    track.setAttribute("aria-valuenow", worker.executor_active);
    const fill = element("span", undefined, "meter-fill");
    fill.style.width = `${strength * 100}%`;
    track.append(fill);

    const previous = samples.get(process.workerId);
    const history = previous?.incarnation === worker.incarnation_id ? previous.points : [];
    const points = [...history, {load: strength, at: worker.heartbeat_at, active: worker.executor_active}].slice(-24);
    samples.set(process.workerId, {incarnation: worker.incarnation_id, points});
    const chart = element("div", undefined, "pool-history");
    chart.setAttribute("aria-label", "Загрузка в последних 24 опросах");
    for (const point of [...Array(24 - points.length).fill(null), ...points]) {
      const col = element("span");
      if (point) {
        col.title = `${time(point.at)} / ${point.active} занято`;
        const height = element("i");
        height.style.height = `${Math.max(4, point.load * 100)}%`;
        col.append(height);
      }
      chart.append(col);
    }
    card.append(track, chart);
    return card;
  }));
}

export function renderAttempts(observation) {
  const attempts = observation.node_executions || [];
  byId("attempts").replaceChildren(...attempts.map(attempt => {
    const item = element("li");
    item.dataset.status = attempt.status;
    item.append(element("strong", attempt.node_id),
      element("small", `Попытка ${attempt.attempt_no} / ${attempt.status}`));
    return item;
  }));
}

function replaceFeed(id, items) {
  const feed = byId(id);
  const old = feed.scrollTop;
  const focused = feed.contains(document.activeElement) ? document.activeElement.dataset.key : null;
  feed.replaceChildren(...items);
  feed.scrollTop = old;
  if (focused) [...feed.querySelectorAll("button")].find(button => button.dataset.key === focused)?.focus({preventScroll: true});
}

function feedItem({key, title, detail, badge, tone, active, fresh, select}) {
  const row = element("li");
  const button = element("button");
  button.type = "button";
  button.dataset.key = key;
  button.dataset.new = fresh || false;
  button.setAttribute("aria-current", Boolean(active));
  button.append(element("strong", title, "feed-title"), element("span", badge, `badge ${tone || ""}`),
    element("small", detail));
  button.onclick = select;
  row.append(button);
  return row;
}

const stage = (title, detail) => {
  const row = element("li");
  row.append(element("strong", title), element("span", detail));
  return row;
};

export function requestView({request, selected, observation, openRun, notify}) {
  let focused;
  let refreshing = false;
  const filter = byId("traceFilter");

  function renderDetails(data) {
    const {request: entry, run, receipt} = data;
    const details = [stage("Панель", `${time(entry.startedAt)} / ${entry.method} ${entry.path}`)];
    const result = entry.result;
    if (entry.dispatchedAt) {
      const answer = !result ? "Ожидаем HTTP-ответ" : result.workerReplied ? `HTTP ${result.status}` : "Worker не ответил";
      details.push(stage(`Вход ${workerName(entry.ingressWorker)}`, `${time(entry.dispatchedAt)} / ${answer}`));
      if (result?.executedBy && result.executedBy !== entry.ingressWorker) {
        details.push(stage(`HTTP выполнил ${workerName(result.executedBy)}`, "Запрос доставлен на JVM владельца"));
      }
    } else if (result) {
      details.push(stage("Отправка недоступна", `Панель вернула HTTP ${result.status}`));
    }
    if (receipt) {
      details.push(stage("Квитанция Gate", `${receipt.state} / принял ${workerName(receipt.ingress_worker)} в ${time(receipt.accepted_at)}`));
      if (receipt.applied_at) {
        details.push(stage("Решение записано", `${workerName(receipt.applied_by) || "PostgreSQL"} / ${time(receipt.applied_at)}`));
      }
    }
    if (run) details.push(stage(`Владелец Run ${workerName(run.worker_id) || "—"}`, `${run.status} / назначение ${run.assignment_version}`));
    byId("requestTitle").textContent = `${entry.method} ${entry.path}`;
    byId("requestMeta").textContent = [entry.id, result ? `HTTP ${result.status} / ${result.durationMs} мс` : "Выполняется"].join(" / ");
    byId("requestStages").replaceChildren(...details);
    byId("requestRun").hidden = !run;
    byId("requestRun").onclick = run ? () => openRun(run.id) : null;
  }

  async function loadDetail(id) {
    const response = await request(`/lab/requests/${id}`);
    if (focused === id) renderDetails(response.data);
  }

  async function refresh() {
    if (refreshing) return;
    refreshing = true;
    try {
      const entries = (await request("/lab/requests")).data;
      const run = selected();
      const gateIds = new Set((observation()?.gate_instances || []).map(gate => gate.id));
      const visible = entries.filter(entry => {
        if (filter.value === "errors") return entry.result?.status >= 400;
        if (filter.value === "run") return Boolean(run) && (entry.runId === run || gateIds.has(entry.gateId));
        return true;
      });
      if (!visible.some(entry => entry.id === focused)) focused = visible[0]?.id;
      byId("requestEmpty").hidden = visible.length > 0;
      byId("requestEmpty").textContent = entries.length ? "По этому фильтру запросов нет." : "После команды здесь появится её трасса.";
      replaceFeed("requestFeed", visible.map(entry => feedItem({
        key: entry.id, title: `${entry.method} ${entry.path}`,
        detail: `${time(entry.startedAt)} / ${workerName(entry.ingressWorker)}`,
        badge: entry.result ? `${entry.result.status} / ${entry.result.durationMs} мс` : "Ожидаем",
        tone: entry.result ? (entry.result.status >= 400 ? "error" : "") : "pending",
        active: focused === entry.id, select: () => { focused = entry.id; refresh(); },
      })));
      if (focused) await loadDetail(focused);
      else {
        byId("requestTitle").textContent = "Выберите запрос";
        byId("requestMeta").textContent = "";
        byId("requestStages").replaceChildren();
        byId("requestRun").hidden = true;
      }
    } catch (error) {
      if (error.status !== 404) notify(error.message, {error: true});
    } finally { refreshing = false; }
  }

  filter.onchange = refresh;
  return {
    refresh,
    focus(id) {
      focused = id;
      filter.value = "all";
      refresh();
    },
  };
}

export function databaseView({request, selected, selectRun, notify}) {
  let focused;
  let refreshing = false;
  let lastScope;
  let highest;
  let freshSince;
  const scope = byId("dbScope");

  function changeItem(change) {
    const [table, operation] = change.event.split(".");
    return feedItem({
      key: String(change.seq), title: table,
      detail: `${time(change.at)} / ${workerName(change.worker_id)} / ${change.value || change.run_id.slice(0, 8)}`,
      badge: operation === "insert" ? "Вставка" : "Обновление",
      active: focused === change.seq, fresh: freshSince !== null && change.seq > freshSince,
      select: () => {
        focused = change.seq;
        selectRun(change.run_id, change.seq);
        refresh();
      },
    });
  }

  function transactionItems(changes) {
    const transactions = new Map();
    for (const change of changes) {
      const key = change.transaction_id ?? `seq-${change.seq}`;
      if (!transactions.has(key)) transactions.set(key, []);
      transactions.get(key).push(change);
    }
    return [...transactions.values()].map(group => {
      const items = group.map(changeItem);
      const {transaction_id: id, locks} = group[0];
      if (!id || (items.length === 1 && !locks.length)) return items[0];
      const frame = element("li", undefined, "db-transaction");
      frame.dataset.transaction = id;
      const heading = element("div", undefined, "db-transaction-heading");
      heading.append(element("span", `Транзакция ${id}`, "technical"));
      if (locks.length) {
        const longest = Math.max(...locks.map(lock => lock.held_ms));
        const badge = element("span", `Пессимистическая блокировка ${lockDuration(longest)}`, "db-lock-badge");
        badge.dataset.long = longest >= 1000;
        heading.append(badge);
      }
      const list = element("ol");
      list.append(...items);
      frame.append(heading, list);
      return frame;
    });
  }

  async function refresh() {
    if (refreshing) return;
    refreshing = true;
    const run = scope.value === "run" ? selected() : "";
    const token = scope.value + run;
    try {
      const changes = scope.value === "run" && !run ? [] :
        (await request("/lab/db/activity" + (run ? `?run=${encodeURIComponent(run)}` : ""))).data;
      if (token !== scope.value + (scope.value === "run" ? selected() : "")) return;
      const newest = changes[0]?.seq;
      if (token !== lastScope) {
        freshSince = null;
        highest = newest;
        lastScope = token;
      } else if (newest > (highest || 0)) {
        freshSince = highest || 0;
        highest = newest;
      }
      byId("dbUpdated").textContent = `${changes.length} записей / опрос в ${time()}`;
      byId("dbEmpty").hidden = changes.length > 0;
      byId("dbEmpty").textContent = scope.value === "run" && !run ? "Выберите Run на вкладке Run." : "В ленте пока нет записей.";
      replaceFeed("dbFeed", transactionItems(changes));
    } catch (error) { notify(error.message, {error: true}); }
    finally { refreshing = false; }
  }

  scope.onchange = refresh;
  return {refresh};
}
