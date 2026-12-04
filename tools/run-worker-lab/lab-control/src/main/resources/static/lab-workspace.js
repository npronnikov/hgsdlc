import {createEditor} from "./lab-editor.js";
import {workerName} from "./lab-workers.js";

const byId = id => document.getElementById(id);
const readOnlyStatuses = new Set(["CREATED", "RUNNING", "QUEUED", "STOPPING", "WAITING_PUBLISH",
  "COMPLETED", "FAILED", "CANCELLED", "CRASHED"]);

export function workspaceView(ingress) {
  const tree = byId("fileTree");
  const folders = new Map();
  const expanded = new Set();
  const drafts = new Map();
  let run;
  let stamp;
  let openedPath;
  let fileRevision = 0;
  let file;
  let editorTask;
  let editor;
  let monaco;
  let applying = false;
  let refreshing = false;

  const runPath = suffix => `/api/runs/${run.id}/${suffix}`;
  const worker = () => byId("fileIngress").value;
  const text = (id, value) => { byId(id).textContent = value; };
  const draftKey = (id, path) => id + "/" + path;
  const canEdit = () => Boolean(file?.hash && !file.binary && !file.tooLarge && !readOnlyStatuses.has(run?.status));
  const hasDraft = () => Boolean(file && file.text !== file.original);

  function updateButtons() {
    const editable = canEdit();
    if (editor) editor.updateOptions({readOnly: !editable});
    byId("saveFile").disabled = !editable || !hasDraft() || file?.stale || file?.saving || false;
    byId("discardFile").hidden = !hasDraft();
    byId("discardFile").disabled = Boolean(file?.saving);
    byId("reloadFile").disabled = Boolean(file?.saving);
  }

  function renderTree() {
    const scroll = tree.scrollTop;
    const active = tree.contains(document.activeElement) ? document.activeElement.dataset.treePath : null;
    function children(path) {
      const list = document.createElement("ul");
      for (const node of folders.get(path) || []) {
        const item = document.createElement("li");
        const button = document.createElement("button");
        button.type = "button";
        button.dataset.treePath = node.path;
        button.title = node.path;
        button.textContent = node.name;
        item.append(button);
        if (node.kind === "dir") {
          button.dataset.directory = "true";
          button.setAttribute("aria-expanded", expanded.has(node.path));
          button.onclick = () => toggleFolder(node.path);
          if (expanded.has(node.path)) item.append(children(node.path));
        } else {
          button.setAttribute("aria-current", openedPath === node.path);
          button.onclick = () => openFile(node.path);
        }
        list.append(item);
      }
      return list;
    }
    tree.replaceChildren(children(""));
    tree.scrollTop = scroll;
    if (active) [...tree.querySelectorAll("button")].find(button => button.dataset.treePath === active)
      ?.focus({preventScroll: true});
  }

  async function loadFolder(path, expectedRun) {
    const reply = await ingress(runPath("tree"), "GET", undefined, {worker: worker(), file: path || undefined, withReply: true});
    if (run?.id !== expectedRun) return;
    if (!reply.data.workspace_ready) {
      text("treeStatus", "Рабочий каталог ещё готовится.");
      return;
    }
    folders.set(path, reply.data.nodes);
    text("treeStatus", folders.get("")?.length ? "" : "В рабочем каталоге нет файлов.");
    renderTree();
  }

  async function toggleFolder(path) {
    if (expanded.delete(path)) {
      renderTree();
      return;
    }
    expanded.add(path);
    renderTree();
    try {
      if (!folders.has(path)) await loadFolder(path, run.id);
    } catch (error) {
      expanded.delete(path);
      text("treeStatus", error.message);
      renderTree();
    }
  }

  async function refreshTree() {
    if (!run?.workspace_ready_hash || !worker() || refreshing) return;
    refreshing = true;
    const expectedRun = run.id;
    try {
      await Promise.all(["", ...expanded].map(path => loadFolder(path, expectedRun)));
    } catch (error) {
      if (run?.id === expectedRun) text("treeStatus", error.message);
    } finally { refreshing = false; }
  }

  async function ensureEditor() {
    editorTask ??= createEditor(byId("file"), "Содержимое файла", {readOnly: true}, saveFile).then(result => {
      editor = result.editor;
      monaco = result.monaco;
      editor.onDidChangeModelContent(() => {
        if (applying || !file) return;
        file.text = editor.getValue();
        const key = draftKey(file.runId, file.path);
        if (hasDraft()) drafts.set(key, file);
        else drafts.delete(key);
        text("fileStatus", file.stale ? "Файл изменился на диске. Черновик сохранён в редакторе."
          : hasDraft() ? "Есть несохранённые правки." : "");
        updateButtons();
      });
    });
    return editorTask;
  }

  async function openFile(path, discard = false) {
    if (!run) return;
    const revision = ++fileRevision;
    const runId = run.id;
    const key = draftKey(runId, path);
    openedPath = path;
    renderTree();
    text("fileMessage", "Загружаем файл…");
    byId("fileMessage").hidden = false;
    byId("fileView").hidden = true;
    try {
      const reply = await ingress(runPath("file"), "GET", undefined, {worker: worker(), file: path, trace: true, withReply: true});
      if (revision !== fileRevision) return;
      const data = reply.data;
      if (!data.is_binary && !data.too_large) await ensureEditor();
      if (revision !== fileRevision) return;
      if (discard) drafts.delete(key);
      const draft = drafts.get(key);
      const next = {
        runId, path, original: data.content, text: data.content, hash: data.hash,
        binary: data.is_binary, tooLarge: data.too_large,
      };
      if (draft && draft.text !== data.content) {
        next.original = draft.original;
        next.text = draft.text;
        next.hash = draft.hash;
        next.stale = draft.hash !== data.hash;
      } else {
        drafts.delete(key);
      }
      file = next;
      if (hasDraft()) drafts.set(key, next);
      byId("fileMessage").hidden = true;
      byId("fileView").hidden = false;
      byId("file").hidden = data.is_binary || data.too_large;
      text("fileName", path);
      text("fileInfo", [`Вход ${workerName(reply.worker)}`, `Ответил ${workerName(reply.executor || reply.worker)}`, `${data.size_bytes} Б`,
        data.hash ? `SHA-256 ${data.hash}` : ""].filter(Boolean).join(" / "));
      if (!byId("file").hidden) {
        applying = true;
        const language = monaco.languages.getLanguages().some(item => item.id === data.language) ? data.language : "plaintext";
        monaco.editor.setModelLanguage(editor.getModel(), language);
        editor.setValue(file.text);
        file.text = editor.getValue();
        if (!draft || draft.text === data.content) file.original = file.text;
        applying = false;
        editor.layout();
      }
      text("fileStatus", file.stale ? "Файл изменился на диске. Черновик сохранён в редакторе."
        : file.binary ? "Двоичный файл." : file.tooLarge ? "Файл слишком большой для редактора."
        : hasDraft() ? "Есть несохранённые правки." : canEdit() ? "" : "Текущий статус Run разрешает только чтение.");
      updateButtons();
    } catch (error) {
      if (revision === fileRevision) text("fileMessage", error.message);
    }
  }

  async function saveFile() {
    if (!canEdit() || !hasDraft() || file.stale || file.saving) return;
    const current = file;
    const content = current.text;
    const key = draftKey(current.runId, current.path);
    current.saving = true;
    updateButtons();
    text("fileStatus", "Сохраняем на владельце…");
    try {
      const reply = await ingress(runPath("file"), "PUT", {content, base_hash: current.hash},
        {worker: worker(), file: current.path, trace: true, withReply: true});
      current.hash = reply.data.hash;
      current.original = content;
      if (current.text === current.original) drafts.delete(key);
      else drafts.set(key, current);
      if (file === current) {
        text("fileInfo", `Вход ${workerName(reply.worker)} / Записал ${workerName(reply.executor || reply.worker)} / SHA-256 ${current.hash}`);
        text("fileStatus", current.text === content ? "Файл сохранён." : "Версия сохранена. Есть новые несохранённые правки.");
      }
    } catch (error) {
      if (file === current) text("fileStatus", error.message);
    } finally {
      current.saving = false;
      updateButtons();
    }
  }

  function update(next, visible) {
    if (run?.id !== next?.id) {
      fileRevision++;
      folders.clear();
      expanded.clear();
      stamp = null;
      openedPath = null;
      file = null;
      renderTree();
      byId("fileView").hidden = true;
      byId("fileMessage").hidden = false;
      text("fileMessage", "Выберите файл в дереве.");
    }
    run = next;
    text("fileOwner", run?.worker_id ? `Владелец ${workerName(run.worker_id)} / назначение ${run.assignment_version}` : "");
    byId("refreshTree").disabled = !run?.workspace_ready_hash;
    updateButtons();
    if (!run?.workspace_ready_hash) {
      text("treeStatus", "Рабочий каталог ещё готовится.");
      return;
    }
    const currentStamp = [run.id, run.status, run.current_node_id, worker()].join("/");
    if (visible && !refreshing && (stamp !== currentStamp || !folders.has(""))) {
      stamp = currentStamp;
      refreshTree();
    }
  }

  byId("refreshTree").onclick = refreshTree;
  byId("saveFile").onclick = saveFile;
  byId("reloadFile").onclick = () => openedPath && openFile(openedPath);
  byId("discardFile").onclick = () => openedPath && openFile(openedPath, true);
  return {update, refreshTree};
}
