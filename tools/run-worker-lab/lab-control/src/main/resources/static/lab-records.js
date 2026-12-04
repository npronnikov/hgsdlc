import {workerName} from "./lab-workers.js";

const details = document.getElementById("details");
const diff = document.getElementById("rowDiff");
const showUnchanged = document.getElementById("showUnchanged");
const diffFilter = document.getElementById("diffFilter");
const firstColumns = ["id", "run_id", "worker_id", "status", "state"];
let lastRows;
let snapshot;

function element(tag, text) {
  const item = document.createElement(tag);
  if (text !== undefined) item.textContent = text;
  return item;
}

function fields(rows) {
  return [...new Set(rows.flatMap(row => Object.keys(row || {})))];
}

function valueCell(cell, row, field) {
  if (!row || !Object.hasOwn(row, field)) {
    cell.textContent = "—";
    cell.title = "Поля нет";
    cell.className = "missing";
    return;
  }
  const value = row[field];
  if (value === null) {
    cell.textContent = "NULL";
    cell.className = "missing";
    return;
  }
  const label = field === "worker_id" || field === "ingress_worker" ? workerName(value) : value;
  if (label !== value) cell.title = value;
  const text = typeof label === "object" ? JSON.stringify(label, null, 2) : String(label);
  cell.className = "record-value";
  if (text.length <= 100 && !text.includes("\n")) {
    cell.textContent = typeof value === "string" && !value.length ? '""' : text;
    return;
  }
  const disclosure = element("details");
  disclosure.append(element("summary", text.trim().replace(/\s+/g, " ").slice(0, 68) + "…"), element("pre", text));
  cell.append(disclosure);
}

function table(headers, label) {
  const elementTable = element("table");
  elementTable.setAttribute("aria-label", label);
  const head = elementTable.createTHead().insertRow();
  for (const header of headers) {
    const th = element("th", header);
    th.scope = "col";
    head.append(th);
  }
  return elementTable;
}

export function renderRecords(name, rows) {
  const signature = JSON.stringify([name, rows]);
  if (signature === lastRows) return;
  lastRows = signature;
  if (!rows.length) {
    const empty = element("p", name ? "В таблице пока нет строк." : "Выберите Run и таблицу.");
    empty.className = "muted";
    details.replaceChildren(empty);
    return;
  }
  const keys = fields(rows);
  const columns = [...firstColumns.filter(field => keys.includes(field)), ...keys.filter(field => !firstColumns.includes(field))];
  const grid = table(columns, name);
  const body = grid.createTBody();
  for (const row of rows) {
    const record = body.insertRow();
    for (const field of columns) valueCell(record.insertCell(), row, field);
  }
  details.replaceChildren(grid);
}

function changedField(before, after, field) {
  if (!before || !Object.hasOwn(before, field)) return "added";
  if (!after || !Object.hasOwn(after, field)) return "removed";
  return JSON.stringify(before[field]) === JSON.stringify(after[field]) ? "same" : "changed";
}

function renderDiff() {
  const before = snapshot?.before;
  const after = snapshot?.after;
  const keys = fields([before, after]);
  diffFilter.hidden = !keys.length;
  if (!keys.length) {
    const empty = element("p", snapshot ? "Для события нет снимка строки." : "Выберите событие со снимком строки.");
    empty.className = "muted";
    diff.replaceChildren(empty);
    return;
  }
  const grid = table(["Поле", "До записи", "После записи"], "Сравнение строки PostgreSQL");
  const body = grid.createTBody();
  for (const field of keys) {
    const change = changedField(before, after, field);
    if (change === "same" && !showUnchanged.checked) continue;
    const row = body.insertRow();
    row.dataset.field = field;
    row.dataset.change = change;
    const name = element("th", field);
    name.scope = "row";
    row.append(name);
    const previous = row.insertCell();
    const current = row.insertCell();
    previous.dataset.side = "before";
    current.dataset.side = "after";
    valueCell(previous, before, field);
    valueCell(current, after, field);
  }
  diff.replaceChildren(grid);
}

export function renderSnapshot(result) {
  snapshot = result;
  renderDiff();
}

showUnchanged.onchange = renderDiff;
