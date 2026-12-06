const assert = require("node:assert/strict");
const {execFileSync} = require("node:child_process");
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

function labSql(query) {
  const [java, ...args] = JSON.parse(process.env.LAB_TEST_SQL_COMMAND);
  execFileSync(java, args, {input: query, timeout: 8000});
}

async function checkGateRaceJournal(page, runId, gateId) {
  const trace = await page.request.get(`${root}/lab/runs/${runId}/trace`);
  assert.equal(trace.status(), 200);
  const accepted = (await trace.json()).filter(event => event.event === "run_gate_request.insert" && event.gate_id === gateId);
  assert.equal(accepted.length, 1, "Only one decision for this Gate was inserted");

  await tab(page, "PostgreSQL").click();
  await page.locator("#dbScope").selectOption("run");
  const receipt = page.locator(`button[data-key="${accepted[0].seq}"]`);
  const frame = page.locator("#dbFeed .db-transaction").filter({has: receipt});
  await frame.waitFor({state: "visible"});
  assert.equal(await frame.count(), 1);
  assert.deepEqual((await frame.locator(".feed-title").allTextContents()).sort(), ["run_gate_request", "runs"]);
  const badge = frame.locator('.db-transaction-heading .db-lock-badge[data-long="true"]');
  await badge.waitFor({state: "visible"});
  assert.match(await badge.textContent(), /Пессимистическая блокировка .*мс/);

  await frame.locator(receipt).click();
  for (const target of [`runs [${runId}]`, `gate_instances [${gateId}]`]) {
    const lock = page.locator("#dbLocks li").filter({hasText: target});
    await lock.locator('.db-lock-badge[data-long="true"]').waitFor({state: "visible"});
    assert.match(await lock.textContent(), /PESSIMISTIC_WRITE/);
  }
  await tab(page, "Run").click();
}

async function raceGateDecisions(page) {
  const runId = await page.locator("#selected").inputValue();
  const reworkWorker = "dc1/run-1";
  const approvalWorker = "dc1/run-0";
  await page.locator("#gateIngress").selectOption(reworkWorker);
  // The receipt INSERT runs after Rework has taken the Run and Gate row locks.
  labSql(`
    CREATE FUNCTION lab_test_hold_rework() RETURNS trigger LANGUAGE plpgsql AS $$
    DECLARE
        started timestamptz := clock_timestamp();
    BEGIN
        LOOP
            PERFORM pg_stat_clear_snapshot();
            EXIT WHEN EXISTS (
                SELECT FROM pg_stat_activity contender
                WHERE contender.datname=current_database() AND contender.application_name='${approvalWorker}'
                  AND contender.wait_event IN ('transactionid', 'tuple')
                  AND pg_backend_pid()=ANY(pg_blocking_pids(contender.pid))
            );
            IF clock_timestamp() >= started + interval '2 seconds' THEN
                RAISE EXCEPTION 'Approve did not wait for the Rework transaction';
            END IF;
            PERFORM pg_sleep(0.02);
        END LOOP;
        PERFORM pg_sleep_until(started + interval '1100 milliseconds');
        RETURN NEW;
    END;
    $$;
    CREATE TRIGGER lab_test_hold_rework BEFORE INSERT ON run_gate_request FOR EACH ROW
        WHEN (NEW.action='REWORK' AND NEW.ingress_worker='${reworkWorker}')
        EXECUTE FUNCTION lab_test_hold_rework();
  `);
  try {
    const [rework] = await Promise.all([
      page.waitForRequest(request => request.url() === root + "/lab/request" && request.method() === "POST"
        && request.postDataJSON().path.endsWith("/request-rework")),
      page.locator("#rework").click(),
    ]);
    const input = rework.postDataJSON();
    assert.equal(input.worker, reworkWorker);
    labSql(`
      DO $$
      DECLARE
          deadline timestamptz := clock_timestamp() + interval '2 seconds';
      BEGIN
          LOOP
              PERFORM pg_stat_clear_snapshot();
              EXIT WHEN EXISTS (
                  SELECT FROM pg_stat_activity
                  WHERE datname=current_database() AND application_name='${reworkWorker}'
                    AND state='active' AND query LIKE '%INSERT INTO run_gate_request%'
              );
              IF clock_timestamp() >= deadline THEN
                  RAISE EXCEPTION 'Rework did not reach the receipt trigger';
              END IF;
              PERFORM pg_sleep(0.02);
          END LOOP;
      END;
      $$;
    `);
    const approval = await page.request.post(root + "/lab/request", {data: {
      worker: approvalWorker, method: "POST", path: input.path.replace(/request-rework$/, "approve"),
      key: crypto.randomUUID(), body: {expected_gate_version: input.body.expected_gate_version, comment: "Concurrent approval"},
    }});
    assert.deepEqual([(await rework.response())?.status(), approval.status()], [202, 409], "Rework wins the Gate race");
    const gateId = input.path.split("/")[3];
    await checkGateRaceJournal(page, runId, gateId);
  } finally {
    labSql("DROP TRIGGER lab_test_hold_rework ON run_gate_request; DROP FUNCTION lab_test_hold_rework()");
  }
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
    const workerRequests = [];
    page.on("request", request => {
      if (request.url() !== root + "/lab/request" || request.method() !== "POST") return;
      const body = request.postDataJSON();
      if (body.path.startsWith("/api/runtime/server-state") || body.path.startsWith("/api/runtime/acp/processes")) workerRequests.push(body);
    });
    await page.locator("#ingress").selectOption("dc1/run-1");
    await tab(page, "Воркеры").click();
    for (const worker of ["dc1/run-0", "dc1/run-1"]) {
      await page.locator(`[data-testid="worker-state-tab"][data-worker-id="${worker}"]`).click();
      await waitFor(page, "#workerIdentity", worker);
      await waitFor(page, "#workerSettings", "Настройки:");
      await waitFor(page, "#workerStateStatus", "Данные worker");
      await page.waitForFunction(() => document.getElementById("workerProcesses").querySelector("pre"));
      await page.setViewportSize({width: 320, height: 844});
      assert.ok(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth), "Worker tab overflows");
      await page.setViewportSize({width: 1280, height: 900});
      for (const path of ["/api/runtime/server-state/live", "/api/runtime/server-state/metrics", "/api/runtime/acp/processes", "/api/runtime/server-state/log"]) {
        assert.ok(workerRequests.some(request => request.worker === "dc1/run-1"
          && request.path === path && request.query.worker_id === worker), path + " addresses " + worker);
      }
    }
    await tab(page, "Запуск").click();
    const largePendingBytes = await page.evaluate(async () => {
      const storage = await import("/lab-operation-pending.js");
      const content = "x".repeat(6 * 1024 * 1024);
      await storage.writePending([["large-command", {key: crypto.randomUUID(), createdAt: Date.now(),
        input: {method: "POST", path: "/api/runs", body: {user_files: [{name: "large.txt", content_base64: content}]}}}]]);
      const restored = await storage.readPending();
      const length = restored[0][1].input.body.user_files[0].content_base64.length;
      await storage.writePending([]);
      return length;
    });
    assert.equal(largePendingBytes, 6 * 1024 * 1024);
    let droppedResolve;
    const dropped = new Promise(resolve => { droppedResolve = resolve; });
    let dropNextCreate = true;
    await page.route(root + "/lab/request", async route => {
      const input = route.request().postDataJSON();
      if (dropNextCreate && input.method === "POST" && /^\/api\/projects\/[^/]+\/runs$/.test(input.path)) {
        dropNextCreate = false;
        await route.fetch(); // The real server commits before its response is discarded.
        await route.abort("connectionreset");
        droppedResolve(input);
      } else await route.continue();
    });
    await page.locator('[data-preset="command"]').click();
    await page.locator("#create").click();
    const originalCommand = await dropped;
    await page.unroute(root + "/lab/request");
    await page.locator("#noticeRetry").waitFor({state: "visible"});
    await page.reload();
    await page.waitForFunction(() => document.getElementById("ingress").options.length === 2);
    await page.locator("#ingress").selectOption("dc1/run-0");
    const retried = page.waitForRequest(request => request.url() === root + "/lab/request"
      && request.postDataJSON().key === originalCommand.key);
    await page.locator("#noticeRetry").click();
    const repeat = (await retried).postDataJSON();
    assert.deepEqual(repeat.body, originalCommand.body);
    assert.equal(repeat.path, originalCommand.path);
    assert.equal(repeat.worker, "dc1/run-0");
    await page.locator("#noticeRetry").waitFor({state: "hidden"});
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
    await raceGateDecisions(page);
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
    for (const name of ["Запуск", "Run", "Пул", "Воркеры", "Запросы", "PostgreSQL"]) {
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
  console.error(error.stack || error.message);
  process.exitCode = 1;
});
