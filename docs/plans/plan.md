# План реализации: focus_file_path для Human Gates

## Суть задачи

При открытии human_approval / human_input gate нужно автоматически выбирать
смысловой файл, а не просто первый из `git_changes`.

Подход: backend вычисляет `focus_file_path` на основе реестра артефактов
(`artifact_versions`), возвращает в `/api/gates/{gateId}/changes`, frontend
использует при инициализации `selectedPath`.

## Почему новый подход лучше старого (plan.md v1)

Старый план трассировал `pre_attempt_sha` через audit events — сложно, хрупко,
требует новых репозиторных методов. Новый подход: читаем `artifact_versions` для
рана, которые уже есть в БД, и матчим с `git_changes`. Одна зависимость, одна
точка логики.

---

## Таксономия файлов по смыслу

| ArtifactScope | ArtifactKind  | Пример пути                                    | Роль в гейте        |
|---------------|---------------|------------------------------------------------|---------------------|
| RUN           | PRODUCED      | `.hgsdlc/nodes/step-1/attempt-1/summary.md`    | approvable — читать первым в approval |
| RUN           | HUMAN_INPUT   | `.hgsdlc/input/form.md`                        | modifiable — редактировать в input |
| PROJECT       | PRODUCED      | `src/auth.py`, `README.md`                     | код проекта — смотреть после summary |
| RUN           | MUTATION      | любой мутированный run-файл                    | вторичный           |

---

## Приоритет focus-файла

### human_approval gate

```
1. RUN + PRODUCED артефакт, путь которого есть в git_changes
   (step summary, quality report — то, что AI произвёл для ревью)
2. Первый modified + non-binary файл из git_changes
   (ключевое изменение кода, не добавление/удаление)
3. git_changes[0]  ← текущий fallback
```

### human_input gate

```
1. Первый required=true артефакт из human_input_artifacts payload,
   чей workspace_path есть в git_changes
2. Первый любой артефакт из human_input_artifacts
3. git_changes[0]  ← fallback
```

---

## Шаги реализации

---

### Шаг 1 — Расширить API-контракт (сложность: low)

**Цель:** добавить канал передачи focus-файла в ответ `/gates/{gateId}/changes`.

**Файлы:**

`backend/src/main/java/ru/hgd/sdlc/application/execution/result/GateChangesResult.java`

```java
public record GateChangesResult(
    UUID gateId,
    UUID runId,
    String gateKind,
    String gateStatus,
    String statusLabel,
    List<GitChangeEntry> gitChanges,
    int filesChanged,
    int addedLines,
    int removedLines,
    String focusFilePath   // nullable — добавить последним
) {}
```

`backend/src/main/java/ru/hgd/sdlc/adapters/rest/runtime/RuntimeController.java`
— record `GateChangesResponse`, добавить поле:

```java
public record GateChangesResponse(
    @JsonProperty("gate_id")       UUID gateId,
    @JsonProperty("run_id")        UUID runId,
    @JsonProperty("gate_kind")     String gateKind,
    @JsonProperty("gate_status")   String gateStatus,
    @JsonProperty("status_label")  String statusLabel,
    @JsonProperty("git_changes")   List<GitChangeResponse> gitChanges,
    @JsonProperty("git_summary")   GitSummaryResponse gitSummary,
    @JsonProperty("focus_file_path") String focusFilePath  // nullable
) {}
```

`backend/src/main/java/ru/hgd/sdlc/adapters/rest/runtime/RuntimeRestMapper.java`
— метод `toGateChangesResponse`, пробросить поле:

```java
public RuntimeController.GateChangesResponse toGateChangesResponse(GateChangesResult result) {
    return new RuntimeController.GateChangesResponse(
        result.gateId(),
        result.runId(),
        result.gateKind(),
        result.gateStatus(),
        result.statusLabel(),
        result.gitChanges().stream()
            .map(item -> new RuntimeController.GitChangeResponse(
                item.path(), item.status(), item.added(), item.removed(), item.binary()))
            .toList(),
        new RuntimeController.GitSummaryResponse(
            result.filesChanged(), result.addedLines(),
            result.removedLines(), result.statusLabel()),
        result.focusFilePath()   // ← добавить
    );
}
```

**Проверка:** `cd backend && ./gradlew compileJava`

---

### Шаг 2 — Логика focus для human_approval в GitReviewService (сложность: medium)

**Цель:** выбрать RUN+PRODUCED артефакт как focus-файл для approval gate.

**Файл:** `backend/src/main/java/ru/hgd/sdlc/application/execution/service/GitReviewService.java`

**2а. Добавить зависимость** `ExecutionArtifactVersionRepository`:

```java
// поле
private final ExecutionArtifactVersionRepository artifactVersionRepository;

// в конструктор добавить параметр:
public GitReviewService(
    ExecutionRunRepository runRepository,
    ExecutionGateInstanceRepository gateInstanceRepository,
    ObjectMapper objectMapper,
    SettingsService settingsService,
    RunWorkspacePaths runWorkspacePaths,
    ProcessExecutionPort processExecutionPort,
    WorkspacePort workspacePort,
    ExecutionArtifactVersionRepository artifactVersionRepository  // ← добавить
) {
    ...
    this.artifactVersionRepository = artifactVersionRepository;
}
```

**2б. Обновить `collectGateChanges`** — вычислить и передать focusFilePath:

```java
public GateChangesResult collectGateChanges(UUID gateId, User user) {
    GateInstanceEntity gate = getGateEntity(gateId);
    RunEntity run = getRunEntity(gate.getRunId());
    FlowModel flowModel = parseFlowSnapshot(run);
    NodeModel node = requireNode(flowModel, gate.getNodeId());
    enforceGateRole(node, user);
    List<GitChangeEntry> changes = listGitChanges(run);
    String statusLabel = gate.getGateKind() == GateKind.HUMAN_INPUT
        ? "Awaiting input" : "Ready for review";
    int added = changes.stream().mapToInt(GitChangeEntry::added).sum();
    int removed = changes.stream().mapToInt(GitChangeEntry::removed).sum();
    String focusFilePath = resolveFocusFilePath(gate, run, changes); // ← добавить
    return new GateChangesResult(
        gate.getId(), run.getId(),
        gate.getGateKind().name().toLowerCase(Locale.ROOT),
        gate.getStatus().name().toLowerCase(Locale.ROOT),
        statusLabel, changes, changes.size(), added, removed,
        focusFilePath   // ← добавить
    );
}
```

**2в. Добавить helper `resolveFocusFilePath`:**

```java
private String resolveFocusFilePath(
    GateInstanceEntity gate, RunEntity run, List<GitChangeEntry> changes
) {
    if (changes.isEmpty()) return null;
    if (gate.getGateKind() == GateKind.HUMAN_APPROVAL) {
        return resolveApprovalFocus(run, changes);
    }
    if (gate.getGateKind() == GateKind.HUMAN_INPUT) {
        return resolveInputFocus(gate, changes);
    }
    return changes.get(0).path();
}
```

**2г. Для human_approval — `resolveApprovalFocus`:**

```java
private String resolveApprovalFocus(RunEntity run, List<GitChangeEntry> changes) {
    Path projectRoot = resolveProjectRoot(run);
    Set<String> changePaths = changes.stream()
        .map(GitChangeEntry::path)
        .collect(Collectors.toCollection(LinkedHashSet::new));

    // 1. RUN+PRODUCED артефакт (step summary, AI output) в пересечении с git_changes
    Optional<String> runScopeFocus = artifactVersionRepository
        .findByRunIdOrderByCreatedAtDesc(run.getId()).stream()
        .filter(a -> a.getScope() == ArtifactScope.RUN
                  && a.getKind() == ArtifactKind.PRODUCED)
        .map(a -> toRelativePathSafe(a.getPath(), projectRoot))
        .filter(Optional::isPresent).map(Optional::get)
        .filter(changePaths::contains)
        .findFirst();
    if (runScopeFocus.isPresent()) return runScopeFocus.get();

    // 2. Первый modified + non-binary файл
    return changes.stream()
        .filter(c -> "modified".equals(c.status()) && !c.binary())
        .map(GitChangeEntry::path)
        .findFirst()
        .orElse(changes.get(0).path());
}
```

**2д. Вспомогательный метод `toRelativePathSafe`:**

```java
private Optional<String> toRelativePathSafe(String absolutePath, Path projectRoot) {
    try {
        Path abs = Path.of(absolutePath).normalize();
        if (!abs.startsWith(projectRoot)) return Optional.empty();
        return Optional.of(
            projectRoot.relativize(abs).toString().replace('\\', '/'));
    } catch (Exception e) {
        return Optional.empty();
    }
}
```

**Проверка:** `cd backend && ./gradlew compileJava`

---

### Шаг 3 — Логика focus для human_input в GitReviewService (сложность: low)

**Цель:** выбрать first required editable artifact для input gate.

Артефакты human_input уже записаны в payload JSON гейта под ключом
`human_input_artifacts[].workspace_path` — это relative путь от project root,
совпадает с форматом `git_changes[].path`.

**Добавить метод `resolveInputFocus` в GitReviewService:**

```java
private String resolveInputFocus(GateInstanceEntity gate, List<GitChangeEntry> changes) {
    String payloadJson = TextUtil.trimToNull(gate.getPayloadJson());
    if (payloadJson == null) return changes.get(0).path();
    try {
        JsonNode payload = objectMapper.readTree(payloadJson);
        JsonNode artifacts = payload.get("human_input_artifacts");
        if (artifacts == null || !artifacts.isArray() || artifacts.isEmpty()) {
            return changes.get(0).path();
        }
        Set<String> changePaths = changes.stream()
            .map(GitChangeEntry::path)
            .collect(Collectors.toSet());

        // 1. required=true артефакт
        for (JsonNode a : artifacts) {
            if (a.path("required").asBoolean(false)) {
                String wp = TextUtil.trimToNull(a.path("workspace_path").asText(null));
                if (wp != null && changePaths.contains(wp)) return wp;
            }
        }
        // 2. любой артефакт
        for (JsonNode a : artifacts) {
            String wp = TextUtil.trimToNull(a.path("workspace_path").asText(null));
            if (wp != null && changePaths.contains(wp)) return wp;
        }
        return changes.get(0).path();
    } catch (Exception e) {
        return changes.get(0).path();
    }
}
```

**Проверка:** `cd backend && ./gradlew compileJava`

---

### Шаг 4 — Frontend: использовать focus_file_path (сложность: low)

**Файл:** `frontend/src/components/run/HumanGatePanel.jsx`

Текущий код (строки 450–453):
```js
if (!selectedPath) {
  const first = (changesData.git_changes || [])[0]?.path || '';
  setSelectedPath(first);
}
```

Заменить на:
```js
if (!selectedPath) {
  const first = changesData.focus_file_path
    || (changesData.git_changes || [])[0]?.path
    || '';
  setSelectedPath(first);
}
```

**Проверка:** `cd frontend && npm run build`

---

### Шаг 5 — Тесты (сложность: medium)

#### 5а. `GitReviewServicePortTest.java`

Добавить mock `ExecutionArtifactVersionRepository` в конструктор сервиса
во всех тестах. Добавить два новых теста:

```java
@Test
void focusFilePathIsRunScopeProducedArtifactWhenPresent() throws Exception {
    // setup: git_changes = [README.md, summary.md]
    //        artifact_versions = [summary.md → RUN+PRODUCED]
    // expect: focusFilePath == "summary.md"  (не README.md)
    ...
    Assertions.assertEquals("summary.md", result.focusFilePath());
}

@Test
void focusFilePathFallsBackToFirstModifiedWhenNoRunScopeArtifact() throws Exception {
    // setup: git_changes = [added-file.txt(added), README.md(modified)]
    //        artifact_versions = empty
    // expect: focusFilePath == "README.md"  (первый modified, не added)
    ...
    Assertions.assertEquals("README.md", result.focusFilePath());
}
```

#### 5б. `backend/src/test/resources/runtime/baseline/gates-changes.json`

Добавить поле в snapshot (snapshot содержит summary.md как RUN+PRODUCED):

```json
{
  "data": {
    "gate_id": "<uuid>",
    "focus_file_path": ".hgsdlc/nodes/implement-change/attempt-1/summary.md",
    "gate_kind": "human_approval",
    ...
  }
}
```

Обновить командой: `cd backend && ./gradlew test -Druntime.snapshot.update=true`

#### 5в. Финальный прогон

```bash
cd backend && ./gradlew test
```

---

## Зависимости между шагами

```
Шаг 1 (контракт)
    └── Шаг 2 (approval логика)
        └── Шаг 3 (input логика)
            └── Шаг 4 (frontend)
                └── Шаг 5 (тесты)
```

Шаги 2 и 3 можно делать в одном коммите — оба в `GitReviewService`.

---

## Риски

| Риск | Снижение |
|------|----------|
| `artifact_versions.path` абсолютный, `git_changes.path` относительный | `toRelativePathSafe` с `projectRoot.relativize()` + `startsWith` guard |
| `human_input_artifacts` нет в payload старых гейтов | try/catch + fallback на `changes.get(0)` |
| RUN+PRODUCED артефактов может не быть (AI нода без summary) | fallback на первый modified файл → `changes.get(0)` |
| Snapshot тест упадёт из-за нового поля | обновить snapshot целевым образом через `-Druntime.snapshot.update=true` |

---

## Критерии готовности

- [ ] `cd backend && ./gradlew test` — все тесты зелёные
- [ ] `cd frontend && npm run build` — сборка без ошибок
- [ ] Открыть human_approval gate — первый файл = summary/report ноды (не README)
- [ ] Открыть human_input gate — первый файл = required артефакт для заполнения
- [ ] При отсутствии данных работает fallback на `git_changes[0]`
- [ ] `focus_file_path` в ответе `/api/gates/{id}/changes` nullable, не ломает существующих клиентов
