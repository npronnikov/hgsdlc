# Показ `.hgsdlc` + подсветка produced_artifacts Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Показать `.hgsdlc` в code/gate представлениях (скрытие — через `.gitignore`, `.git` всегда скрыт) и подсветить бейджем файлы, объявленные во flow как `produced_artifacts`, не меняя commit-поведение.

**Architecture:** Backend вычисляет для run объединение объявленных `produced_artifacts`-путей и проставляет флаг `produced` в DTO списка изменений (`RunGitReviewCore`) и дерева кода (`RunCodeViewService`); оба сервиса перестают хардкодом скрывать `.hgsdlc` (скрытие идёт по `.gitignore`, `.git` всегда). Commit-эксклюзия `.hgsdlc` остаётся нетронутой. Frontend рендерит `.hgsdlc` (приходит из backend) и рисует бейдж на `produced`-записях.

**Tech Stack:** Spring Boot / Java 21 (H2 в тестах), React + Vite (Vitest).

## Global Constraints

- **display ≠ commit:** менять ТОЛЬКО отображение. Commit-эксклюзия `.hgsdlc` (`:(top,exclude).hgsdlc/**`) НЕ трогается в `RunBranchSyncService:83`, `CheckpointService:157`, `GateApproveCommitService:44`, `RunPublishService:218`.
- Скрытие в отображении: то, что заигнорено `.gitignore` (git `--exclude-standard` / `check-ignore`); `.git` скрыт всегда; `.hgsdlc` больше НЕ хардкодится как hidden.
- Подсветка: флаг `produced = true`, если путь входит в объединение объявленных `NodeModel.producedArtifacts` путей flow данного run. Только бейдж, без фильтрации/группировки.
- Источник артефактов: `NodeModel.producedArtifacts` (`List<PathRequirement>`), резолв путей — `ArtifactPathResolver`.
- Архитектурные правила (ArchUnit `ArchitectureTest`): `domain` без Spring/Jackson; `application` без adapters/jakarta.persistence/spring.web; `adapters.rest` без `adapters.persistence`.
- Backend-тесты: `@SpringBootTest` + H2 (профиль test). Frontend component-тесты: Vitest, файлы `*.test.jsx` (только `.jsx` подхватываются).

---

### Task 1: Backend — объединение produced-путей для run

Deliverable: сервис, возвращающий `Set<String>` workspace-относительных путей, объявленных как `produced_artifacts` по всем нодам flow данного run.

**Files:**
- Create: `backend/src/main/java/ru/hgd/sdlc/application/execution/support/ProducedArtifactPaths.java`
- Test: `backend/src/test/java/ru/hgd/sdlc/application/execution/support/ProducedArtifactPathsTest.java`

**Interfaces:**
- Produces: `ProducedArtifactPaths` (Spring `@Component`) с методом `Set<String> declaredForRun(RunEntity run)` — объединение объявленных produced-путей (нормализованных, workspace-относительных, разделитель `/`).

- [ ] **Step 1: Discovery — как из run получить FlowModel/ноды и как резолвятся produced-пути**

Прочитать: как другие сервисы получают модель flow для run (напр. через сервис, отдающий `FlowModel`/список `NodeModel` по `run`); `PathRequirement` (поля `path`/`scope`/`required`); `ArtifactPathResolver.resolveProducedArtifactPath(...)` и `RunWorkspacePaths` — чтобы понять, как `scope=project` (workspace-корень) и `scope=run` (под `.hgsdlc/nodes/...`) отображаются в workspace-относительные пути. Зафиксировать выбранный способ построения множества (для `scope=project` — сам объявленный `path`; для `scope=run` — резолв под `.hgsdlc/...`, если этот путь вообще виден). Записать кратко в шапку `ProducedArtifactPaths.java` комментарием.

- [ ] **Step 2: Написать падающий тест `ProducedArtifactPathsTest`**

```java
// Флоу с двумя нодами: node A produced [src/demo/Sample.java (project)],
// node B produced [docs/notes.md (project)] → union = {"src/demo/Sample.java","docs/notes.md"}.
@Test
void declaredForRun_unionsProducedPathsAcrossNodes() {
    RunEntity run = /* сид run с flow, объявляющим produced в 2 нодах — см. существующие тест-хелперы */;
    Set<String> paths = producedArtifactPaths.declaredForRun(run);
    assertThat(paths).contains("src/demo/Sample.java", "docs/notes.md");
}
```
Точный способ сида run+flow — по образцу существующих тестов исполнения (найти в `backend/src/test/.../execution/`).

- [ ] **Step 3: Запустить тест — убедиться, что падает**

Run: `cd backend && ./gradlew test --tests "ru.hgd.sdlc.application.execution.support.ProducedArtifactPathsTest"`
Expected: FAIL (класс/метод не существует).

- [ ] **Step 4: Реализовать `ProducedArtifactPaths.declaredForRun`**

Получить FlowModel/ноды для run, пройти `node.getProducedArtifacts()` (`List<PathRequirement>`), для каждого построить workspace-относительный путь (по решению из Step 1), собрать в `Set<String>` с нормализацией (`replace('\\','/')`, без ведущего `./`). Соблюсти слоёвые правила (только `application`).

- [ ] **Step 5: Запустить тест — убедиться, что проходит**

Run: `cd backend && ./gradlew test --tests "ru.hgd.sdlc.application.execution.support.ProducedArtifactPathsTest"`
Expected: PASS.

- [ ] **Step 6: Commit**

```bash
git add backend/src/main/java/ru/hgd/sdlc/application/execution/support/ProducedArtifactPaths.java backend/src/test/java/ru/hgd/sdlc/application/execution/support/ProducedArtifactPathsTest.java
git commit -m "feat(gate): compute union of declared produced_artifacts paths per run"
```

---

### Task 2: Backend — changes гейта: показать `.hgsdlc` + флаг `produced`

Deliverable: `RunGitReviewCore` не скрывает `.hgsdlc`; `GitChangeEntry` получает поле `produced`; REST-ответ changes несёт этот флаг.

**Files:**
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/result/GitChangeEntry.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunGitReviewCore.java`
- Modify: REST-DTO, маппящий `GitChangeEntry` в ответ `GET /api/gates/{gateId}/changes` / `/api/runs/.../changes` (найти по `GitChangeEntry` в `adapters/rest/runtime`)
- Test: `backend/src/test/java/ru/hgd/sdlc/application/execution/service/RunGitReviewCoreTest.java` (создать или дополнить)

**Interfaces:**
- Consumes: `ProducedArtifactPaths.declaredForRun(run)` (Task 1).
- Produces: `GitChangeEntry(path, status, added, removed, binary, produced)` — новое поле `boolean produced`.

- [ ] **Step 1: Написать падающий тест**

Тест на `listChanges`: (a) файл `.hgsdlc/nodes/x/step-summary.json` больше НЕ исключается (появляется в списке); (b) запись, чей путь входит в produced-объединение, имеет `produced=true`, прочие — `false`. Использовать реальный git-workspace-хелпер, как в существующих тестах RunGitReviewCore (найти образец).

- [ ] **Step 2: Запустить — убедиться, что падает**

Run: `cd backend && ./gradlew test --tests "ru.hgd.sdlc.application.execution.service.RunGitReviewCoreTest"`
Expected: FAIL.

- [ ] **Step 3: Расширить `GitChangeEntry` полем `produced`**

```java
public record GitChangeEntry(
        String path,
        String status,
        int added,
        int removed,
        boolean binary,
        boolean produced
) {}
```

- [ ] **Step 4: Обновить `RunGitReviewCore`**

- Убрать `.hgsdlc` из `isRuntimeInternalPath` (перестать фильтровать `.hgsdlc`/`.hgsdlc/**`). Оставить прочую логику фильтра, если она про другое (проверить содержимое метода — если он ТОЛЬКО про `.hgsdlc`, убрать его вызов в `listChanges`).
- Внедрить `ProducedArtifactPaths`; в каждом месте создания `GitChangeEntry` (строки ~183, ~204, ~235) проставлять `produced = producedSet.contains(normalizedPath)`, где `producedSet` посчитан один раз на вызов `listChanges`.
- `excludedAgentPrefix`/`isAgentWorkspacePath` не трогать.

- [ ] **Step 5: Обновить REST-DTO changes**

Добавить поле `produced` в record ответа (JSON `produced`) там, где `GitChangeEntry` маппится в REST (в `adapters/rest/runtime`). Обновить все конструкторы `new GitChangeEntry(...)` в тестах/коде под новую сигнатуру.

- [ ] **Step 6: Запустить тест + затронутые — убедиться, что проходят**

Run: `cd backend && ./gradlew test --tests "ru.hgd.sdlc.application.execution.service.RunGitReviewCoreTest"`
Expected: PASS. Прогнать также контрактные тесты runtime, если сигнатура DTO менялась.

- [ ] **Step 7: Commit**

```bash
git add backend/src/main/java/ru/hgd/sdlc/application/execution/result/GitChangeEntry.java backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunGitReviewCore.java backend/src/main/java/ru/hgd/sdlc/adapters/rest/runtime/ backend/src/test/java/ru/hgd/sdlc/application/execution/service/RunGitReviewCoreTest.java
git commit -m "feat(gate): show .hgsdlc in changes + mark produced_artifacts"
```

---

### Task 3: Backend — дерево кода: `.gitignore`-скрытие + флаг `produced`

Deliverable: `RunCodeViewService` скрывает по `.gitignore` (не хардкодит `.hgsdlc`), всегда скрывает `.git`, и помечает узлы `produced`.

**Files:**
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunCodeViewService.java`
- Modify: REST/DTO узла дерева (поле `produced`) — найти по возвращаемому типу дерева в `RunCodeViewService`/его REST-контроллере
- Test: `backend/src/test/java/ru/hgd/sdlc/application/execution/service/RunCodeViewServiceTest.java` (создать или дополнить)

**Interfaces:**
- Consumes: `ProducedArtifactPaths.declaredForRun(run)` (Task 1).
- Produces: узел дерева с булевым `produced`.

- [ ] **Step 1: Написать падающий тест**

(a) `.hgsdlc` больше НЕ в `ALWAYS_HIDDEN` — путь под `.hgsdlc` присутствует в дереве, ЕСЛИ не заигнорен; (b) путь, добавленный в `.gitignore` тестового workspace, в дереве отсутствует; (c) `.git` отсутствует всегда; (d) узел produced-пути имеет `produced=true`. Использовать git-workspace-хелпер по образцу существующих тестов.

- [ ] **Step 2: Запустить — убедиться, что падает**

Run: `cd backend && ./gradlew test --tests "ru.hgd.sdlc.application.execution.service.RunCodeViewServiceTest"`
Expected: FAIL.

- [ ] **Step 3: Реализация**

- `ALWAYS_HIDDEN`: `Set.of(".git", ".hgsdlc")` → `Set.of(".git")`.
- Скрытие по `.gitignore`: при обходе дерева исключать git-игнорируемые пути. Реализовать через один вызов `git ls-files --others --exclude-standard --cached` (или `git check-ignore`) на построение дерева, чтобы не звать git на каждый файл. Точный механизм — по образцу того, как сервис уже вызывает git (`gitReviewCore`/`runGitQuery`). `.git` — всегда скрыт (не полагаться на `.gitignore`).
- Внедрить `ProducedArtifactPaths`; проставлять `produced` на узлах-файлах.

- [ ] **Step 4: Обновить DTO узла дерева + REST**

Добавить `produced` в узел дерева и его JSON.

- [ ] **Step 5: Запустить тест — убедиться, что проходит**

Run: `cd backend && ./gradlew test --tests "ru.hgd.sdlc.application.execution.service.RunCodeViewServiceTest"`
Expected: PASS.

- [ ] **Step 6: Commit**

```bash
git add backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunCodeViewService.java backend/src/test/java/ru/hgd/sdlc/application/execution/service/RunCodeViewServiceTest.java
git commit -m "feat(code): .gitignore-based hiding (show .hgsdlc) + mark produced_artifacts"
```

---

### Task 4: Backend — guard-тест: commit-эксклюзия `.hgsdlc` не изменилась

Deliverable: тест, фиксирующий, что approve/publish НЕ коммитят `.hgsdlc` (защита принципа display≠commit от регрессии при показе `.hgsdlc`).

**Files:**
- Test: `backend/src/test/java/ru/hgd/sdlc/application/execution/support/GateApproveCommitHgsdlcExclusionTest.java` (создать или дополнить существующий approve-тест)

**Interfaces:**
- Consumes: существующий approve-commit путь (`GateApproveCommitService`).

- [ ] **Step 1: Написать тест**

В workspace с файлом под `.hgsdlc/` и обычным изменённым файлом: после approve-commit `.hgsdlc`-файл НЕ в коммите (`git show --name-only HEAD` не содержит `.hgsdlc/...`), а обычный файл — в коммите. Использовать существующий approve-тест-хелпер как образец (найти текущие тесты `GateApproveCommitService`).

- [ ] **Step 2: Запустить — убедиться, что проходит (поведение уже корректное, тест его фиксирует)**

Run: `cd backend && ./gradlew test --tests "ru.hgd.sdlc.application.execution.support.GateApproveCommitHgsdlcExclusionTest"`
Expected: PASS (эксклюзия уже есть; тест — регресс-сеть).

- [ ] **Step 3: Commit**

```bash
git add backend/src/test/java/ru/hgd/sdlc/application/execution/support/GateApproveCommitHgsdlcExclusionTest.java
git commit -m "test(gate): guard .hgsdlc stays excluded from approve commit (display != commit)"
```

---

### Task 5: Frontend — бейдж produced + видимость `.hgsdlc`

Deliverable: общие компоненты списка файлов рисуют бейдж на `produced`-записях; `.hgsdlc` рендерится (приходит из backend).

**Files:**
- Modify: `frontend/src/components/run/gate/ChangedFilesList.jsx` (или актуальное имя списка изменений — найти в `components/run`)
- Modify: `frontend/src/components/run/**/CodeFileTree.jsx` (дерево кода)
- Test: `frontend/src/components/run/gate/ChangedFilesList.test.jsx` (создать или дополнить)

**Interfaces:**
- Consumes: записи изменений/узлы дерева с булевым `produced` (Tasks 2–3).

- [ ] **Step 1: Discovery — точные имена и пропсы компонентов списка**

Найти общий компонент(ы), рендерящий список изменений гейта и дерево кода (используются в `CodeChangesWorkbench`). Записать точные пути/пропсы (как приходит запись: `produced` поле).

- [ ] **Step 2: Написать падающий компонент-тест**

```jsx
// ChangedFilesList.test.jsx
it('рисует artifact-бейдж на produced-записях и не рисует на прочих', () => {
  render(<ChangedFilesList changes={[
    { path: 'src/demo/Sample.java', status: 'M', produced: true },
    { path: 'docs/other.md', status: 'M', produced: false },
  ]} /* прочие обязательные пропсы */ />);
  const artifactRow = screen.getByText('src/demo/Sample.java').closest(/* контейнер строки */);
  expect(within(artifactRow).getByText(/artifact/i)).toBeInTheDocument();
  const plainRow = screen.getByText('docs/other.md').closest(/* контейнер строки */);
  expect(within(plainRow).queryByText(/artifact/i)).toBeNull();
});
```
Точные пропсы/селекторы — из Step 1.

- [ ] **Step 3: Запустить — убедиться, что падает**

Run: `cd frontend && npx vitest run src/components/run/gate/ChangedFilesList.test.jsx`
Expected: FAIL.

- [ ] **Step 4: Реализовать бейдж**

В компоненте списка (и в узле дерева кода) при `entry.produced === true` рендерить небольшой AntD `<Tag>` («artifact») рядом с именем файла. `.hgsdlc` уже приходит из backend — никакого клиентского фильтра `.hgsdlc` быть не должно (проверить, что фронт нигде не отфильтровывает `.hgsdlc` сам; если есть — убрать).

- [ ] **Step 5: Запустить тест + полный фронт-набор**

Run: `cd frontend && npx vitest run src/components/run/gate/ChangedFilesList.test.jsx && npm test`
Expected: PASS; полный набор зелёный.

- [ ] **Step 6: Commit**

```bash
git add frontend/src/components/run/
git commit -m "feat(ui): artifact badge on produced_artifacts + render .hgsdlc"
```

---

## Self-Review

**Spec coverage:**
- Показ `.hgsdlc` в changes — Task 2. ✅ | в дереве кода — Task 3. ✅
- Скрытие по `.gitignore` + всегда `.git` — Task 3. ✅
- Флаг/подсветка produced — Task 1 (union) + Task 2/3 (flag) + Task 5 (badge). ✅
- display ≠ commit (эксклюзия не тронута) — Global Constraints + guard-тест Task 4. ✅
- Frontend бейдж в code+gate — Task 5 (общие компоненты). ✅
- YAGNI (без изменения commit, без фильтра) — соблюдено. ✅

**Placeholder scan:** Discovery-шаги (Task 1 Step 1 — резолв project/run scope; Task 3 Step 3 — git-ignore механизм; Task 5 Step 1 — имена компонентов) намеренны: точные имена тест-хелперов, REST-DTO и компонентов определяются на месте по образцу существующего кода, как в предыдущих планах этого репо. Известные сигнатуры (`GitChangeEntry`, `NodeModel.producedArtifacts: List<PathRequirement>`, `ArtifactPathResolver`) даны вербатим.

**Type consistency:** `ProducedArtifactPaths.declaredForRun(RunEntity) → Set<String>` определён в Task 1, потребляется в Task 2/3. `GitChangeEntry(..., boolean produced)` — новая сигнатура из Task 2, все конструкторы обновляются там же (Step 5). Поле `produced` (JSON `produced`) — единое имя в changes-DTO (Task 2), tree-DTO (Task 3), фронте (Task 5).
