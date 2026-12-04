const assert = require("node:assert/strict");
const path = require("node:path");
const crypto = require("node:crypto");

const e2e = path.resolve(__dirname, "../../../../../e2e");
const { chromium } = require(require.resolve("playwright", {paths: [e2e]}));
const root = process.argv[2];
const input = Buffer.from("# Проверка\nПустая строка и UTF-8.\n\n");
const digest = crypto.createHash("sha256").update(input).digest("hex");
const smokeDigest = crypto.createHash("sha256").update("run-worker-lab\n").digest("hex");
const workspaceEdit = "Edited through the second worker.";

async function waitFor(page, selector, text) {
  await page.waitForFunction(({selector, text}) => {
    const target = document.querySelector(selector);
    return target && !target.closest("[hidden]") && target.textContent.includes(text);
  }, {selector, text});
}

async function waitGate(page, kind, previous = "") {
  const match = await page.waitForFunction(({kind, previous}) => {
    const gate = document.querySelector("#gateBox");
    const info = document.querySelector("#version").textContent;
    const value = document.querySelector("#answer").textContent;
    const state = document.querySelector("#runState").textContent;
    if (/^(FAILED|CRASHED|PUBLISH_FAILED|CANCELLED)/.test(state)) return {error: state};
    if (!gate.hidden && value === kind && info !== previous) return {info};
  }, {kind, previous}, {timeout: 200000});
  const result = await match.jsonValue();
  assert.ok(!result.error, result.error);
  return result.info;
}

function tab(page, name) {
  return page.getByRole("tab", {name, exact: true});
}

async function waitEditor(page, host, text) {
  await page.waitForFunction(({host, text}) => {
    const editor = globalThis.monaco?.editor.getEditors().find(candidate => candidate.getContainerDomNode().id === host);
    return editor?.getValue().includes(text) && document.getElementById(host).getClientRects().length;
  }, {host, text});
}

async function appendEditor(page, host, text) {
  await page.evaluate(({host, text}) => {
    const editor = globalThis.monaco.editor.getEditors().find(candidate => candidate.getContainerDomNode().id === host);
    const model = editor.getModel();
    model.applyEdits([{range: model.getFullModelRange(), text: model.getValue() + text}]);
  }, {host, text});
}

async function openFile(page, path) {
  const parts = path.split("/");
  for (let index = 1; index < parts.length; index++) {
    const folder = page.locator(`#fileTree [data-tree-path="${parts.slice(0, index).join("/")}"]`);
    if (await folder.getAttribute("aria-expanded") !== "true") await folder.click();
  }
  await page.locator(`#fileTree [data-tree-path="${path}"]`).click();
}

(async () => {
  const browser = await chromium.launch({headless: true});
  try {
    const page = await browser.newPage({viewport: {width: 1280, height: 900}});
    const errors = [];
    page.on("pageerror", error => errors.push(error.message));
    page.setDefaultTimeout(15000);
    await page.goto(root);
    await page.waitForFunction(() => document.querySelector("#ingress").options.length === 2);
    await tab(page, "Запуск").focus();
    await page.keyboard.press("ArrowRight");
    assert.equal(await tab(page, "Run").getAttribute("aria-selected"), "true");
    await page.keyboard.press("ArrowLeft");
    for (const id of ["ingress", "gateIngress", "fileIngress", "target"]) {
      assert.deepEqual(await page.locator(`#${id} option`).allTextContents(), ["worker1", "worker2"]);
    }
    await page.locator('[data-preset="command"]').click();
    await page.locator("#create").click();
    await waitFor(page, "#runState", "COMPLETED / terminal");
    const previousRun = await page.locator("#selected").inputValue();
    await tab(page, "PostgreSQL").click();
    await page.locator("#dbFeed button").first().waitFor();
    page.once("dialog", dialog => dialog.dismiss());
    await page.locator("#resetLab").click();
    assert.equal(await page.locator("#selected").inputValue(), previousRun);
    page.once("dialog", dialog => dialog.accept());
    await page.locator("#resetLab").click();
    await waitFor(page, "#notice", "Очистка завершена. Удалено Run — 1.");
    await waitFor(page, "#dbEmpty", "В ленте пока нет записей.");
    assert.equal(await page.locator("#selected").inputValue(), "");
    assert.ok(!new URL(page.url()).searchParams.has("run"));
    await tab(page, "Запросы").click();
    await waitFor(page, "#requestEmpty", "После команды здесь появится её трасса.");
    await tab(page, "Запуск").click();
    await page.locator("#ingress").selectOption({label: "worker2"});

    await page.locator('[data-preset="command"]').click();
    const [selectedPresetBackground, otherPresetBackground] = await page.locator("[data-preset]").evaluateAll(presets =>
      presets.map(preset => getComputedStyle(preset).backgroundColor));
    assert.notEqual(selectedPresetBackground, otherPresetBackground, "The selected preset stays highlighted under the pointer");
    await page.locator("#create").click();
    await waitFor(page, "#runState", "COMPLETED / terminal");
    assert.equal(await tab(page, "Run").getAttribute("aria-selected"), "true");
    const commandRun = await page.locator("#selected").inputValue();
    await openFile(page, "app/src/smoke-check.txt");
    await waitEditor(page, "file", `verified ${smokeDigest}`);
    assert.ok(await page.locator("#saveFile").isDisabled());
    await page.locator("#noticeTrace").click();
    await waitFor(page, "#requestStages", "Вход worker2");
    await waitFor(page, "#requestStages", "HTTP выполнил worker1");
    await tab(page, "Пул").click();
    await waitFor(page, "#poolMeters", "занято");
    assert.equal(await page.getByRole("meter").count(), 2);
    assert.deepEqual(await page.locator("#poolMeters .meter-worker").allTextContents(), ["worker1", "worker2"]);
    assert.deepEqual(await page.locator("#workers tr td:first-child").allTextContents(), ["worker1", "worker2"]);

    await page.getByRole("tab", {name: "Запуск"}).click();
    await page.locator("#ingress").selectOption({label: "worker1"});
    await page.locator('[data-preset="qwen"]').click();
    await page.locator("#yamlBox summary").click();
    await waitEditor(page, "yaml", "needs_clarification");
    await appendEditor(page, "yaml", "\n# Saved through Monaco\n");
    await page.locator("#loadYaml").click();
    await page.waitForFunction(() => document.getElementById("flow").value.startsWith("run-worker-lab-runtime@"));
    await page.locator("#publish").selectOption("branch");
    await page.locator("#create").click();

    await waitGate(page, "Ответить");
    await waitFor(page, "#runState", "владелец worker1");
    await waitFor(page, "#gateOwner", "Владелец worker1 / назначение");
    await page.locator("#gateIngress").selectOption({label: "worker2"});
    await page.locator("#draft").fill("Проверь пустую строку и точные UTF-8 байты.");
    await page.locator("#answer").click();
    await waitFor(page, "#notice", "Команду принял worker2");
    await waitGate(page, "Передать файл");
    await page.locator("#inputFile").setInputFiles({name: "requirements.md", mimeType: "text/markdown", buffer: input});
    await page.locator("#answer").click();
    const firstApproval = await waitGate(page, "Одобрить");
    // Check the acceptance before later row changes push it out of the recent feed.
    await tab(page, "PostgreSQL").click();
    await page.locator("#dbScope").selectOption("run");
    const acceptance = page.locator("#dbFeed .db-transaction").filter({hasText: "run_input_blob"});
    await acceptance.waitFor({state: "visible"});
    assert.deepEqual(new Set(await acceptance.locator(".feed-title").allTextContents()),
      new Set(["run_gate_request", "run_input_blob", "runs"]));
    assert.match(await acceptance.locator(".db-transaction-heading").textContent(), /Транзакция \d+.*Пессимистическая блокировка/);
    await acceptance.getByRole("button", {name: /run_input_blob/}).click();
    await waitFor(page, "#dbLocks", "gate_instances");
    assert.equal(await page.locator("#dbTransaction").textContent(), `Транзакция ${await acceptance.getAttribute("data-transaction")}`);
    await tab(page, "Run").click();
    await page.locator("#fileIngress").selectOption({label: "worker2"});
    await waitFor(page, "#fileOwner", "Владелец worker1 / назначение");
    await openFile(page, "app/README.md");
    await waitEditor(page, "file", "Base fixture for app");
    await appendEditor(page, "file", workspaceEdit + "\n");
    await page.locator("#saveFile").click();
    await waitFor(page, "#fileStatus", "Файл сохранён.");
    await waitFor(page, "#fileInfo", "Вход worker2 / Записал worker1");
    await page.locator("#reloadFile").click();
    await waitEditor(page, "file", workspaceEdit);
    await page.locator("#draft").fill("Set the second line to revision=2.");
    await page.locator("#rework").click();
    await waitGate(page, "Одобрить", firstApproval);
    await page.locator("#draft").fill("Digest confirmed.");
    await page.locator("#answer").click();
    await waitFor(page, "#runState", "COMPLETED / terminal");

    await page.locator("#refreshTree").click();
    await openFile(page, "app/src/result.txt");
    await waitEditor(page, "file", `requirements-sha256=${digest}\nrevision=2`);
    const qwenRun = await page.locator("#selected").inputValue();
    await tab(page, "Запросы").click();
    await page.locator("#traceFilter").selectOption("run");
    await page.locator("#requestFeed button").filter({hasText: "/submit-input"}).click();
    await waitFor(page, "#requestStages", "APPLIED / принял worker2");
    await waitFor(page, "#requestStages", "Владелец Run worker1");
    await page.locator("#requestRun").click();
    assert.equal(await tab(page, "PostgreSQL").getAttribute("aria-selected"), "true");
    await page.locator("#dbScope").selectOption("run");
    await waitFor(page, "#dbFeed", "run_gate_request");
    await page.locator("#dbFeed button").filter({hasText: "run_effect"}).first().click();
    await waitFor(page, "#rowDiff", "После записи");
    await page.locator("#table").selectOption("runs");
    await waitFor(page, '#details th[data-new-column="true"]', "+worker_id");
    const columnColors = await page.locator("#details thead th").evaluateAll(columns =>
      [columns[0], columns.find(column => column.getAttribute("aria-label") === "worker_id, новая колонка")]
        .map(column => getComputedStyle(column).backgroundColor));
    assert.notEqual(columnColors[0], columnColors[1]);
    const existingTableColor = await page.locator("#details").evaluate(table => getComputedStyle(table).backgroundColor);
    await page.locator("#table").selectOption("run_input_blob");
    await waitFor(page, "#details tbody", digest);
    assert.equal(await page.locator("#table option:checked").textContent(), "+ run_input_blob");
    assert.notEqual(await page.locator("#details").evaluate(table => getComputedStyle(table).backgroundColor), existingTableColor);
    await page.locator("#table").selectOption("run_effect");
    await waitFor(page, "#details", "observed_sha");
    await page.locator("#table").selectOption("run_gate_request");
    await waitFor(page, "#details", "worker2");
    const ready = await page.locator("#events option").evaluateAll(options =>
      options.find(option => option.textContent.includes("workspace_ready") && !option.textContent.includes("rejected"))?.value);
    assert.ok(ready, "Workspace readiness trace is available");
    await page.locator("#events").selectOption(ready);
    await waitFor(page, "#condition", "assignment_version=1");
    const changed = await page.locator("#events option").evaluateAll(options =>
      options.find(option => option.textContent.includes("runs.update"))?.value);
    assert.ok(changed, "Run before-and-after trace is available");
    await page.locator("#events").selectOption(changed);
    const changedRow = page.locator('#rowDiff tr[data-change="changed"]').first();
    await changedRow.waitFor({state: "visible"});
    const backgrounds = await changedRow.locator("td").evaluateAll(cells => cells.map(cell => getComputedStyle(cell).backgroundColor));
    assert.equal(backgrounds.length, 2);
    assert.notEqual(backgrounds[0], backgrounds[1]);

    await tab(page, "Пул").click();
    await page.getByText("Управление процессом и барьерами", {exact: true}).click();
    await page.locator("#target").selectOption({label: "worker2"});
    await waitFor(page, ".barrier-help", "чтобы продолжить исполнение");
    await page.locator("#point").selectOption("BEFORE_READY");
    await waitFor(page, "#barrierPointHelp", "готовности workspace");
    await page.locator("#arm").click();
    await waitFor(page, "#barrierStatus", "Поставлен");
    await page.locator("#release").click();
    await waitFor(page, "#barrierStatus", "Снят");
    await page.locator("#stop").click();
    await waitFor(page, "#workers", "Остановлен");
    await page.locator("#start").click();
    await page.waitForFunction(() => [...document.querySelectorAll("#workers tr")].every(row => row.textContent.includes("READY")));

    await tab(page, "Запуск").click();
    await page.locator("#ingress").selectOption({label: "worker2"});
    await page.locator('[data-preset="jenkins"]').click();
    await page.locator("#create").click();
    await waitFor(page, "#runState", "владелец worker1");
    await waitFor(page, "#jenkinsState", "WAITING");
    await page.locator("#gateIngress").selectOption({label: "worker2"});
    const firstExecution = await page.locator("#jenkinsBox").getAttribute("data-execution-id");
    assert.ok(firstExecution);
    await page.getByRole("button", {name: "Отправить FAILURE"}).click();
    await waitFor(page, "#notice", "Callback FAILURE принял worker2");
    await page.waitForFunction(previous => {
      const box = document.querySelector("#jenkinsBox");
      return !box.hidden && box.dataset.executionId !== previous
        && document.querySelector("#jenkinsState").textContent.includes("WAITING");
    }, firstExecution);
    await page.getByRole("button", {name: "Отправить SUCCESS"}).click();
    await waitFor(page, "#runState", "COMPLETED / terminal");
    const jenkinsRun = await page.locator("#selected").inputValue();
    await page.locator("#noticeTrace").click();
    await waitFor(page, "#requestStages", "Вход worker2");
    await waitFor(page, "#requestStages", "Владелец Run worker1");

    await page.setViewportSize({width: 390, height: 844});
    for (const name of ["Запуск", "Run", "Пул", "Запросы", "PostgreSQL"]) {
      await tab(page, name).click();
      assert.ok(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth), `Overflow in ${name}`);
    }
    assert.deepEqual(errors, []);
    console.log(JSON.stringify({run_id: qwenRun, sha256: digest, workspace_edit: workspaceEdit,
      command_run_id: commandRun, command_sha256: smokeDigest, jenkins_run_id: jenkinsRun}));
  } finally {
    await browser.close();
  }
})().catch(error => {
  console.error(error.message);
  process.exitCode = 1;
});
