# Plan: Glob Artifact Reference Resolution via DB

## Проблема

`ArtifactPathResolver.resolveArtifactRefGlobMatch()` делает glob по файловой системе при разрешении `artifact_ref`. Если в workspace есть файлы, созданные другими run-ами (закоммиченные в ветку) или другими нодами текущего run, glob находит несколько совпадений и бросает `AMBIGUOUS_GLOB_ERROR`.

Пример: нода `ai-propose` создала `openspec/changes/alerts/tasks.md`. Нода `ai-apply` ссылается на неё через `path: "openspec/changes/*/tasks.md"`. В workspace уже есть `openspec/changes/notifications/tasks.md` из предыдущего run — glob находит два файла → ошибка.

## Решение

Когда в `artifact_ref` задан `node_id` И путь — glob-паттерн, вместо glob по ФС запрашивать `artifact_versions`:

```sql
SELECT path FROM artifact_versions
WHERE run_id = ? AND node_id = ? AND kind = 'PRODUCED'
```

Затем фильтровать по паттерну в Java через `PathMatcher`. Это возвращает ровно те файлы, которые создала указанная нода в этом run.

**Инвариант по времени:** `resolveExecutionContext` вызывается до старта агента, после того как нода-источник уже завершилась и записала свои артефакты в БД. Запрос всегда читает закоммиченные данные.

## Что НЕ меняем

- `validateGlobArtifact` — работает корректно через snapshot (diff ФС до/после)
- `snapshotGlobProducedArtifacts` — glob по ФС правильный, нужно видеть все существующие файлы до запуска агента
- `recordArtifactVersion` / `AuditTxService` — не трогаем
- `resolveArtifactRefGlobMatch(Path, String)` — оставляем как fallback когда `node_id` не задан

## Архитектурное ограничение

`ArtifactPathResolver` живёт в `application/execution/support`. Инжектировать можно только порт `ExecutionArtifactVersionRepository`, а не `ArtifactVersionJpaRepository` напрямую (проверяет `ArchitectureTest`).

---

## Шаги реализации

### Шаг 1 — Новый query в JPA-репозитории

**Файл:** `adapters/persistence/execution/ArtifactVersionJpaRepository.java`

```java
List<ArtifactVersionEntity> findByRunIdAndNodeIdAndKind(UUID runId, String nodeId, ArtifactKind kind);
```

Spring Data генерирует SQL автоматически. Миграция БД не нужна.

---

### Шаг 2 — Добавить метод в порт

**Файл:** `application/execution/port/out/ExecutionArtifactVersionRepository.java`

```java
List<ArtifactVersionEntity> findByRunIdAndNodeIdAndKind(UUID runId, String nodeId, ArtifactKind kind);
```

`ArtifactKind` — из `domain/execution`, application-слой использовать может.

---

### Шаг 3 — Реализация делегирования

**Файл:** `adapters/persistence/execution/ArtifactVersionRepositoryImpl.java`

```java
@Override
public List<ArtifactVersionEntity> findByRunIdAndNodeIdAndKind(UUID runId, String nodeId, ArtifactKind kind) {
    return repository.findByRunIdAndNodeIdAndKind(runId, nodeId, kind);
}
```

---

### Шаг 4 — Изменения в ArtifactPathResolver

**Файл:** `application/execution/support/ArtifactPathResolver.java`

#### 4a. Инжектировать `ExecutionArtifactVersionRepository`

Добавить в поле и конструктор, рядом с существующими зависимостями.

#### 4b. Новый приватный метод `resolveArtifactRefGlobMatchFromDb`

```java
private Path resolveArtifactRefGlobMatchFromDb(
        UUID runId, String nodeId, Path projectRoot, String relativeGlobPattern) {

    List<ArtifactVersionEntity> candidates =
        artifactVersionRepository.findByRunIdAndNodeIdAndKind(runId, nodeId, ArtifactKind.PRODUCED);

    PathMatcher matcher = FileSystems.getDefault().getPathMatcher("glob:" + relativeGlobPattern);

    List<Path> matches = candidates.stream()
        .map(av -> Path.of(av.getPath()).toAbsolutePath().normalize())
        .filter(abs -> abs.startsWith(projectRoot))
        .map(abs -> projectRoot.relativize(abs))      // относительный путь для PathMatcher
        .filter(matcher::matches)
        .map(rel -> projectRoot.resolve(rel).normalize())
        .sorted(Comparator.comparing(Path::toString))
        .toList();

    if (matches.isEmpty()) {
        return null;
    }
    if (matches.size() > 1) {
        throw new RunStepService.NodeFailureException(
            "MISSING_EXECUTION_CONTEXT",
            "artifact_ref glob matched multiple DB records for node " + nodeId
                + ": " + relativeGlobPattern + " (matches: " + matches.size() + ")",
            false);
    }
    return matches.getFirst();
}
```

Примечание: `projectRoot.relativize(abs)` — та же техника, что в `DefaultWorkspaceAdapter.glob()`, семантика совпадает.

#### 4c. Изменить `resolveArtifactRefPath` — добавить guard для project-scope glob

Текущий код:
```java
if (runWorkspacePaths.isGlobPattern(fileName)) {
    return resolveArtifactRefGlobMatch(runWorkspacePaths.resolveProjectRoot(run), fileName);
}
```

Заменить на:
```java
if (runWorkspacePaths.isGlobPattern(fileName)) {
    if (sourceNodeId != null && !sourceNodeId.isBlank()) {
        return resolveArtifactRefGlobMatchFromDb(
            run.getId(), sourceNodeId, runWorkspacePaths.resolveProjectRoot(run), fileName);
    }
    return resolveArtifactRefGlobMatch(runWorkspacePaths.resolveProjectRoot(run), fileName);
}
```

---

### Шаг 5 — Edge cases

| Ситуация | Поведение |
|---|---|
| Нода-источник не выполнялась (0 строк в artifact_versions) | `candidates` пустой → `matches` пустой → `null`. Caller обрабатывает null по `required` флагу |
| Нода выполнялась, но артефактов по паттерну 0 | Аналогично — `null` |
| Ровно 1 совпадение | Возвращает абсолютный путь |
| N > 1 совпадений (нода создала несколько модулей) | `AMBIGUOUS_GLOB_ERROR` — artifact_ref должен быть точнее |
| `sourceNodeId` пустой | Fallback на FS glob (обратная совместимость) |
| Path в БД абсолютный, паттерн относительный | Решается через `projectRoot.relativize(abs)` перед matching |
| Path в БД за пределами projectRoot | Отфильтровывается `abs.startsWith(projectRoot)` |

---

### Шаг 6 — Тесты

**Новый класс:** `backend/src/test/java/ru/hgd/sdlc/runtime/GlobArtifactRefDbResolutionTest.java`

По образцу `GlobProducedArtifactSnapshotTest`: `@SpringBootTest`, `@Import(RuntimeIntegrationTestConfig.class)`, extends `RuntimeIntegrationTestBase`.

#### Сценарии

1. **`globArtifactRefResolvesFromDbWhenNodeIdPresent`**
   - Flow: command-нода `ai-propose` создаёт `openspec/changes/alerts/tasks.md`
   - В workspace заранее подложен `openspec/changes/notifications/tasks.md` (симуляция старых данных)
   - Нода `ai-apply` имеет `artifact_ref: node_id=ai-propose, path=openspec/changes/*/tasks.md, required=true`
   - Ожидание: run завершается `COMPLETED`, DB-резолвинг игнорирует старый файл

2. **`globArtifactRefOptionalMissingReturnsNull`**
   - Нода-источник не создала ни одного файла
   - `required: false`
   - Ожидание: run завершается `COMPLETED` (контекст пропускается)

3. **`globArtifactRefRequiredMissingThrows`**
   - Нода-источник не создала ни одного файла
   - `required: true`
   - Ожидание: run падает с `MISSING_EXECUTION_CONTEXT`

4. **`globArtifactRefFallsBackToFsWhenNoNodeId`**
   - `artifact_ref` без `node_id`
   - В workspace ровно один файл под паттерн
   - Ожидание: run завершается `COMPLETED` (используется FS glob fallback)

---

## Чеклист

- [ ] Шаг 1: `findByRunIdAndNodeIdAndKind` в `ArtifactVersionJpaRepository`
- [ ] Шаг 2: `findByRunIdAndNodeIdAndKind` в `ExecutionArtifactVersionRepository` (порт)
- [ ] Шаг 3: делегирование в `ArtifactVersionRepositoryImpl`
- [ ] Шаг 4a: поле + конструктор в `ArtifactPathResolver`
- [ ] Шаг 4b: метод `resolveArtifactRefGlobMatchFromDb`
- [ ] Шаг 4c: guard в `resolveArtifactRefPath`
- [ ] Шаг 5: проверить edge cases покрыты логикой нового метода
- [ ] Шаг 6: `GlobArtifactRefDbResolutionTest` — 4 интеграционных сценария
- [ ] `ArchitectureTest` проходит (инжектируем только порт, не JPA-репозиторий)

## Критические файлы

- `application/execution/support/ArtifactPathResolver.java`
- `application/execution/port/out/ExecutionArtifactVersionRepository.java`
- `adapters/persistence/execution/ArtifactVersionJpaRepository.java`
- `adapters/persistence/execution/ArtifactVersionRepositoryImpl.java`
- `test/.../runtime/GlobProducedArtifactSnapshotTest.java` — образец для нового теста
