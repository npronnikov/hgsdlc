"use strict";

const el = id => document.getElementById(id);
const archive = el("trace-archive");
const savedTrace = Boolean(archive) || document.documentElement.hasAttribute("data-trace-export");
const offlinePage = savedTrace || location.protocol === "file:";
const offline = readArchive(archive);
const snapshots = new Map();
const sources = new Map();
const clock = new Intl.DateTimeFormat("ru-RU", {
  hour: "2-digit", minute: "2-digit", second: "2-digit", fractionalSecondDigits: 3,
});
let runs = [];
let events = [];
let runId = new URLSearchParams(location.search).get("run") || "";
let selectedSeq = null;
let selectedFrame = 0;
let sourceMode = "lab";
let frameRequest = 0;
let sourceView = null;
const frameLines = new Map();
let selectionVersion = 0;
let runStatusChange;
let loading = false;
let runOptionsSignature;
let columnHintAnchor;

const make = (tag, text, className) => {
  const node = document.createElement(tag);
  if (text != null) node.textContent = text;
  if (className) node.className = className;
  return node;
};
const selectedEventIndex = () => events.findIndex(row => row.seq === selectedSeq);
const selected = () => events[selectedEventIndex()];
const currentFrames = row => framesFor(row, sourceMode);
const eventFrameIndex = frames => Math.max(0, frames.findIndex(frame => frame.preferred));
const time = value => value == null ? "—" : clock.format(new Date(value));
const seqLabel = number => "#" + number;

function readArchive(node) {
  if (!node) return null;
  try {
    const data = JSON.parse(node.textContent);
    if (typeof data?.runId === "string" && Array.isArray(data.events) && data.snapshots && data.sources) return data;
  } catch {
    // The exported page reports invalid archive data during startup.
  }
  return null;
}

function notice(message) {
  el("notice").textContent = message || "";
  el("notice").hidden = !message;
}

async function fetchBody(path, asText = false) {
  const response = await fetch(path);
  if (!response.ok) throw new Error("HTTP " + response.status);
  return asText ? response.text() : response.json();
}

function sourceText(file) {
  if (offline) return Promise.resolve(offline.sources[file]);
  if (!sources.has(file)) {
    const pending = fetchBody("trace-source/" + encodeURIComponent(file), true).catch(error => {
      sources.delete(file);
      throw error;
    });
    sources.set(file, pending);
  }
  return sources.get(file);
}

function snapshotFor(id, seq) {
  if (offline) return Promise.resolve(offline.snapshots[seq]);
  const key = id + "/" + seq;
  if (!snapshots.has(key)) {
    const pending = fetchBody("/lab/runs/" + encodeURIComponent(id) + "/trace/" + seq).catch(error => {
      snapshots.delete(key);
      throw error;
    });
    snapshots.set(key, pending);
  }
  return snapshots.get(key);
}

function renderRunOptions() {
  const signature = JSON.stringify(runs) + runId;
  if (runOptionsSignature === signature) return;
  runOptionsSignature = signature;
  const options = runs.map(run => new Option(run.status + "  " + run.id, run.id));
  if (runId && !runs.some(run => run.id === runId)) options.unshift(new Option(runId, runId));
  el("runPicker").replaceChildren(new Option("Выберите Run", ""), ...options);
  el("runPicker").value = runId;
}

function renderFlow() {
  const row = selected();
  const activeStage = row ? stageFor(row) : null;
  const flow = el("workflow");
  const scroll = el("workflowScroll");
  const focusedStage = document.activeElement?.dataset.stage;
  const items = flowStages.map(([id, label]) => {
    const found = events.find(item => stageFor(item) === id);
    const button = make("button", label, "flow-node");
    button.type = "button";
    button.disabled = !found;
    button.dataset.stage = id;
    button.dataset.seen = String(Boolean(found));
    if (id === activeStage) button.setAttribute("aria-current", "step");
    if (found) button.addEventListener("click", () => selectStep(found.seq, true));
    const item = make("li");
    item.append(button);
    return item;
  });
  flow.replaceChildren(...items);
  const state = el("flowState");
  state.hidden = !row?.run_status;
  state.textContent = row?.run_status ?? "";
  if (focusedStage) {
    flow.querySelector('[data-stage="' + focusedStage + '"]')?.focus({preventScroll: true});
  }
  const active = flow.querySelector("[aria-current]");
  if (active) {
    const left = active.getBoundingClientRect().left - scroll.getBoundingClientRect().left + scroll.scrollLeft;
    if (left < scroll.scrollLeft) scroll.scrollLeft = left;
    if (left + active.offsetWidth > scroll.scrollLeft + scroll.clientWidth) {
      scroll.scrollLeft = left + active.offsetWidth - scroll.clientWidth + 8;
    }
  }
}

function arrowFor([source, target], lanes) {
  const arrow = make("span", null, "arrow");
  arrow.setAttribute("aria-hidden", "true");
  const center = lane => (lanes.indexOf(lane) + .5) * 100 / lanes.length;
  const from = center(source);
  const to = center(target);
  arrow.toggleAttribute("data-self", source === target);
  arrow.style.setProperty("--arrow-start", Math.min(from, to) + "%");
  arrow.style.setProperty("--arrow-width", Math.abs(from - to) + "%");
  arrow.style.setProperty("--arrow-end", to + "%");
  arrow.style.setProperty("--arrow-rotation", from >= to ? "225deg" : "45deg");
  return arrow;
}

function eventColumns(lanes, from, to, writes) {
  const columns = make("span", null, "event-columns");
  columns.setAttribute("aria-hidden", "true");
  columns.append(...lanes.map(lane => {
    const column = make("span", null, "event-column");
    const write = writes && lane === "database";
    column.dataset.lane = lane;
    column.toggleAttribute("data-active", lane === from || lane === to || write);
    column.toggleAttribute("data-write", write);
    return column;
  }));
  return columns;
}

function renderSequence() {
  const timeline = el("sequence");
  const currentButton = timeline.querySelector("button:focus");
  const focused = currentButton?.dataset.seq;
  if (!events.length) {
    el("eventCount").textContent = "0 событий";
    el("sequenceEmpty").textContent = runId ? "Для этого Run пока нет событий." : "Выберите Run, чтобы увидеть записанные шаги.";
  } else {
    el("eventCount").textContent = events.length === 500 ? "Последние 500" : "Шагов " + events.length;
  }
  el("sequenceEmpty").hidden = events.length > 0;
  const steps = events.map(row => {
    const step = describeEvent(row);
    return {row, step, route: eventRoute(row, step)};
  });
  const participants = new Set(steps.flatMap(({route}) => route));
  const lanes = [...Object.keys(coreLanes), ...Object.keys(optionalLanes).filter(lane => participants.has(lane))];
  el("sequenceBody").style.setProperty("--lane-count", lanes.length);
  el("sequenceLanes").replaceChildren(...lanes.map(lane => {
    const heading = make("span", laneLabels[lane]);
    heading.dataset.lane = lane;
    if (lane === "git") heading.title = "В стенде роль Git remote выполняет локальный bare-репозиторий.";
    return heading;
  }));

  const rows = steps.map(({row, step, route: [from, to]}) => {
    const line = make("li");
    const button = make("button", null, "event-button");
    button.type = "button";
    button.dataset.seq = row.seq;
    button.dataset.event = row.event;
    button.dataset.from = from;
    button.dataset.to = to;
    const writes = Object.hasOwn(stepWrites, row.event);
    button.dataset.commit = String(writes);
    const databaseLabel = writes ? "Запись в БД" : row.event === "WORKER_POOL_EVALUATED" ? "Чтение пула" : "";
    const execution = eventExecution(row, from)?.label;
    const direction = laneLabels[from] + " → " + laneLabels[to];
    button.setAttribute("aria-label", [seqLabel(row.seq) + " " + step.title, direction, databaseLabel, execution]
      .filter(Boolean).join(", "));
    const detail = row.event.endsWith("WAKE_ROUTED") ? row.worker_id + " → " + row.detail : row.detail;
    button.title = direction + "\n" + step.explanation
      + (detail && row.event !== "WORKER_POOL_EVALUATED" ? "\n" + detail : "");
    const label = make("span", null, "event-label");
    const title = make("span", step.title, "event-title");
    if (databaseLabel) title.append(" ", make("span", databaseLabel, "event-db"));
    if (execution) title.append(" ", make("span", execution, "event-context"));
    label.append(make("b", seqLabel(row.seq), "event-number"), title,
      make("span", time(row.at), "event-time"));
    button.append(eventColumns(lanes, from, to, writes), label, arrowFor([from, to], lanes));
    button.addEventListener("click", () => selectStep(row.seq, true));
    line.append(button);
    return line;
  });
  timeline.replaceChildren(...rows);
  if (focused) timeline.querySelector('[data-seq="' + focused + '"]')?.focus({preventScroll: true});
  highlightSequence(false);
}

function highlightSequence(reveal) {
  const timeline = el("sequence");
  const scroll = el("sequenceScroll");
  const previous = timeline.querySelector("[aria-current]");
  const button = selectedSeq == null ? null : timeline.querySelector('[data-seq="' + selectedSeq + '"]');
  if (previous !== button) {
    previous?.removeAttribute("aria-current");
    button?.setAttribute("aria-current", "step");
  }
  const writes = button?.dataset.commit === "true";
  const headings = el("sequenceLanes");
  const active = [];
  for (const heading of headings.children) {
    const lane = heading.dataset.lane;
    const write = writes && lane === "database";
    const participates = write || lane === button?.dataset.from || lane === button?.dataset.to;
    heading.toggleAttribute("data-active", participates);
    heading.toggleAttribute("data-write", write);
    if (participates) active.push(heading);
  }
  if (!button || !reveal) return;

  const viewport = scroll.getBoundingClientRect();
  const top = button.getBoundingClientRect().top - viewport.top + scroll.scrollTop;
  if (top < scroll.scrollTop + headings.offsetHeight) scroll.scrollTop = top - headings.offsetHeight;
  else if (top + button.offsetHeight > scroll.scrollTop + scroll.clientHeight) {
    scroll.scrollTop = top + button.offsetHeight - scroll.clientHeight;
  }

  const bounds = active.map(heading => heading.getBoundingClientRect());
  let left = Math.min(...bounds.map(rect => rect.left));
  let right = Math.max(...bounds.map(rect => rect.right));
  if (right - left > scroll.clientWidth) {
    const destination = writes ? "database" : button.dataset.to;
    const index = active.findIndex(heading => heading.dataset.lane === destination);
    if (index >= 0) ({left, right} = bounds[index]);
  }
  if (left < viewport.left) scroll.scrollLeft += left - viewport.left;
  else if (right > viewport.left + scroll.clientWidth) scroll.scrollLeft += right - viewport.left - scroll.clientWidth;
}

function renderControls(frames) {
  const index = selectedEventIndex();
  const hasPrevious = index > 0;
  const hasNext = index >= 0 && index < events.length - 1;
  el("previousStep").disabled = !hasPrevious;
  el("nextStep").disabled = !hasNext;
  el("exportTrace").disabled = !events.length;
  el("previousLine").disabled = !sourceView || (sourceView.line === sourceView.first && !hasPrevious);
  el("nextLine").disabled = !sourceView || (sourceView.line === sourceView.last && !hasNext);
  el("stepInto").disabled = !el("sourceCode").querySelector(".active[data-callee]");
  el("stepOut").disabled = (frames[selectedFrame]?.parent ?? -1) < 0;
  el("returnToEvent").disabled = !frames.length;
}

function showMethodHint(frame) {
  const name = frame?.name ?? "";
  const explanation = frame?.explanation ?? methodHints[name] ?? supportingMethodHints[name] ?? "";
  el("methodHint").hidden = !explanation;
  el("hintMethod").textContent = name;
  el("hintText").textContent = explanation;
}

function attachMethodHint(node, frame) {
  const preview = () => showMethodHint(frame);
  const restore = () => showMethodHint(currentFrames(selected())[selectedFrame]);
  node.setAttribute("aria-describedby", "hintText");
  node.addEventListener("pointerenter", preview);
  node.addEventListener("pointerleave", restore);
  node.addEventListener("focus", preview);
  node.addEventListener("blur", restore);
}

const methodName = frame => frame.name.split(".").at(-1);

function appendCodeText(block, line, syntax, current, children, declaration) {
  const text = make("span", null, "line-text");
  let code = line;
  for (const {start, end, kind} of syntax) {
    if (kind === "comment" || kind === "string") {
      code = code.slice(0, start) + " ".repeat(end - start) + code.slice(end);
    }
  }

  const spans = [];
  for (const call of methodTokens(code)) {
    const isDeclaration = declaration && methodName(current) === call.name;
    const symbol = call.receiver ? call.receiver + "." + call.name : call.name;
    const child = isDeclaration ? null : children.find(frame => frame.via
      ? frame.via === symbol : methodName(frame) === call.name);
    const hint = isDeclaration ? current : child ?? supportingMethod(current, call);
    if (!hint) continue;
    if (child && block.dataset.callee == null) block.dataset.callee = child.index;
    spans.push({start: call.index, end: call.index + call.name.length, hint});
  }
  spans.push(...syntax);
  spans.sort((a, b) => a.start - b.start);

  let cursor = 0;
  for (const {start, end, kind, hint} of spans) {
    if (start < cursor) continue;
    text.append(document.createTextNode(line.slice(cursor, start)));
    const token = make("span", line.slice(start, end), hint ? "code-method" : "syntax-" + kind);
    if (hint) {
      token.tabIndex = 0;
      attachMethodHint(token, hint);
    }
    text.append(token);
    cursor = end;
  }
  text.append(document.createTextNode(line.slice(cursor)));
  block.append(text);
}

function sourceRange(lines, frame) {
  const from = lines.findIndex(line => line.includes(frame.anchor));
  if (from < 0) throw new Error("Участок события отсутствует в этой версии исходника.");

  let signature = from;
  let first = from;
  let last;
  if (frame.kind === "record") {
    last = frame.through ? lines.findIndex((line, index) => index >= from && line.trim() === frame.through) : from;
  } else if (frame.file.endsWith(".sql")) {
    last = lines.findIndex((line, index) => index > from && line.trim() === "$$;");
  } else {
    // Match declarations and their closing indentation in the Java sources bundled with the lab.
    const prefix = "^(\\s+)(?!(?:return|throw|new)\\s)(?:(?:public|protected|private|static|final|synchronized)\\s+)*";
    const type = "(?:<[^>]+>\\s+)?[\\w.$]+(?:<.*>)?(?:\\[\\])*\\s+";
    const declaration = new RegExp(prefix + type + methodName(frame) + "\\s*\\(");
    signature = lines.slice(0, from + 1).findLastIndex(line => declaration.test(line));
    if (signature < 0) throw new Error("Не найдена сигнатура метода " + frame.name + ".");
    const indent = lines[signature].match(declaration)[1];
    const open = lines.findIndex((line, index) => index >= signature && line.includes("{"));
    last = open >= 0 && /\{.*\}\s*$/.test(lines[open]) ? open
      : lines.findIndex((line, index) => index > open && line.trimEnd() === indent + "}");
    first = signature;
    while (first > 0 && lines[first - 1].startsWith(indent + "@")) first--;
    if (first > 0 && lines[first - 1].trimEnd().endsWith("*/")) {
      let comment = first - 1;
      while (comment > 0 && !lines[comment].trimStart().startsWith("/**")) comment--;
      if (lines[comment].trimStart().startsWith("/**")) first = comment;
    }
  }
  if (last < from) throw new Error("Не найден конец метода " + frame.name + ".");

  const wholeMethod = !frame.through && signature === from;
  const start = wholeMethod ? first : from;
  const end = wholeMethod ? last : frame.through
    ? lines.findIndex((line, index) => index >= from && index <= last && line.includes(frame.through)) : from;
  if (end < start) throw new Error("Не найден конец участка события в методе " + frame.name + ".");
  return {signature, first, last, start, end, anchor: from, wholeMethod};
}

function showSourceLine(line, scroll = "nearest") {
  if (!sourceView || line < sourceView.first || line > sourceView.last) return;
  const pane = el("sourceCode");
  const current = pane.querySelector('[data-line="' + (line + 1) + '"]');
  pane.querySelector(".active")?.classList.remove("active");
  current.classList.add("active");
  sourceView.line = line;
  frameLines.set(selectedFrame, line);
  el("codePosition").textContent = "Строка " + (line + 1);
  renderControls(sourceView.frames);
  highlightSequence(true);
  if (scroll) {
    const top = current.getBoundingClientRect().top - pane.getBoundingClientRect().top;
    if (scroll === "center") pane.scrollTop += top - (pane.clientHeight - current.offsetHeight) / 2;
    else if (top < 0) pane.scrollTop += top;
    else if (top + current.offsetHeight > pane.clientHeight) {
      pane.scrollTop += top + current.offsetHeight - pane.clientHeight;
    }
  }
}

function sourceEventAtLine(view, line) {
  const direction = Math.sign(line - view.line);
  if (!direction || line === view.anchor) return;
  const index = selectedEventIndex();
  const current = view.frames[selectedFrame];
  const insideCurrent = !view.wholeMethod && line >= view.start && line <= view.end;

  // The neighbouring records disambiguate code that ran several times in the same Run.
  for (const offset of [direction, -direction]) {
    const row = events[index + offset];
    if (!row || row.event === events[index].event) continue;
    for (const frame of currentFrames(row)) {
      if (frame.file !== current.file || frame.name !== current.name) continue;
      let range;
      try {
        range = sourceRange(view.lines, frame);
      } catch {
        // An older export may only have a valid anchor for the current event.
        continue;
      }
      if (range.signature === view.signature && !range.wholeMethod && range.anchor !== view.anchor
          && line >= range.start && line <= range.end && (!insideCurrent || line === range.anchor)) {
        return {seq: row.seq, frameIndex: frame.index};
      }
    }
  }
}

function moveSourceLine(line, scroll) {
  const view = sourceView;
  if (!view) return;
  el("follow").checked = false;
  if (line < view.first || line > view.last) {
    shiftStep(Math.sign(line - view.line));
    return;
  }
  const target = sourceEventAtLine(view, line);
  if (target) {
    selectStep(target.seq, true, {frameIndex: target.frameIndex, line, scrollTop: el("sourceCode").scrollTop});
  } else {
    showSourceLine(line, scroll);
  }
}

function shiftSourceLine(offset) {
  if (sourceView) moveSourceLine(sourceView.line + offset);
}

function frameOrigin(row, frame) {
  if (frame.file.startsWith("backend-")) return row;
  let index = events.indexOf(row);
  for (; index > 0; index--) {
    const current = events[index];
    const previous = events[index - 1];
    const predecessor = framePredecessors[current.event]?.[frame.name];
    if (!predecessor || previous.event !== predecessor.event
        || previous.worker_id !== current.worker_id || previous.incarnation_id !== current.incarnation_id
        || (predecessor.sameDetail && previous.detail !== current.detail)) break;
  }
  return events[index] ?? row;
}

function renderCallStack(row, path) {
  const stack = el("callStack");
  const frames = el("stackFrames");
  const execution = row && eventExecution(row);
  stack.hidden = !path.length || (path.length < 2 && !execution?.background);
  if (stack.hidden) {
    frames.replaceChildren();
    return;
  }
  el("stackStep").textContent = seqLabel(row.seq);
  const context = el("stackContext");
  context.hidden = !execution;
  context.textContent = execution?.detail ?? "";
  const origins = path.map(frame => frameOrigin(row, frame));
  // A caller was already on the stack when its callee started.
  for (let index = origins.length - 2; index >= 0; index--) {
    if (origins[index + 1].seq < origins[index].seq) origins[index] = origins[index + 1];
  }
  frames.replaceChildren(...path.map((frame, index) => {
    const current = index === path.length - 1;
    const item = make("li", null, "stack-frame");
    const method = make(current ? "span" : "button", frame.name, "stack-method");
    if (current) {
      item.setAttribute("aria-current", "location");
    } else {
      method.type = "button";
      method.addEventListener("click", () => {
        openFrame(frame.index);
        el("sourceCode").focus({preventScroll: true});
      });
    }
    const origin = origins[index];
    const start = make("span", null, "stack-origin");
    start.append(make("code", seqLabel(origin.seq)), document.createTextNode(" " + describeEvent(origin).title));
    item.append(method, start);
    return item;
  }));
}

function renderFrameNavigation(row, list, frame) {
  const picker = el("framePicker");
  picker.open = false;
  el("frameNavigation").hidden = !frame;
  el("frameCount").textContent = list.length;
  showMethodHint(frame);

  const path = [];
  for (let entry = frame; entry; entry = list[entry.parent]) path.unshift(entry);
  renderCallStack(row, path);
  const breadcrumbs = el("framePath");
  breadcrumbs.replaceChildren(...path.map(entry => {
    const item = make("li");
    const current = entry === frame;
    const node = make(current ? "span" : "button", methodName(entry));
    node.title = entry.name;
    if (current) {
      node.setAttribute("aria-current", "location");
    } else {
      node.type = "button";
      node.addEventListener("click", () => {
        openFrame(entry.index);
        el("sourceCode").focus({preventScroll: true});
      });
    }
    item.append(node);
    return item;
  }));
  breadcrumbs.parentElement.scrollLeft = breadcrumbs.parentElement.scrollWidth;

  el("frames").replaceChildren(...list.map(entry => {
    const item = make("li");
    const button = make("button", entry.name);
    button.type = "button";
    button.dataset.frame = entry.index;
    button.style.setProperty("--frame-depth", entry.depth);
    if (entry === frame) button.setAttribute("aria-current", "step");
    attachMethodHint(button, entry);
    button.addEventListener("click", () => {
      openFrame(entry.index);
      picker.querySelector("summary").focus({preventScroll: true});
    });
    item.append(button);
    return item;
  }));
}

function renderCodeEffect() {
  const effect = sourceView?.effect;
  if (!effect || !runStatusChange) return;
  const {before, after} = runStatusChange;
  effect.textContent = "runs.status  " + before + " → " + after;
  effect.hidden = false;
}

async function renderFrames(row, scrollTop) {
  const request = ++frameRequest;
  const list = currentFrames(row);
  const index = selectedFrame;
  const frame = list[index];
  const hasBackend = Boolean(backendTrace[row?.event]);
  const reference = hasBackend && sourceMode === "backend";
  el("sourceSelection").hidden = !hasBackend;
  el("backendContext").hidden = !reference;
  sourceView = null;
  renderFrameNavigation(row, list, frame);
  const pane = el("sourceCode");
  el("codeMeta").hidden = true;
  pane.replaceChildren(make("span", frame ? "Чтение исходника…" : "Выберите событие, чтобы открыть исходный метод.", "code-empty"));
  renderControls(list);
  if (!frame) return;
  try {
    const source = await sourceText(frame.file);
    if (request !== frameRequest) return;
    if (!source) throw new Error("Исходник отсутствует в записи.");
    const normalized = source.replace(/\r\n/g, "\n");
    const lines = normalized.split("\n");
    const syntax = sourceTokens(normalized, frame.file.endsWith(".sql"));
    const bounds = sourceRange(lines, frame);
    const {signature, first, last, start, end, anchor, wholeMethod} = bounds;
    el("codeHeader").textContent = frame.file.replace(/^backend-/, "");
    const range = start === end ? String(start + 1) : (start + 1) + "–" + (end + 1);
    const context = wholeMethod ? "Связанный метод" : "Участок события";
    el("codeRange").textContent = context + " " + range;

    const children = list.filter(entry => entry.parent === index);
    const blocks = lines.slice(first, last + 1).map((line, offset) => {
      const lineNumber = first + offset;
      const block = make("span", null, "code-line");
      block.dataset.line = lineNumber + 1;
      block.toggleAttribute("data-mapped", lineNumber >= start && lineNumber <= end);
      block.toggleAttribute("data-anchor", lineNumber === anchor);
      const gutter = make("span", lineNumber + 1, "line-number");
      if (lineNumber === anchor) gutter.title = context;
      block.append(gutter);
      appendCodeText(block, line, syntax[lineNumber], frame, children, lineNumber === signature);
      return block;
    });
    let effect;
    if (!reference && index === eventFrameIndex(list)) {
      effect = make("span", null, "code-effect");
      effect.hidden = true;
      effect.setAttribute("role", "note");
      effect.setAttribute("aria-label", "Изменение в PostgreSQL");
      blocks.splice(anchor - first + 1, 0, effect);
    }
    pane.replaceChildren(...blocks);
    pane.scrollTop = scrollTop ?? 0;
    el("codeMeta").hidden = false;
    sourceView = {...bounds, lines, effect, frames: list};
    renderCodeEffect();
    const savedLine = frameLines.get(index);
    showSourceLine(savedLine ?? anchor, scrollTop == null ? "center" : "nearest");
  } catch (error) {
    if (request === frameRequest) {
      pane.replaceChildren(make("span", error.message, "code-empty"));
    }
  }
}

function openFrame(index) {
  const row = selected();
  if (index == null || !currentFrames(row)[index]) return;
  selectedFrame = index;
  renderFrames(row);
}

function returnToEventSource() {
  const index = eventFrameIndex(currentFrames(selected()));
  if (index === selectedFrame && sourceView) {
    showSourceLine(sourceView.anchor, "center");
  } else {
    frameLines.delete(index);
    openFrame(index);
  }
}

function cell(value) {
  const td = make("td");
  if (value == null) td.append(make("span", "NULL", "value-null"));
  else if (typeof value === "object") {
    const details = make("details");
    details.append(make("summary", "JSON"), make("pre", JSON.stringify(value, null, 2)));
    td.append(details);
  } else td.textContent = String(value);
  return td;
}

function renderWorkerPool(row) {
  const panel = el("workerPool");
  const body = el("workerPoolRows");
  body.replaceChildren();
  panel.hidden = row?.event !== "WORKER_POOL_EVALUATED";
  if (panel.hidden) return;

  const {owner, candidates, heartbeatTimeoutMs} = JSON.parse(row.detail);
  const eligible = candidates.filter(candidate => !candidate.exclusion);
  const winner = eligible.find(candidate => candidate.workerId === owner);
  const runnerUp = eligible.find(candidate => candidate.workerId !== owner);
  let reason = "единственный подходящий кандидат";
  if (runnerUp) reason = winner.queued === runnerUp.queued
    ? "очереди равны, имя раньше по порядку"
    : "очередь короче, чем у остальных кандидатов";
  el("workerPoolDecision").textContent = "Выбран " + owner + " · " + reason
    + ". Heartbeat считается свежим в пределах " + (heartbeatTimeoutMs / 1000) + " с.";

  const exclusions = {
    EXCLUDED: "Исключён из выбора",
    STATUS: "Статус не READY",
    CAPACITY: "Нулевой лимит слотов",
    HEARTBEAT: "Heartbeat просрочен",
  };
  for (const candidate of candidates) {
    const selected = candidate.workerId === owner;
    const tr = make("tr");
    tr.dataset.worker = candidate.workerId;
    tr.dataset.selected = String(selected);
    tr.dataset.excluded = String(Boolean(candidate.exclusion));
    const result = selected ? "Назначен" : exclusions[candidate.exclusion] ?? "Кандидат";
    tr.append(...[candidate.workerId, candidate.status, candidate.heartbeatFresh ? "Свежий" : "Просрочен",
      candidate.capacity, candidate.queued, result].map(cell));
    body.append(tr);
  }
}

function hideColumnHint(anchor = columnHintAnchor) {
  if (anchor !== columnHintAnchor) return;
  columnHintAnchor?.removeAttribute("aria-describedby");
  columnHintAnchor = undefined;
  el("columnHint").hidden = true;
}

function showColumnHint(anchor, table, key) {
  if (columnHintAnchor !== anchor) hideColumnHint();
  columnHintAnchor = anchor;
  const info = traceColumns[table]?.[key];
  const status = info?.state ?? "unknown";
  el("columnName").textContent = table + "." + key;
  el("columnPurpose").textContent = info?.purpose ?? "Для этой колонки пока нет пояснения.";
  el("columnState").textContent = columnStates[status];
  el("columnState").dataset.state = status;
  el("columnSource").textContent = info?.source ?? "";
  el("columnSource").hidden = !info?.source;
  el("columnNote").textContent = info?.note ?? "";
  el("columnNote").hidden = !info?.note;
  el("columnCluster").hidden = !info?.cluster;
  el("columnCluster").dataset.level = info?.cluster?.level ?? "";
  el("columnClusterLevel").textContent = clusterNeedLevels[info?.cluster?.level] ?? "";
  el("columnClusterReason").textContent = info?.cluster?.reason ?? "";
  const tooltip = el("columnHint");
  tooltip.hidden = false;
  anchor.setAttribute("aria-describedby", tooltip.id);
  positionColumnHint();
}

function positionColumnHint() {
  if (!columnHintAnchor) return;
  const anchor = columnHintAnchor;
  const tooltip = el("columnHint");
  const bounds = anchor.getBoundingClientRect();
  const scroll = anchor.closest(".table-scroll").getBoundingClientRect();
  if (Math.max(0, bounds.left, scroll.left) >= Math.min(innerWidth, bounds.right, scroll.right)
      || Math.max(0, bounds.top, scroll.top) >= Math.min(innerHeight, bounds.bottom, scroll.bottom)) {
    tooltip.hidden = true;
    return;
  }
  tooltip.hidden = false;
  const gap = 10;
  const left = Math.max(gap, Math.min(bounds.left, innerWidth - tooltip.offsetWidth - gap));
  const below = bounds.bottom + gap;
  const top = below + tooltip.offsetHeight <= innerHeight
    ? below
    : Math.max(gap, bounds.top - tooltip.offsetHeight - gap);
  tooltip.style.left = left + "px";
  tooltip.style.top = top + "px";
}

function columnHeader(table, key) {
  const th = make("th");
  th.scope = "col";
  const button = make("button", key, "column-label");
  button.type = "button";
  const show = () => showColumnHint(button, table, key);
  th.addEventListener("pointerenter", show);
  th.addEventListener("pointerleave", () => {
    if (document.activeElement !== button) hideColumnHint(button);
  });
  button.addEventListener("focus", show);
  button.addEventListener("blur", () => hideColumnHint(button));
  button.addEventListener("click", show);
  th.append(button);
  return th;
}

function changedTablesFor(writes, before, after) {
  const result = [];
  for (const [name, fields] of Object.entries(writes)) {
    const keyOf = row => JSON.stringify(tableKeys[name].map(field => row[field]));
    const previous = new Map((before[name] ?? []).map(row => [keyOf(row), row]));
    const rows = (after[name] ?? []).map(row => {
      const prior = previous.get(keyOf(row));
      if (!prior) return {row, inserted: true, fields: []};
      const columns = fields === "*" ? Object.keys(row) : fields;
      const changed = columns.filter(field => Object.hasOwn(row, field)
        && JSON.stringify(row[field]) !== JSON.stringify(prior[field]));
      return {row, inserted: false, fields: changed, prior};
    });
    if (rows.some(row => row.inserted || row.fields.length)) result.push({name, rows});
  }
  return result;
}

function databaseStatus(message) {
  hideColumnHint();
  el("changeCount").textContent = "";
  el("snapshotLabel").hidden = !message;
  el("snapshotLabel").textContent = message;
  el("changedTables").replaceChildren();
}

function renderChangedTables(changes) {
  databaseStatus(changes.length ? "" : "В этом шаге строки PostgreSQL не менялись.");
  if (!changes.length) return;
  el("changeCount").textContent = "Таблиц с изменениями: " + changes.length;
  el("changedTables").replaceChildren(...changes.map(({name, rows}) => {
    const section = make("section", null, "changed-table");
    section.dataset.table = name;
    const caption = make("header");
    const heading = make("h3", name);
    heading.id = "db-" + name;
    const inserts = rows.filter(row => row.inserted).length;
    const updates = rows.filter(row => row.fields.length).length;
    const counts = [];
    if (inserts) counts.push("Добавлено строк: " + inserts);
    if (updates) counts.push("Обновлено строк: " + updates);
    caption.append(heading, make("span", counts.join(" · "), "quiet"));

    const columns = [...new Set([...rows.flatMap(row => row.fields), ...tableKeys[name],
      ...rows.flatMap(({row}) => Object.keys(row))])];
    const header = make("tr");
    header.append(...columns.map(key => columnHeader(name, key)));
    const head = make("thead");
    head.append(header);
    const body = make("tbody");
    for (const {row, inserted, fields, prior} of rows) {
      const tr = make("tr");
      if (inserted) tr.classList.add("row-inserted");
      for (const key of columns) {
        const td = cell(row[key]);
        td.dataset.column = key;
        if (fields.includes(key)) {
          td.classList.add("cell-changed");
          const value = prior[key];
          td.title = "Было: " + (value == null ? "NULL" : typeof value === "object" ? JSON.stringify(value) : String(value));
        }
        tr.append(td);
      }
      body.append(tr);
    }
    const table = make("table");
    table.setAttribute("aria-labelledby", heading.id);
    table.append(head, body);
    const scroll = make("div", null, "table-scroll");
    scroll.tabIndex = 0;
    scroll.setAttribute("aria-label", "Прокрутка " + name);
    scroll.append(table);
    section.append(caption, scroll);
    return section;
  }));
}

async function showSnapshot(row) {
  const version = selectionVersion;
  if (!row) {
    databaseStatus("Выберите событие на последовательности.");
    return;
  }
  const writes = stepWrites[row.event];
  if (!writes) {
    databaseStatus("В этом шаге строки PostgreSQL не менялись.");
    return;
  }
  databaseStatus("Загрузка изменений " + seqLabel(row.seq));
  try {
    const firstWrite = row.event === "CREATED" || row.event === "WAITING_PROJECT";
    const prior = firstWrite ? null
      : events.slice(0, events.indexOf(row)).findLast(item => Object.hasOwn(stepWrites, item.event));
    const [snapshot, before] = await Promise.all([
      snapshotFor(runId, row.seq),
      prior ? snapshotFor(runId, prior.seq) : Promise.resolve(null),
    ]);
    if (selectionVersion !== version) return;
    if (!snapshot?.tables) {
      databaseStatus("Исторический снимок для этого события отсутствует.");
    } else if (!firstWrite && !before?.tables) {
      databaseStatus("Предыдущий снимок недоступен для сравнения.");
    } else {
      const changes = changedTablesFor(writes, before?.tables ?? {}, snapshot.tables);
      const status = changes.find(table => table.name === "runs")?.rows
        .find(change => change.row.id === runId && change.fields.includes("status"));
      if (status) {
        runStatusChange = {before: status.prior.status, after: status.row.status};
        renderCodeEffect();
      }
      renderChangedTables(changes);
    }
  } catch (error) {
    if (selectionVersion === version) databaseStatus("Снимок недоступен. " + error.message);
  }
}

function selectStep(seq, manual = false, sourcePosition) {
  const row = events.find(item => item.seq === seq);
  selectedSeq = row?.seq ?? null;
  selectedFrame = sourcePosition?.frameIndex ?? eventFrameIndex(currentFrames(row));
  frameLines.clear();
  if (sourcePosition) frameLines.set(selectedFrame, sourcePosition.line);
  runStatusChange = undefined;
  selectionVersion++;
  if (manual) el("follow").checked = false;
  renderFlow();
  highlightSequence(true);
  renderWorkerPool(row);
  el("stepNumber").hidden = !row;
  el("stepNumber").textContent = row ? seqLabel(row.seq) : "";
  el("stepTitle").textContent = row ? describeEvent(row).title : "Код шага";
  renderFrames(row, sourcePosition?.scrollTop);
  showSnapshot(row);
}

function shiftStep(offset) {
  const row = events[selectedEventIndex() + offset];
  if (row) selectStep(row.seq, true);
}

async function refresh() {
  if (offlinePage || loading) return;
  loading = true;
  const id = runId;
  try {
    const list = runId ? fetchBody("/lab/runs/" + encodeURIComponent(id) + "/trace") : Promise.resolve([]);
    const [recent, recorded] = await Promise.all([fetchBody("/lab/trace/runs"), list]);
    if (runId !== id) return;
    runs = recent;
    renderRunOptions();
    const previouslySelected = selectedSeq;
    const changed = events.length !== recorded.length || events.some((item, index) => item.seq !== recorded[index]?.seq);
    events = recorded;
    if (changed) renderSequence();
    const newest = events.at(-1);
    if (el("follow").checked && newest && newest.seq !== previouslySelected) selectStep(newest.seq);
    else if (!selected() && events.length) selectStep(events[0].seq);
    else {
      if (changed) renderFlow();
      renderControls(currentFrames(selected()));
    }
    if (!el("exportTrace").dataset.busy) notice("");
  } catch (error) {
    if (id === runId) notice("Не удалось обновить трассировку. " + error.message);
  } finally {
    loading = false;
    if (id !== runId) refresh();
  }
}

function archiveHtml(page, styles, scripts, payload) {
  const doc = new DOMParser().parseFromString(page, "text/html");
  doc.documentElement.setAttribute("data-trace-export", "");
  doc.querySelector("link[rel=stylesheet]").remove();
  doc.querySelectorAll("script[src]").forEach(node => node.remove());
  const css = doc.createElement("style");
  css.textContent = styles;
  doc.head.append(css);
  const data = doc.createElement("script");
  data.type = "application/json";
  data.id = "trace-archive";
  data.textContent = JSON.stringify(payload).replaceAll("<", "\\u003c");
  doc.head.append(data);
  const code = doc.createElement("script");
  code.textContent = scripts.join("\n").replace(/<\/script/gi, "<\\/script");
  doc.body.append(code);
  return "<!doctype html>\n" + doc.documentElement.outerHTML + "\n";
}

function downloadHtml(id, page, styles, scripts, payload) {
  const url = URL.createObjectURL(new Blob([archiveHtml(page, styles, scripts, payload)], {type: "text/html"}));
  const link = make("a");
  link.href = url;
  link.download = "trace-" + id + ".html";
  document.body.append(link);
  link.click();
  link.remove();
  setTimeout(() => URL.revokeObjectURL(url), 1000);
}

async function exportTrace() {
  const id = runId;
  const recorded = events.slice();
  if (!recorded.length || el("exportTrace").dataset.busy) return;
  const fileNames = [...new Set(recorded.flatMap(row => [
    ...framesFor(row), ...(backendTrace[row.event]?.frames ?? []),
  ].map(frame => frame.file)))];
  const handle = el("exportTrace");
  handle.dataset.busy = "true";
  handle.textContent = "Подготовка HTML…";
  try {
    const [[page, styles, ...scripts], files] = await Promise.all([
      Promise.all(["trace.html", "trace.css", "trace-catalog.js", "trace-methods.js", "trace-columns.js", "trace.js"]
        .map(path => fetchBody(path, true))),
      Promise.all(fileNames.map(async name => [name, await sourceText(name)])),
    ]);
    const rows = {};
    for (let i = 0; i < recorded.length; i += 8) {
      const chunk = await Promise.all(recorded.slice(i, i + 8).map(async row => [row.seq, await snapshotFor(id, row.seq)]));
      Object.assign(rows, Object.fromEntries(chunk));
    }
    downloadHtml(id, page, styles, scripts, {
      runId: id, events: recorded, snapshots: rows, sources: Object.fromEntries(files),
    });
  } catch (error) {
    notice("Не удалось сохранить HTML. " + error.message);
  } finally {
    delete handle.dataset.busy;
    handle.textContent = "Сохранить HTML";
  }
}

el("runPicker").addEventListener("change", () => {
  runId = el("runPicker").value;
  const url = new URL(location.href);
  if (runId) url.searchParams.set("run", runId);
  else url.searchParams.delete("run");
  history.replaceState(null, "", url);
  events = [];
  snapshots.clear();
  renderSequence();
  selectStep(null);
  refresh();
});
el("follow").addEventListener("change", () => {
  if (el("follow").checked && events.length) selectStep(events.at(-1).seq);
});
el("previousStep").addEventListener("click", () => shiftStep(-1));
el("nextStep").addEventListener("click", () => shiftStep(1));
el("previousLine").addEventListener("click", () => shiftSourceLine(-1));
el("nextLine").addEventListener("click", () => shiftSourceLine(1));
el("stepInto").addEventListener("click", () => {
  const call = el("sourceCode").querySelector(".active[data-callee]");
  if (call) openFrame(Number(call.dataset.callee));
});
el("stepOut").addEventListener("click", () => {
  openFrame(currentFrames(selected())[selectedFrame]?.parent);
});
el("returnToEvent").addEventListener("click", returnToEventSource);
el("sourceMode").addEventListener("change", event => {
  sourceMode = event.target.value;
  const row = selected();
  selectedFrame = eventFrameIndex(currentFrames(row));
  frameLines.clear();
  renderFrames(row);
});
el("exportTrace").addEventListener("click", exportTrace);

el("sourceCode").addEventListener("click", event => {
  const row = event.target.closest("[data-line]");
  if (row && window.getSelection()?.isCollapsed) moveSourceLine(Number(row.dataset.line) - 1, false);
});
el("sourceCode").addEventListener("keydown", event => {
  if (!sourceView || event.altKey || event.ctrlKey || event.metaKey || event.shiftKey) return;
  const direction = {ArrowUp: -1, ArrowDown: 1}[event.key];
  if (!direction) return;
  event.preventDefault();
  shiftSourceLine(direction);
});

document.addEventListener("keydown", event => {
  if (event.key !== "Escape") return;
  if (columnHintAnchor) hideColumnHint();
  const picker = el("framePicker");
  if (picker.open) {
    picker.open = false;
    picker.querySelector("summary").focus({preventScroll: true});
  }
});
document.addEventListener("pointerdown", event => {
  if (columnHintAnchor && !columnHintAnchor.contains(event.target)) hideColumnHint();
  const picker = el("framePicker");
  if (picker.open && !picker.contains(event.target)) picker.open = false;
});
document.addEventListener("scroll", positionColumnHint, true);
window.addEventListener("resize", positionColumnHint);

if (offlinePage) {
  runId = offline?.runId ?? "";
  events = offline?.events ?? [];
  runs = offline ? [{id: runId, status: events.at(-1)?.run_status ?? "Run"}] : [];
  el("runPicker").disabled = true;
  el("runPicker").closest(".run-picker").hidden = !offline;
  el("follow").checked = false;
  for (const id of ["back", "followLabel", "exportTrace"]) el(id).hidden = true;
  renderRunOptions();
  renderSequence();
  selectStep(events[0]?.seq);
  if (!offline) {
    el("sequenceEmpty").textContent = "Данные трассировки недоступны.";
    notice(savedTrace ? "Не удалось прочитать запись Run. Откройте свежий экспорт трассы."
      : "Откройте сохранённый HTML с записью Run. Живая трассировка доступна на запущенном стенде.");
  }
} else {
  if (runId && !/^[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}$/i.test(runId)) runId = "";
  renderFlow();
  renderRunOptions();
  renderSequence();
  refresh();
  setInterval(refresh, 1400);
}
