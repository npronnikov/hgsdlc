import {workerName} from "./lab-workers.js";

const byId = id => document.getElementById(id);
const bytes = value => {
  if (!Number.isFinite(value)) return "—";
  const units = ["Б", "КиБ", "МиБ", "ГиБ", "ТиБ"];
  let unit = 0;
  while (value >= 1024 && unit < units.length - 1) { value /= 1024; unit++; }
  return `${value.toLocaleString("ru", {maximumFractionDigits: 1})} ${units[unit]}`;
};

export function workerStateView({request, ingress}) {
  let selected;
  let nodes = [];
  let pending = false;
  let generation = 0;
  let logOffset = -1;
  let logFile;

  function choose(id) {
    if (selected === id) return;
    selected = id;
    generation++;
    logOffset = -1;
    logFile = undefined;
    byId("workerLog").textContent = "";
    byId("workerIdentity").textContent = id || "";
    byId("workerSettings").textContent = "";
    byId("workerSampledAt").textContent = "";
    byId("workerCpuHistory").querySelector("path").setAttribute("d", "");
    byId("workerHistoryCount").textContent = "";
    byId("workerMetrics").textContent = "Загрузка показателей…";
    byId("workerProcesses").textContent = "Загрузка процессов…";
    for (const button of byId("workerTabs").children) {
      const active = button.dataset.workerId === id;
      button.setAttribute("aria-selected", active);
      button.tabIndex = active ? 0 : -1;
      if (active) byId("workerPanel").setAttribute("aria-labelledby", button.id);
    }
    refresh();
  }

  function update(registry) {
    nodes = registry;
    if (byId("workerTabs").children.length !== nodes.length) {
      byId("workerTabs").replaceChildren(...nodes.map((node, index) => {
        const button = document.createElement("button");
        button.type = "button";
        button.id = `worker-state-tab-${index}`;
        button.dataset.workerId = node.worker_id;
        button.dataset.testid = "worker-state-tab";
        button.setAttribute("role", "tab");
        button.setAttribute("aria-controls", "workerPanel");
        button.textContent = workerName(node.worker_id);
        button.addEventListener("click", () => choose(node.worker_id));
        button.addEventListener("keydown", event => {
          if (!["ArrowLeft", "ArrowRight"].includes(event.key)) return;
          event.preventDefault();
          const next = (index + (event.key === "ArrowRight" ? 1 : nodes.length - 1)) % nodes.length;
          choose(nodes[next].worker_id);
          byId("workerTabs").children[next].focus();
        });
        return button;
      }));
    }
    if (!selected || !nodes.some(node => node.worker_id === selected)) choose(nodes[0]?.worker_id);
    for (const button of byId("workerTabs").children) {
      const node = nodes.find(node => node.worker_id === button.dataset.workerId);
      button.dataset.available = String(Boolean(node?.ready));
      button.setAttribute("aria-selected", button.dataset.workerId === selected);
    }
  }

  async function read(path) {
    const url = new URL(path, location.origin);
    url.searchParams.set("worker_id", selected);
    return request("/lab/request", "POST", {worker: ingress(), method: "GET",
      path: url.pathname, query: Object.fromEntries(url.searchParams)});
  }

  function metricCards(data) {
    byId("workerMetrics").replaceChildren();
    const metrics = [["CPU", data.cpu_percent == null ? "Нет данных" : `${data.cpu_percent.toFixed(1)} %`],
      ["RAM", `${bytes(data.mem_used_bytes)} / ${bytes(data.mem_total_bytes)}`],
      ["Свободно на PVC", `${bytes(data.disk_free_bytes)} / ${bytes(data.disk_total_bytes)}`]];
    for (const [label, value] of metrics) {
      const card = document.createElement("div");
      card.className = "worker-metric surface";
      const title = document.createElement("span"); title.className = "muted"; title.textContent = label;
      const reading = document.createElement("strong"); reading.textContent = value;
      card.append(title, reading);
      byId("workerMetrics").append(card);
    }
    const state = data.settings;
    byId("workerSettings").textContent = `Настройки: ${state.applied_revision} / ${state.settings_revision}`
      + (state.applying ? " · применяются" : state.apply_error ? ` · ошибка ${state.apply_error}` : " · применены")
      + (data.catalog_owner ? " · владелец каталога" : "");
    byId("workerIdentity").textContent = `${data.worker_id} · ${data.workspace_root}`;
    byId("workerSampledAt").textContent = "Замер " + new Date(data.sampled_at).toLocaleTimeString("ru");
  }

  function history(data) {
    const samples = data.samples || [];
    const svg = byId("workerCpuHistory");
    const segments = [];
    let previous;
    const count = samples.length;
    samples.forEach((sample, index) => {
      if (sample.cpu_percent == null) { previous = undefined; return; }
      const x = count <= 1 ? 0 : index * 600 / (count - 1);
      const y = 90 - Math.min(100, Math.max(0, sample.cpu_percent)) * .8;
      segments.push(`${previous === sample.incarnation_id ? "L" : "M"}${x.toFixed(1)},${y.toFixed(1)}`);
      previous = sample.incarnation_id;
    });
    svg.querySelector("path").setAttribute("d", segments.join(" "));
    byId("workerHistoryCount").textContent = count ? `${count} замеров за 15 минут` : "История появится после первых замеров";
  }

  function processes(data) {
    const host = byId("workerProcesses");
    host.replaceChildren();
    const body = document.createElement("pre");
    body.className = "worker-process-data";
    body.textContent = JSON.stringify(data, null, 2);
    host.append(body);
  }

  async function refresh() {
    if (pending || !selected || byId("worker-state").hidden) return;
    const current = generation;
    const node = nodes.find(node => node.worker_id === selected);
    byId("workerStateStatus").textContent = node?.ready ? "Подключение к выбранному воркеру" : "Воркер недоступен";
    if (!node?.ready) return;
    pending = true;
    const now = new Date();
    const paths = ["/api/runtime/server-state/live", "/api/runtime/server-state/metrics?from="
      + encodeURIComponent(new Date(now.getTime() - 15 * 60 * 1000).toISOString()) + "&to=" + encodeURIComponent(now.toISOString()),
      "/api/runtime/acp/processes", "/api/runtime/server-state/log?offset=" + logOffset
      + (logFile ? "&file_id=" + encodeURIComponent(logFile) : "")];
    try {
      const results = await Promise.allSettled(paths.map(read));
      if (current !== generation) return;
      const [live, samples, running, log] = results;
      if (live.status === "fulfilled") {
        metricCards(live.value.data);
        byId("workerStateStatus").textContent = `Данные ${workerName(live.value.data.worker_id)}`;
      } else byId("workerStateStatus").textContent = `Данные недоступны: ${live.reason.message}`;
      if (samples.status === "fulfilled") history(samples.value.data);
      if (running.status === "fulfilled") processes(running.value.data);
      else byId("workerProcesses").textContent = running.reason.message;
      if (log.status === "fulfilled") {
        const data = log.value.data;
        if (["DISABLED", "MISSING"].includes(data.status)) byId("workerLog").textContent = data.status === "DISABLED"
          ? "Файловый журнал отключён" : "Файл журнала недоступен";
        else {
          const previous = data.status === "RESET" ? "" : byId("workerLog").textContent;
          byId("workerLog").textContent = (previous + data.content).slice(-180000);
          logOffset = data.next_offset;
          logFile = data.file_id;
        }
      } else byId("workerLog").textContent = `Журнал недоступен: ${log.reason.message}`;
    } finally { pending = false; }
  }
  return {update, refresh};
}
