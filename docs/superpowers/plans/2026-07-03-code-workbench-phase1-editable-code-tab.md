# Phase 1 — Editable Code Workbench + Backend Save + Code Tab — Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Сделать вкладку Code редактируемой — правки пишутся прямо в workspace рана новым backend-эндпоинтом с оптимистичной блокировкой по хешу.

**Architecture:** Backend получает `PUT /api/runs/{runId}/file` (запись через `WorkspacePort.writeString`, guard'ы по статусу рана и SHA-256 блокировка). Frontend: логика выбора/редактирования/сохранения выносится в хук `useCodeWorkbench`, правый пейн — новый `FileEditorPane` с редактируемым Monaco и Save/Revert; `CodeChangesWorkbench` получает проп `editMode`.

**Tech Stack:** Spring Boot 3.3 / Java 21 (backend), React + Vite + Ant Design + Monaco (frontend). Тесты: JUnit + `@SpringBootTest` + MockMvc + H2 (backend), Vitest + Testing Library (frontend).

**Спека:** `docs/superpowers/specs/2026-07-03-code-workbench-gate-unification-design.md` (это Фаза 1 из 5).

## Global Constraints

- Ветка работы ответвлена от `experimental` (`feature/code-workbench-gate-unification`). Мёржим в `experimental`.
- **Никаких новых npm-зависимостей в Фазе 1** (`@dbml/core` и preview — Фаза 2).
- **Никаких Liquibase-миграций** в Фазе 1 (нет изменений схемы БД).
- Backend-исключения из `ru.hgd.sdlc.domain.shared.*`; маппинг через существующий `GlobalExceptionHandler`:
  `ValidationException→400 (validation_error)`, `NotFoundException→404 (not_found)`,
  `ConflictException→409 (conflict)`, `ForbiddenException→403 (forbidden)`.
- Успешный ответ обёрнут в `{ "status": "ok", "data": ... }`; фронтовый `apiRequest` разворачивает `.data`.
  Ошибка: `{ "status": "error", "error": { "code", "message" } }`; `apiRequest` кидает `Error("code: message")`.
- Терминальные статусы рана: `COMPLETED, FAILED, CANCELLED, CRASHED`.
- Тесты backend: профиль `test`, пользователь `test / test`, H2. Frontend: JSX без TypeScript, вызовы через `apiRequest`.
- Контроллеры возвращают `record`-типы внутри класса контроллера; `@JsonProperty` snake_case.

---

## Файловая структура (Фаза 1)

**Backend — создать:**
- `backend/src/main/java/ru/hgd/sdlc/application/execution/support/ContentHashing.java` — util `sha256Hex(String)`.
- `backend/src/main/java/ru/hgd/sdlc/application/execution/result/SaveRunFileResult.java` — результат сохранения.
- `backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunCodeEditService.java` — запись файла + guard'ы.

**Backend — изменить:**
- `.../application/execution/result/RunFileContentResult.java` — добавить `contentHash`.
- `.../application/execution/service/RunCodeViewService.java` — считать `contentHash` в `readFile`.
- `.../application/execution/port/in/ExecutionCommandUseCase.java` — метод `saveRunFile`.
- `.../application/execution/service/RuntimeCommandService.java` — реализация `saveRunFile` (+auth).
- `.../adapters/rest/runtime/RuntimeController.java` — эндпоинт `PUT /runs/{runId}/file`, `hash` в `RunFileContentResponse`.

**Backend — тесты:**
- `backend/src/test/java/ru/hgd/sdlc/runtime/RunCodeEditorEndpointTest.java` — расширить (hash, save, guards).

**Frontend — создать:**
- `frontend/src/components/code/useCodeWorkbench.js` — state-хук (загрузка/выбор/dirty/save/polling-guard).
- `frontend/src/components/code/FileEditorPane.jsx` — правый пейн (заголовок, Save/Revert, DiffViewer).
- `frontend/src/components/code/useCodeWorkbench.test.jsx` — тесты хука.
- `frontend/src/components/code/FileEditorPane.test.jsx` — тесты пейна (Monaco замокан).

**Frontend — изменить:**
- `frontend/src/components/code/runCodeDataSource.js` — `saveFile`.
- `frontend/src/components/code/DiffViewer.jsx` — проп `readOnly`/`onChange` в file-режиме.
- `frontend/src/components/code/CodeChangesWorkbench.jsx` — использовать хук + `FileEditorPane`, проп `editMode`.
- `frontend/src/components/run/RunCodeEditor.jsx` — вычислять `editMode` из статуса рана.

---

## Task 1: Content hash в чтении файла

Backend начинает возвращать SHA-256 содержимого файла (`hash`) в `GET /runs/{runId}/file` — это база для оптимистичной блокировки.

**Files:**
- Create: `backend/src/main/java/ru/hgd/sdlc/application/execution/support/ContentHashing.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/result/RunFileContentResult.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunCodeViewService.java` (метод `readFile`, ~202-227)
- Modify: `backend/src/main/java/ru/hgd/sdlc/adapters/rest/runtime/RuntimeController.java` (`runCodeFile` ~423-431 и `record RunFileContentResponse` ~898-906)
- Test: `backend/src/test/java/ru/hgd/sdlc/runtime/RunCodeEditorEndpointTest.java`

**Interfaces:**
- Produces: `ContentHashing.sha256Hex(String content) -> String` (64-символьный hex, lower-case).
- Produces: `RunFileContentResult` с полем `String contentHash` (null для binary/too_large).
- Produces: JSON `GET /runs/{runId}/file` содержит `"hash"` (string|null).

- [ ] **Step 1: Написать падающий тест**

Добавить в `RunCodeEditorEndpointTest`:

```java
@Test
void fileReturnsSha256ContentHash() throws Exception {
    String baseSha = initRepoWithChanges(repo("hash"));
    RunEntity run = createRun(repo("hash"), baseSha);

    MvcResult result = mockMvc.perform(get("/api/runs/{runId}/file", run.getId())
                    .param("path", "README.md")
                    .header("Authorization", "Bearer " + authToken))
            .andExpect(status().isOk())
            .andReturn();

    JsonNode data = objectMapper.readTree(result.getResponse().getContentAsString()).path("data");
    String hash = data.path("hash").asText();
    // README.md после initRepoWithChanges содержит "line1\nline2\n".
    Assertions.assertEquals(64, hash.length());
    Assertions.assertTrue(hash.matches("[0-9a-f]{64}"));
}
```

- [ ] **Step 2: Запустить тест — убедиться, что падает**

Run: `cd backend && ./gradlew test --tests "ru.hgd.sdlc.runtime.RunCodeEditorEndpointTest.fileReturnsSha256ContentHash"`
Expected: FAIL — поля `hash` в ответе нет (`data.path("hash")` пустой, длина != 64).

- [ ] **Step 3: Создать util `ContentHashing`**

```java
package ru.hgd.sdlc.application.execution.support;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/** SHA-256 hex утилита для оптимистичной блокировки при редактировании файлов workspace. */
public final class ContentHashing {

    private ContentHashing() {
    }

    public static String sha256Hex(String content) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(content.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(digest.length * 2);
            for (byte b : digest) {
                sb.append(Character.forDigit((b >> 4) & 0xF, 16));
                sb.append(Character.forDigit(b & 0xF, 16));
            }
            return sb.toString();
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }
}
```

- [ ] **Step 4: Добавить `contentHash` в `RunFileContentResult`**

```java
public record RunFileContentResult(
        UUID runId,
        String path,
        String content,
        long sizeBytes,
        boolean binary,
        boolean tooLarge,
        String language,
        String contentHash
) {}
```

- [ ] **Step 5: Считать hash в `RunCodeViewService.readFile`**

Обновить три `return`-ветки метода `readFile` (добавить последним аргументом hash; null там, где content == null):

```java
if (size > MAX_CONTENT_BYTES) {
    return new RunFileContentResult(runId, sanitized, null, size, false, true, language, null);
}
if (isBinary(resolved, size)) {
    return new RunFileContentResult(runId, sanitized, null, size, true, false, language, null);
}
try {
    String content = workspacePort.readString(resolved, StandardCharsets.UTF_8);
    return new RunFileContentResult(
            runId, sanitized, content, size, false, false, language,
            ru.hgd.sdlc.application.execution.support.ContentHashing.sha256Hex(content));
} catch (IOException ex) {
    throw new ValidationException("Failed to read file content for path: " + sanitized);
}
```

- [ ] **Step 6: Пробросить `hash` в `RunFileContentResponse`**

В `RuntimeController` в `record RunFileContentResponse` добавить поле, и в `runCodeFile` передать его:

```java
// в record RunFileContentResponse (после language):
            @JsonProperty("language") String language,
            @JsonProperty("hash") String hash
```

```java
// в методе runCodeFile — в new RunFileContentResponse(...) добавить последним:
                result.language(),
                result.contentHash()
```

- [ ] **Step 7: Запустить тест — убедиться, что проходит**

Run: `cd backend && ./gradlew test --tests "ru.hgd.sdlc.runtime.RunCodeEditorEndpointTest.fileReturnsSha256ContentHash"`
Expected: PASS

- [ ] **Step 8: Прогнать существующие тесты класса (регресс на конструкторы `RunFileContentResult`)**

Run: `cd backend && ./gradlew test --tests "ru.hgd.sdlc.runtime.RunCodeEditorEndpointTest" --tests "ru.hgd.sdlc.runtime.application.service.RunCodeViewServiceTest"`
Expected: PASS (если где-то ещё конструируется `RunFileContentResult` со старой арностью — добавить `null`/hash в тех местах; компилятор укажет).

- [ ] **Step 9: Commit**

```bash
git add backend/src/main/java/ru/hgd/sdlc/application/execution/support/ContentHashing.java \
        backend/src/main/java/ru/hgd/sdlc/application/execution/result/RunFileContentResult.java \
        backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunCodeViewService.java \
        backend/src/main/java/ru/hgd/sdlc/adapters/rest/runtime/RuntimeController.java \
        backend/src/test/java/ru/hgd/sdlc/runtime/RunCodeEditorEndpointTest.java
git commit -m "feat(backend): return sha256 content hash from run file endpoint"
```

---

## Task 2: Backend save-эндпоинт (happy path)

`PUT /api/runs/{runId}/file` записывает содержимое в workspace и возвращает новый hash + свежий diff-статус файла. В этой задаче — только успешный путь (guard'ы — Task 3).

**Files:**
- Create: `backend/src/main/java/ru/hgd/sdlc/application/execution/result/SaveRunFileResult.java`
- Create: `backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunCodeEditService.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/port/in/ExecutionCommandUseCase.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/service/RuntimeCommandService.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/adapters/rest/runtime/RuntimeController.java`
- Test: `backend/src/test/java/ru/hgd/sdlc/runtime/RunCodeEditorEndpointTest.java`

**Interfaces:**
- Consumes: `ContentHashing.sha256Hex` (Task 1); `RunCodeViewService.listChanges(UUID) -> RunCodeChangesResult` (существует, публичный); `RunGitReviewCore.sanitizePath(String)`; `RunWorkspacePaths.resolveProjectRoot(RunEntity)`; `WorkspacePort.{exists,isDirectory,readString,writeString}`.
- Produces: `SaveRunFileResult(String contentHash, GitChangeEntry change)`.
- Produces: `ExecutionCommandUseCase.saveRunFile(UUID runId, String path, String content, String baseHash, User user) -> SaveRunFileResult`.
- Produces: `PUT /runs/{runId}/file` тело `{ "content": string, "base_hash": string }`, ответ `{ "hash": string, "change": { path,status,added,removed,binary } }`.

- [ ] **Step 1: Написать падающий тест (happy path)**

Добавить в `RunCodeEditorEndpointTest`:

```java
@Test
void saveWritesFileAndReturnsNewHashAndChange() throws Exception {
    String baseSha = initRepoWithChanges(repo("save"));
    RunEntity run = createRun(repo("save"), baseSha); // статус RUNNING по умолчанию — заменим в Task 3

    // Прочитать текущий hash README.md.
    MvcResult read = mockMvc.perform(get("/api/runs/{runId}/file", run.getId())
                    .param("path", "README.md")
                    .header("Authorization", "Bearer " + authToken))
            .andExpect(status().isOk()).andReturn();
    String baseHash = objectMapper.readTree(read.getResponse().getContentAsString())
            .path("data").path("hash").asText();

    String body = objectMapper.writeValueAsString(
            Map.of("content", "line1\nline2\nEDITED\n", "base_hash", baseHash));

    MvcResult saved = mockMvc.perform(put("/api/runs/{runId}/file", run.getId())
                    .param("path", "README.md")
                    .header("Authorization", "Bearer " + authToken)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(body))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.hash").isNotEmpty())
            .andReturn();

    // Файл на диске действительно перезаписан.
    Assertions.assertEquals("line1\nline2\nEDITED\n",
            Files.readString(repo("save").resolve("README.md"), StandardCharsets.UTF_8));
    // Новый hash отличается от базового.
    String newHash = objectMapper.readTree(saved.getResponse().getContentAsString())
            .path("data").path("hash").asText();
    Assertions.assertNotEquals(baseHash, newHash);
}
```

Добавить импорт: `import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;`

- [ ] **Step 2: Запустить тест — убедиться, что падает**

Run: `cd backend && ./gradlew test --tests "ru.hgd.sdlc.runtime.RunCodeEditorEndpointTest.saveWritesFileAndReturnsNewHashAndChange"`
Expected: FAIL — эндпоинт `PUT` не существует (404/405).

- [ ] **Step 3: Создать `SaveRunFileResult`**

```java
package ru.hgd.sdlc.application.execution.result;

/** Результат записи файла в workspace: новый hash содержимого и обновлённый git-статус файла. */
public record SaveRunFileResult(
        String contentHash,
        GitChangeEntry change
) {}
```

- [ ] **Step 4: Создать `RunCodeEditService` (happy path)**

```java
package ru.hgd.sdlc.application.execution.service;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.result.GitChangeEntry;
import ru.hgd.sdlc.application.execution.result.SaveRunFileResult;
import ru.hgd.sdlc.application.execution.support.ContentHashing;
import ru.hgd.sdlc.application.execution.support.RunWorkspacePaths;
import ru.hgd.sdlc.application.shared.port.out.WorkspacePort;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.shared.NotFoundException;
import ru.hgd.sdlc.domain.shared.ValidationException;

/** Запись файла в workspace рана (редактирование кода на вкладке Code). */
@Service
public class RunCodeEditService {

    private final ExecutionRunRepository runRepository;
    private final RunWorkspacePaths runWorkspacePaths;
    private final WorkspacePort workspacePort;
    private final RunGitReviewCore gitReviewCore;
    private final RunCodeViewService runCodeViewService;

    public RunCodeEditService(
            ExecutionRunRepository runRepository,
            RunWorkspacePaths runWorkspacePaths,
            WorkspacePort workspacePort,
            RunGitReviewCore gitReviewCore,
            RunCodeViewService runCodeViewService
    ) {
        this.runRepository = runRepository;
        this.runWorkspacePaths = runWorkspacePaths;
        this.workspacePort = workspacePort;
        this.gitReviewCore = gitReviewCore;
        this.runCodeViewService = runCodeViewService;
    }

    @Transactional
    public SaveRunFileResult saveFile(UUID runId, String path, String content, String baseHash) {
        RunEntity run = runRepository.findById(runId)
                .orElseThrow(() -> new NotFoundException("Run not found: " + runId));
        String sanitized = gitReviewCore.sanitizePath(path);
        Path projectRoot = runWorkspacePaths.resolveProjectRoot(run);
        Path resolved = projectRoot.resolve(sanitized).normalize();
        if (!resolved.startsWith(projectRoot)) {
            throw new ValidationException("path escapes repository root");
        }
        if (!workspacePort.exists(resolved) || workspacePort.isDirectory(resolved)) {
            throw new NotFoundException("File not found: " + sanitized);
        }
        try {
            workspacePort.writeString(resolved, content, StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE);
        } catch (java.io.IOException ex) {
            throw new ValidationException("Failed to write file content for path: " + sanitized);
        }
        String newHash = ContentHashing.sha256Hex(content);
        GitChangeEntry change = runCodeViewService.listChanges(runId).changes().stream()
                .filter((c) -> c.path().equals(sanitized))
                .findFirst()
                .orElse(new GitChangeEntry(sanitized, "modified", 0, 0, false));
        return new SaveRunFileResult(newHash, change);
    }
}
```

- [ ] **Step 5: Добавить метод в `ExecutionCommandUseCase`**

```java
// импорты:
import ru.hgd.sdlc.application.execution.result.SaveRunFileResult;
// метод в интерфейсе:
    SaveRunFileResult saveRunFile(UUID runId, String path, String content, String baseHash, User user);
```

- [ ] **Step 6: Реализовать в `RuntimeCommandService`**

Внедрить `RunCodeEditService` в конструктор (добавить поле `private final RunCodeEditService runCodeEditService;`, параметр конструктора и присваивание), затем:

```java
@Override
public SaveRunFileResult saveRunFile(UUID runId, String path, String content, String baseHash, User user) {
    authorizationService.requireRunOperate(runId, user);
    return runCodeEditService.saveFile(runId, path, content, baseHash);
}
```

(`authorizationService` уже есть среди зависимостей `RuntimeCommandService` — использовать существующее поле.)

- [ ] **Step 7: Добавить эндпоинт в `RuntimeController`**

Рядом с `runCodeFile` добавить:

```java
@PutMapping("/runs/{runId}/file")
public SaveFileResponse saveRunFile(
        @PathVariable UUID runId,
        @RequestParam("path") String path,
        @RequestBody SaveFileRequest request,
        @AuthenticationPrincipal User user
) {
    if (request == null || request.content() == null) {
        throw new ValidationException("content is required");
    }
    SaveRunFileResult result = executionCommandUseCase.saveRunFile(
            runId, path, request.content(), request.baseHash(), user);
    return new SaveFileResponse(
            result.contentHash(),
            new GitChangeResponse(
                    result.change().path(), result.change().status(),
                    result.change().added(), result.change().removed(), result.change().binary()));
}
```

Добавить records внутри контроллера (рядом с `RunFileContentResponse`):

```java
public record SaveFileRequest(
        @JsonProperty("content") String content,
        @JsonProperty("base_hash") String baseHash
) {}

public record SaveFileResponse(
        @JsonProperty("hash") String hash,
        @JsonProperty("change") GitChangeResponse change
) {}
```

Добавить импорт `import ru.hgd.sdlc.application.execution.result.SaveRunFileResult;` (и `PutMapping` из `org.springframework.web.bind.annotation.PutMapping`, если ещё не импортирован).

- [ ] **Step 8: Запустить тест — убедиться, что проходит**

Run: `cd backend && ./gradlew test --tests "ru.hgd.sdlc.runtime.RunCodeEditorEndpointTest.saveWritesFileAndReturnsNewHashAndChange"`
Expected: PASS

- [ ] **Step 9: Commit**

```bash
git add backend/src/main/java/ru/hgd/sdlc/application/execution/result/SaveRunFileResult.java \
        backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunCodeEditService.java \
        backend/src/main/java/ru/hgd/sdlc/application/execution/port/in/ExecutionCommandUseCase.java \
        backend/src/main/java/ru/hgd/sdlc/application/execution/service/RuntimeCommandService.java \
        backend/src/main/java/ru/hgd/sdlc/adapters/rest/runtime/RuntimeController.java \
        backend/src/test/java/ru/hgd/sdlc/runtime/RunCodeEditorEndpointTest.java
git commit -m "feat(backend): PUT /runs/{id}/file writes workspace file (happy path)"
```

---

## Task 3: Guard'ы save-эндпоинта

Добавить и покрыть тестами защиту: терминальный ран → 403, активный AI (`RUNNING`) → 409, рассинхрон hash → 409, path traversal → 400, отсутствующий файл → 404.

**Files:**
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunCodeEditService.java`
- Modify: `backend/src/test/java/ru/hgd/sdlc/runtime/RunCodeEditorEndpointTest.java` (+ helper `createRunWithStatus`)

**Interfaces:**
- Consumes: `SaveRunFileResult`, `RunCodeEditService.saveFile` (Task 2).
- Produces: helper `createRunWithStatus(Path workspaceRoot, String baseHeadSha, RunStatus status) -> RunEntity` в тесте.

- [ ] **Step 1: Написать падающие тесты (guard'ы)**

Сначала добавить helper (перегрузка существующего `createRun`) в конце класса теста:

```java
private RunEntity createRunWithStatus(Path workspaceRoot, String baseHeadSha, RunStatus status) {
    RunEntity run = RunEntity.builder()
            .id(UUID.randomUUID())
            .projectId(UUID.randomUUID())
            .targetBranch("main")
            .workBranch("codex/test")
            .flowCanonicalName("test-flow@1.0")
            .flowSnapshotJson("{}")
            .status(status)
            .currentNodeId("node-1")
            .featureRequest("editor test")
            .workspaceRoot(workspaceRoot.toAbsolutePath().toString())
            .baseHeadSha(baseHeadSha)
            .createdBy("test")
            .createdAt(Instant.now())
            .build();
    return runRepository.save(run);
}

private String currentHash(UUID runId, String path) throws Exception {
    MvcResult r = mockMvc.perform(get("/api/runs/{runId}/file", runId)
                    .param("path", path).header("Authorization", "Bearer " + authToken))
            .andExpect(status().isOk()).andReturn();
    return objectMapper.readTree(r.getResponse().getContentAsString()).path("data").path("hash").asText();
}

private org.springframework.test.web.servlet.ResultActions putFile(
        UUID runId, String path, String content, String baseHash) throws Exception {
    String body = objectMapper.writeValueAsString(new HashMap<>() {{
        put("content", content);
        put("base_hash", baseHash);
    }});
    return mockMvc.perform(put("/api/runs/{runId}/file", runId)
            .param("path", path).header("Authorization", "Bearer " + authToken)
            .contentType(MediaType.APPLICATION_JSON).content(body));
}
```

Затем тесты:

```java
@Test
void saveRejectsTerminalRunWith403() throws Exception {
    String baseSha = initRepoWithChanges(repo("term"));
    RunEntity run = createRunWithStatus(repo("term"), baseSha, RunStatus.COMPLETED);
    String hash = currentHash(run.getId(), "README.md");
    putFile(run.getId(), "README.md", "x\n", hash).andExpect(status().isForbidden());
}

@Test
void saveRejectsRunningRunWith409() throws Exception {
    String baseSha = initRepoWithChanges(repo("busy"));
    RunEntity run = createRunWithStatus(repo("busy"), baseSha, RunStatus.RUNNING);
    String hash = currentHash(run.getId(), "README.md");
    putFile(run.getId(), "README.md", "x\n", hash).andExpect(status().isConflict());
}

@Test
void saveRejectsStaleHashWith409() throws Exception {
    String baseSha = initRepoWithChanges(repo("stale"));
    RunEntity run = createRunWithStatus(repo("stale"), baseSha, RunStatus.WAITING_GATE);
    putFile(run.getId(), "README.md", "x\n", "deadbeef").andExpect(status().isConflict());
}

@Test
void saveRejectsPathTraversalWith400() throws Exception {
    String baseSha = initRepoWithChanges(repo("trav"));
    RunEntity run = createRunWithStatus(repo("trav"), baseSha, RunStatus.WAITING_GATE);
    putFile(run.getId(), "../../etc/passwd", "x\n", "any").andExpect(status().isBadRequest());
}

@Test
void saveRejectsMissingFileWith404() throws Exception {
    String baseSha = initRepoWithChanges(repo("missing"));
    RunEntity run = createRunWithStatus(repo("missing"), baseSha, RunStatus.WAITING_GATE);
    putFile(run.getId(), "does/not/exist.txt", "x\n", "any").andExpect(status().isNotFound());
}
```

- [ ] **Step 2: Запустить — убедиться, что падают нужные**

Run: `cd backend && ./gradlew test --tests "ru.hgd.sdlc.runtime.RunCodeEditorEndpointTest.saveRejects*"`
Expected: FAIL для `terminal` (403), `running` (409), `stale` (409). `traversal` (400) и `missing` (404) уже проходят (guard'ы sanitize/exists есть из Task 2) — это ок, они закрепляют поведение.

- [ ] **Step 3: Добавить guard'ы в `RunCodeEditService.saveFile`**

Импорты: `import ru.hgd.sdlc.domain.execution.RunStatus;`, `import ru.hgd.sdlc.domain.shared.ConflictException;`, `import ru.hgd.sdlc.domain.shared.ForbiddenException;`, `import java.util.EnumSet;`, `import java.util.Set;`, `import ru.hgd.sdlc.application.execution.support.ContentHashing;` (уже есть).

Добавить константу и вставить проверки в начало/по ходу метода (порядок важен):

```java
private static final Set<RunStatus> TERMINAL = EnumSet.of(
        RunStatus.COMPLETED, RunStatus.FAILED, RunStatus.CANCELLED, RunStatus.CRASHED);
```

В `saveFile`, сразу после получения `run`:

```java
if (TERMINAL.contains(run.getStatus())) {
    throw new ForbiddenException("run_terminal: workspace is read-only for a finished run");
}
```

После проверки `resolved.startsWith` (traversal) и перед записью — busy-guard, затем существование, затем hash:

```java
// ... после traversal-проверки:
if (run.getStatus() == RunStatus.RUNNING) {
    throw new ConflictException("workspace_busy: run is executing an AI node");
}
if (!workspacePort.exists(resolved) || workspacePort.isDirectory(resolved)) {
    throw new NotFoundException("File not found: " + sanitized);
}
String current;
try {
    current = ContentHashing.sha256Hex(workspacePort.readString(resolved, StandardCharsets.UTF_8));
} catch (java.io.IOException ex) {
    throw new ValidationException("Failed to read file content for path: " + sanitized);
}
if (baseHash == null || !baseHash.equals(current)) {
    throw new ConflictException("stale: file changed on disk since it was read");
}
// ... затем существующий writeString(...)
```

- [ ] **Step 4: Запустить все save/guard тесты — убедиться, что проходят**

Run: `cd backend && ./gradlew test --tests "ru.hgd.sdlc.runtime.RunCodeEditorEndpointTest"`
Expected: PASS (включая happy path из Task 2 — там ран `RUNNING`; обновить тот тест на `createRunWithStatus(..., RunStatus.WAITING_GATE)`, иначе он теперь получит 409).

- [ ] **Step 5: Обновить happy-path тест из Task 2 под не-RUNNING статус**

В `saveWritesFileAndReturnsNewHashAndChange` заменить `createRun(repo("save"), baseSha)` на
`createRunWithStatus(repo("save"), baseSha, RunStatus.WAITING_GATE)`.

Run: `cd backend && ./gradlew test --tests "ru.hgd.sdlc.runtime.RunCodeEditorEndpointTest"`
Expected: PASS (все).

- [ ] **Step 6: Commit**

```bash
git add backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunCodeEditService.java \
        backend/src/test/java/ru/hgd/sdlc/runtime/RunCodeEditorEndpointTest.java
git commit -m "feat(backend): guard run file save (403 terminal, 409 busy/stale, 404, 400)"
```

---

## Task 4: `DiffViewer` — редактируемый file-режим

`DiffViewer` в режиме `mode="file"` должен уметь быть редактируемым (проп `readOnly=false` + `onChange`). Diff-режим остаётся read-only.

**Files:**
- Modify: `frontend/src/components/code/DiffViewer.jsx`
- Test: `frontend/src/components/code/DiffViewer.test.jsx` (создать)

**Interfaces:**
- Produces: `DiffViewer` принимает `readOnly?: boolean = true` и `onChange?: (value: string) => void`; в file-режиме прокидывает их в `<Editor>`.

- [ ] **Step 1: Написать падающий тест (с моком Monaco)**

Create `frontend/src/components/code/DiffViewer.test.jsx`:

```jsx
import { describe, it, expect, vi } from 'vitest';
import { render, screen, fireEvent } from '@testing-library/react';
import DiffViewer from './DiffViewer.jsx';

// Мокаем monaco: <Editor> → textarea, дергающая onChange; <DiffEditor> → div.
vi.mock('@monaco-editor/react', () => ({
  __esModule: true,
  default: ({ value, onChange, options }) => (
    <textarea
      data-testid="editor"
      data-readonly={String(!!options?.readOnly)}
      value={value ?? ''}
      onChange={(e) => onChange && onChange(e.target.value)}
    />
  ),
  DiffEditor: () => <div data-testid="diff-editor" />,
}));

// ThemeContext-хук используется внутри DiffViewer.
vi.mock('../../theme/ThemeContext.jsx', () => ({ useThemeMode: () => ({ isDark: false }) }));
vi.mock('../../utils/monacoTheme.js', () => ({
  configureMonacoThemes: () => {}, getMonacoThemeName: () => 'vs',
}));

describe('DiffViewer file mode editing', () => {
  it('редактируемый когда readOnly=false и зовёт onChange', () => {
    const onChange = vi.fn();
    render(<DiffViewer mode="file" content="hello" readOnly={false} onChange={onChange} />);
    const editor = screen.getByTestId('editor');
    expect(editor.getAttribute('data-readonly')).toBe('false');
    fireEvent.change(editor, { target: { value: 'hello world' } });
    expect(onChange).toHaveBeenCalledWith('hello world');
  });

  it('по умолчанию read-only', () => {
    render(<DiffViewer mode="file" content="hello" />);
    expect(screen.getByTestId('editor').getAttribute('data-readonly')).toBe('true');
  });
});
```

- [ ] **Step 2: Запустить — убедиться, что падает**

Run: `cd frontend && npx vitest run src/components/code/DiffViewer.test.jsx`
Expected: FAIL — сейчас `<Editor>` всегда `readOnly: true` (из `READONLY_OPTIONS`), нет `onChange`.

- [ ] **Step 3: Добавить пропы в `DiffViewer`**

В сигнатуру добавить `readOnly = true, onChange,`. В file-ветке заменить `<Editor>` на:

```jsx
    return (
      <Editor
        height="100%"
        beforeMount={configureMonacoThemes}
        theme={monacoTheme}
        language={language || 'plaintext'}
        value={content}
        onChange={onChange}
        options={{ ...READONLY_OPTIONS, readOnly }}
      />
    );
```

(diff-ветки не трогаем — они остаются read-only.)

- [ ] **Step 4: Запустить — убедиться, что проходит**

Run: `cd frontend && npx vitest run src/components/code/DiffViewer.test.jsx`
Expected: PASS

- [ ] **Step 5: Commit**

```bash
git add frontend/src/components/code/DiffViewer.jsx frontend/src/components/code/DiffViewer.test.jsx
git commit -m "feat(frontend): make DiffViewer file mode editable via readOnly/onChange props"
```

---

## Task 5: Хук `useCodeWorkbench`

Вынести всю state-логику код-поверхности в тестируемый хук: загрузка изменений/файла/диффа, выбор, dirty-буфер правок, сохранение, guard против затирания правок поллингом.

**Files:**
- Create: `frontend/src/components/code/useCodeWorkbench.js`
- Test: `frontend/src/components/code/useCodeWorkbench.test.jsx`

**Interfaces:**
- Consumes: `dataSource` (см. `runCodeDataSource.js`) с `loadChanges/loadTree/loadDiff/loadFile` и опциональным `saveFile(path, { content, baseHash }) -> { hash, change }`.
- Produces хук `useCodeWorkbench({ dataSource, refreshKey, editMode })` возвращает:
  `{ changes, summary, selectedPath, viewMode, viewData, openDiff(path), openFile(path),
     isDirty, editedContent, onEdit(value), save(), revert(), saving, saveError }`.
  - `editedContent` — текущее значение открытого файла с учётом буфера (или `viewData.content`).
  - `isDirty` — есть ли буферизованная правка для `selectedPath`.

- [ ] **Step 1: Написать падающий тест**

Create `frontend/src/components/code/useCodeWorkbench.test.jsx`:

```jsx
import { describe, it, expect, vi, beforeEach } from 'vitest';
import { renderHook, act, waitFor } from '@testing-library/react';
import { useCodeWorkbench } from './useCodeWorkbench.js';

function makeDataSource(overrides = {}) {
  return {
    fullTree: true,
    loadChanges: vi.fn().mockResolvedValue({
      changes: [{ path: 'README.md', status: 'modified', added: 1, removed: 0, binary: false }],
      diff_base: 'HEAD', files_changed: 1, added: 1, removed: 0, truncated: false,
    }),
    loadTree: vi.fn().mockResolvedValue({ nodes: [] }),
    loadDiff: vi.fn().mockResolvedValue({ patch: '', original_content: 'a', modified_content: 'b' }),
    loadFile: vi.fn().mockResolvedValue({ content: 'hello', language: 'markdown', hash: 'H1' }),
    saveFile: vi.fn().mockResolvedValue({ hash: 'H2', change: { path: 'README.md', status: 'modified' } }),
    ...overrides,
  };
}

describe('useCodeWorkbench', () => {
  let ds;
  beforeEach(() => { ds = makeDataSource(); });

  it('открывает файл и отдаёт содержимое', async () => {
    const { result } = renderHook(() => useCodeWorkbench({ dataSource: ds, refreshKey: 0, editMode: 'direct-save' }));
    await act(async () => { await result.current.openFile('README.md'); });
    expect(result.current.editedContent).toBe('hello');
    expect(result.current.isDirty).toBe(false);
  });

  it('правка помечает dirty; save шлёт baseHash и очищает dirty', async () => {
    const { result } = renderHook(() => useCodeWorkbench({ dataSource: ds, refreshKey: 0, editMode: 'direct-save' }));
    await act(async () => { await result.current.openFile('README.md'); });
    act(() => { result.current.onEdit('hello EDITED'); });
    expect(result.current.isDirty).toBe(true);
    expect(result.current.editedContent).toBe('hello EDITED');
    await act(async () => { await result.current.save(); });
    expect(ds.saveFile).toHaveBeenCalledWith('README.md', { content: 'hello EDITED', baseHash: 'H1' });
    expect(result.current.isDirty).toBe(false);
  });

  it('save-ошибка (stale) сохраняет буфер и выставляет saveError', async () => {
    ds.saveFile.mockRejectedValueOnce(new Error('conflict: stale'));
    const { result } = renderHook(() => useCodeWorkbench({ dataSource: ds, refreshKey: 0, editMode: 'direct-save' }));
    await act(async () => { await result.current.openFile('README.md'); });
    act(() => { result.current.onEdit('hello EDITED'); });
    await act(async () => { await result.current.save(); });
    expect(result.current.saveError).toMatch(/stale/);
    expect(result.current.isDirty).toBe(true);
  });

  it('поллинг (refreshKey++) не затирает открытый dirty-файл', async () => {
    const { result, rerender } = renderHook(
      ({ rk }) => useCodeWorkbench({ dataSource: ds, refreshKey: rk, editMode: 'direct-save' }),
      { initialProps: { rk: 0 } });
    await act(async () => { await result.current.openFile('README.md'); });
    act(() => { result.current.onEdit('DIRTY'); });
    ds.loadFile.mockClear();
    await act(async () => { rerender({ rk: 1 }); });
    // содержимое файла с правкой не перезагружалось
    expect(ds.loadFile).not.toHaveBeenCalled();
    expect(result.current.editedContent).toBe('DIRTY');
  });
});
```

- [ ] **Step 2: Запустить — убедиться, что падает**

Run: `cd frontend && npx vitest run src/components/code/useCodeWorkbench.test.jsx`
Expected: FAIL — модуль `useCodeWorkbench.js` не существует.

- [ ] **Step 3: Реализовать хук**

Create `frontend/src/components/code/useCodeWorkbench.js`:

```js
import { useCallback, useEffect, useRef, useState } from 'react';

/**
 * Вся state-логика код-поверхности: загрузка изменений/файла/диффа, выбор,
 * dirty-буфер правок, сохранение с оптимистичной блокировкой, guard против
 * затирания несохранённых правок при поллинге (refreshKey).
 */
export function useCodeWorkbench({ dataSource, refreshKey = 0, editMode = 'readonly' }) {
  const [changes, setChanges] = useState([]);
  const [summary, setSummary] = useState({ diffBase: '', filesChanged: 0, added: 0, removed: 0, truncated: false });
  const [selectedPath, setSelectedPath] = useState(null);
  const [viewMode, setViewMode] = useState('diff'); // 'diff' | 'file'
  const [viewData, setViewData] = useState(null);
  const [editedByPath, setEditedByPath] = useState({});
  const [saving, setSaving] = useState(false);
  const [saveError, setSaveError] = useState('');
  const requestRef = useRef(0);

  const editable = editMode !== 'readonly';
  const isDirty = editable && selectedPath != null
    && Object.prototype.hasOwnProperty.call(editedByPath, selectedPath);
  const editedContent = isDirty ? editedByPath[selectedPath] : (viewData?.content ?? '');

  // Список изменений: грузим на маунте и на каждый refreshKey.
  useEffect(() => {
    let cancelled = false;
    dataSource.loadChanges().then((data) => {
      if (cancelled) return;
      setChanges(data.changes || []);
      setSummary({
        diffBase: data.diff_base || '', filesChanged: data.files_changed || 0,
        added: data.added || 0, removed: data.removed || 0, truncated: !!data.truncated,
      });
    }).catch(() => { if (!cancelled) setChanges([]); });
    return () => { cancelled = true; };
  }, [dataSource, refreshKey]);

  const openDiff = useCallback((path) => {
    setSelectedPath(path); setViewMode('diff'); setSaveError('');
    const reqId = ++requestRef.current;
    dataSource.loadDiff(path).then((data) => {
      if (reqId === requestRef.current) setViewData(data);
    }).catch(() => { if (reqId === requestRef.current) setViewData(null); });
  }, [dataSource]);

  const openFile = useCallback((path) => {
    setSelectedPath(path); setViewMode('file'); setSaveError('');
    const reqId = ++requestRef.current;
    return dataSource.loadFile(path).then((data) => {
      if (reqId === requestRef.current) setViewData(data);
    }).catch(() => { if (reqId === requestRef.current) setViewData(null); });
  }, [dataSource]);

  // На refreshKey переоткрываем активный файл/дифф — но НЕ трогаем файл с правкой.
  useEffect(() => {
    if (!selectedPath) return;
    if (viewMode === 'diff') { openDiff(selectedPath); return; }
    const hasPendingEdit = Object.prototype.hasOwnProperty.call(editedByPath, selectedPath);
    if (!hasPendingEdit) openFile(selectedPath);
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [refreshKey]);

  const onEdit = useCallback((value) => {
    if (!editable || selectedPath == null) return;
    setEditedByPath((prev) => ({ ...prev, [selectedPath]: value }));
  }, [editable, selectedPath]);

  const revert = useCallback(() => {
    if (selectedPath == null) return;
    setEditedByPath((prev) => {
      const next = { ...prev }; delete next[selectedPath]; return next;
    });
    setSaveError('');
  }, [selectedPath]);

  const save = useCallback(async () => {
    if (!editable || !isDirty || typeof dataSource.saveFile !== 'function') return;
    const path = selectedPath;
    const content = editedByPath[path];
    const baseHash = viewData?.hash;
    setSaving(true); setSaveError('');
    try {
      const res = await dataSource.saveFile(path, { content, baseHash });
      setViewData((prev) => ({ ...(prev || {}), content, hash: res.hash }));
      setEditedByPath((prev) => { const next = { ...prev }; delete next[path]; return next; });
      // Обновить список изменений после записи.
      dataSource.loadChanges().then((data) => setChanges(data.changes || [])).catch(() => {});
    } catch (err) {
      setSaveError(err?.message || 'Save failed');
    } finally {
      setSaving(false);
    }
  }, [editable, isDirty, dataSource, selectedPath, editedByPath, viewData]);

  return {
    changes, summary, selectedPath, viewMode, viewData,
    openDiff, openFile, isDirty, editedContent, onEdit, save, revert, saving, saveError,
  };
}
```

- [ ] **Step 4: Запустить — убедиться, что проходит**

Run: `cd frontend && npx vitest run src/components/code/useCodeWorkbench.test.jsx`
Expected: PASS (все 4 теста).

- [ ] **Step 5: Commit**

```bash
git add frontend/src/components/code/useCodeWorkbench.js frontend/src/components/code/useCodeWorkbench.test.jsx
git commit -m "feat(frontend): useCodeWorkbench hook with dirty buffer, save and polling guard"
```

---

## Task 6: `FileEditorPane` + сборка (`CodeChangesWorkbench`, `RunCodeEditor`, `runCodeDataSource`)

Собрать всё вместе: новый правый пейн с Save/Revert, перевод `CodeChangesWorkbench` на хук с пропом `editMode`, `saveFile` в data source, вычисление `editMode` из статуса рана.

**Files:**
- Create: `frontend/src/components/code/FileEditorPane.jsx`
- Test: `frontend/src/components/code/FileEditorPane.test.jsx`
- Modify: `frontend/src/components/code/runCodeDataSource.js`
- Modify: `frontend/src/components/code/CodeChangesWorkbench.jsx`
- Modify: `frontend/src/components/run/RunCodeEditor.jsx`

**Interfaces:**
- Consumes: `useCodeWorkbench` (Task 5), `DiffViewer` editable (Task 4), backend `PUT /runs/{id}/file` (Task 2-3).
- Produces: `createRunCodeDataSource(runId).saveFile(path, { content, baseHash }) -> { hash, change }`.
- Produces: `FileEditorPane` props `{ selectedPath, viewMode, viewData, diffMode, onDiffModeChange, editMode, editedContent, isDirty, onEdit, onSave, onRevert, saving, saveError }`.
- Produces: `CodeChangesWorkbench` доп. проп `editMode = 'readonly'`.
- Produces: `RunCodeEditor` передаёт `editMode` (`readonly` для терминального рана, иначе `direct-save`).

- [ ] **Step 1: Добавить `saveFile` в `runCodeDataSource`**

В `frontend/src/components/code/runCodeDataSource.js` в возвращаемый объект добавить:

```js
    saveFile(path, { content, baseHash }) {
      return apiRequest(`/runs/${runId}/file?path=${enc(path)}`, {
        method: 'PUT',
        body: JSON.stringify({ content, base_hash: baseHash }),
      });
    },
```

- [ ] **Step 2: Написать падающий тест для `FileEditorPane`**

Create `frontend/src/components/code/FileEditorPane.test.jsx`:

```jsx
import { describe, it, expect, vi } from 'vitest';
import { render, screen, fireEvent } from '@testing-library/react';
import FileEditorPane from './FileEditorPane.jsx';

vi.mock('@monaco-editor/react', () => ({
  __esModule: true,
  default: ({ value, onChange, options }) => (
    <textarea data-testid="editor" data-readonly={String(!!options?.readOnly)}
      value={value ?? ''} onChange={(e) => onChange && onChange(e.target.value)} />
  ),
  DiffEditor: () => <div data-testid="diff-editor" />,
}));
vi.mock('../../theme/ThemeContext.jsx', () => ({ useThemeMode: () => ({ isDark: false }) }));
vi.mock('../../utils/monacoTheme.js', () => ({ configureMonacoThemes: () => {}, getMonacoThemeName: () => 'vs' }));

const base = {
  selectedPath: 'README.md', viewMode: 'file',
  viewData: { content: 'hello', language: 'markdown', hash: 'H1' },
  diffMode: 'side-by-side', onDiffModeChange: () => {},
  editMode: 'direct-save', editedContent: 'hello', isDirty: false,
  onEdit: vi.fn(), onSave: vi.fn(), onRevert: vi.fn(), saving: false, saveError: '',
};

describe('FileEditorPane', () => {
  it('Save задизейблен когда нет правок', () => {
    render(<FileEditorPane {...base} />);
    expect(screen.getByRole('button', { name: /save/i })).toBeDisabled();
  });

  it('Save активен и зовёт onSave когда dirty', () => {
    const onSave = vi.fn();
    render(<FileEditorPane {...base} isDirty editedContent="hello EDITED" onSave={onSave} />);
    const btn = screen.getByRole('button', { name: /save/i });
    expect(btn).toBeEnabled();
    fireEvent.click(btn);
    expect(onSave).toHaveBeenCalled();
  });

  it('в readonly-режиме нет кнопки Save и редактор read-only', () => {
    render(<FileEditorPane {...base} editMode="readonly" />);
    expect(screen.queryByRole('button', { name: /save/i })).toBeNull();
    expect(screen.getByTestId('editor').getAttribute('data-readonly')).toBe('true');
  });
});
```

- [ ] **Step 3: Запустить — убедиться, что падает**

Run: `cd frontend && npx vitest run src/components/code/FileEditorPane.test.jsx`
Expected: FAIL — `FileEditorPane.jsx` не существует.

- [ ] **Step 4: Реализовать `FileEditorPane`**

Create `frontend/src/components/code/FileEditorPane.jsx`:

```jsx
import { Button, Segmented, Space, Typography } from 'antd';
import DiffViewer from './DiffViewer.jsx';

const { Text } = Typography;

function languageFromPath(path) {
  if (!path) return undefined;
  const ext = path.split('.').pop().toLowerCase();
  const map = {
    java: 'java', js: 'javascript', jsx: 'javascript', ts: 'typescript', tsx: 'typescript',
    py: 'python', json: 'json', yaml: 'yaml', yml: 'yaml', xml: 'xml', html: 'html',
    css: 'css', scss: 'scss', md: 'markdown', sql: 'sql', sh: 'shell', go: 'go', rs: 'rust',
  };
  return map[ext];
}

/** Правый пейн код-поверхности: заголовок с diff-режимом и Save/Revert + просмотрщик/редактор. */
export default function FileEditorPane({
  selectedPath, viewMode, viewData, diffMode, onDiffModeChange,
  editMode = 'readonly', editedContent, isDirty = false,
  onEdit, onSave, onRevert, saving = false, saveError = '',
}) {
  const editable = editMode !== 'readonly';
  const showEditActions = editable && viewMode === 'file' && !!selectedPath;

  return (
    <div style={{ flex: 1, minWidth: 0, display: 'flex', flexDirection: 'column' }}>
      <div style={{ padding: '6px 10px', borderBottom: '1px solid var(--border)', display: 'flex', alignItems: 'center', gap: 12 }}>
        <Text className="mono" ellipsis style={{ flex: 1, fontSize: 12 }}>{selectedPath || '—'}</Text>
        {viewMode === 'diff' && selectedPath && (
          <Segmented
            size="small" value={diffMode} onChange={onDiffModeChange}
            options={[
              { label: 'Side by side', value: 'side-by-side' },
              { label: 'Inline', value: 'inline' },
              { label: 'Patch', value: 'patch' },
            ]}
          />
        )}
        {showEditActions && (
          <Space size={6}>
            {saveError && <Text type="danger" style={{ fontSize: 12 }}>{saveError}</Text>}
            <Button size="small" onClick={onRevert} disabled={!isDirty || saving}>Revert</Button>
            <Button size="small" type="primary" onClick={onSave} disabled={!isDirty} loading={saving}>Save</Button>
          </Space>
        )}
      </div>
      <div style={{ flex: 1, minHeight: 0 }}>
        {!selectedPath ? (
          <DiffViewer mode="file" content={null} emptyText="Select a file to view its changes" />
        ) : viewMode === 'file' ? (
          <DiffViewer
            mode="file"
            language={viewData?.language}
            content={editable ? (editedContent ?? '') : (viewData?.content ?? null)}
            readOnly={!editable}
            onChange={editable ? onEdit : undefined}
            binary={!!viewData?.is_binary}
            tooLarge={!!viewData?.too_large}
          />
        ) : (
          <DiffViewer
            mode="diff" diffMode={diffMode} language={languageFromPath(selectedPath)}
            patch={viewData?.patch} originalContent={viewData?.original_content}
            modifiedContent={viewData?.modified_content}
            binary={!!viewData?.is_binary} tooLarge={!!viewData?.too_large}
          />
        )}
      </div>
    </div>
  );
}
```

- [ ] **Step 5: Запустить тест пейна — убедиться, что проходит**

Run: `cd frontend && npx vitest run src/components/code/FileEditorPane.test.jsx`
Expected: PASS

- [ ] **Step 6: Перевести `CodeChangesWorkbench` на хук + `FileEditorPane`**

Переписать `frontend/src/components/code/CodeChangesWorkbench.jsx`: убрать локальный state загрузки/выбора (перешёл в хук), оставить только layout (левая панель + resize) и `diffMode`-локальный state, добавить проп `editMode`:

```jsx
import { useCallback, useMemo, useState } from 'react';
import { Segmented, Space, Tag, Typography } from 'antd';
import ChangedFilesList from './ChangedFilesList.jsx';
import CodeFileTree from './CodeFileTree.jsx';
import FileEditorPane from './FileEditorPane.jsx';
import { useCodeWorkbench } from './useCodeWorkbench.js';
import { diffBaseLabel } from '../../utils/codeReview.js';

const { Text } = Typography;

export default function CodeChangesWorkbench({ dataSource, refreshKey = 0, showFullTree = true, editMode = 'readonly' }) {
  const [panel, setPanel] = useState('changes');
  const [diffMode, setDiffMode] = useState('side-by-side');
  const [leftWidth, setLeftWidth] = useState(320);

  const wb = useCodeWorkbench({ dataSource, refreshKey, editMode });

  const startResize = useCallback((event) => {
    event.preventDefault();
    const startX = event.clientX;
    const startWidth = leftWidth;
    const onMove = (moveEvent) => {
      const next = startWidth + (moveEvent.clientX - startX);
      setLeftWidth(Math.min(640, Math.max(180, next)));
    };
    const onUp = () => {
      window.removeEventListener('mousemove', onMove);
      window.removeEventListener('mouseup', onUp);
      document.body.style.cursor = ''; document.body.style.userSelect = '';
    };
    document.body.style.cursor = 'col-resize'; document.body.style.userSelect = 'none';
    window.addEventListener('mousemove', onMove);
    window.addEventListener('mouseup', onUp);
  }, [leftWidth]);

  const handleTreeSelect = useCallback(({ path, changeStatus }) => {
    if (changeStatus) wb.openDiff(path); else wb.openFile(path);
  }, [wb]);

  const panelOptions = useMemo(() => {
    const opts = [{ label: `Changes (${wb.summary.filesChanged})`, value: 'changes' }];
    if (showFullTree) opts.push({ label: 'Files', value: 'tree' });
    return opts;
  }, [wb.summary.filesChanged, showFullTree]);

  const baseLabel = diffBaseLabel(wb.summary.diffBase);

  return (
    <div style={{ display: 'flex', height: '100%', minHeight: 0 }}>
      <div style={{ width: leftWidth, flexShrink: 0, display: 'flex', flexDirection: 'column', minWidth: 0 }}>
        <div style={{ padding: 8, borderBottom: '1px solid var(--border)', display: 'flex', flexDirection: 'column', gap: 6 }}>
          <Segmented size="small" options={panelOptions} value={panel} onChange={setPanel} block />
          <Space size={6} wrap>
            {baseLabel && <Tag color="blue" style={{ marginInlineEnd: 0 }}>{baseLabel}</Tag>}
            <Text type="secondary" style={{ fontSize: 12 }}>+{wb.summary.added} −{wb.summary.removed}</Text>
            {wb.summary.truncated && <Tag color="orange">truncated</Tag>}
          </Space>
        </div>
        <div style={{ flex: 1, minHeight: 0 }}>
          {panel === 'changes' ? (
            <ChangedFilesList changes={wb.changes} selectedPath={wb.selectedPath} onSelect={wb.openDiff} />
          ) : (
            <CodeFileTree dataSource={dataSource} onSelectFile={handleTreeSelect} />
          )}
        </div>
      </div>

      <div
        role="separator" aria-orientation="vertical" onMouseDown={startResize} title="Drag to resize"
        style={{ width: 5, flexShrink: 0, cursor: 'col-resize', background: 'var(--border)' }}
      />

      <FileEditorPane
        selectedPath={wb.selectedPath} viewMode={wb.viewMode} viewData={wb.viewData}
        diffMode={diffMode} onDiffModeChange={setDiffMode}
        editMode={editMode} editedContent={wb.editedContent} isDirty={wb.isDirty}
        onEdit={wb.onEdit} onSave={wb.save} onRevert={wb.revert}
        saving={wb.saving} saveError={wb.saveError}
      />
    </div>
  );
}
```

- [ ] **Step 7: Вычислять `editMode` из статуса в `RunCodeEditor`**

В `frontend/src/components/run/RunCodeEditor.jsx` передать `editMode` в workbench:

```jsx
  const editMode = TERMINAL_STATUSES.includes(runStatus) ? 'readonly' : 'direct-save';

  return (
    <div style={{ height: '100%', minHeight: 0 }}>
      <CodeChangesWorkbench dataSource={dataSource} refreshKey={refreshKey} showFullTree editMode={editMode} />
    </div>
  );
```

(`TERMINAL_STATUSES` уже объявлен в файле: `['completed','failed','cancelled','crashed']`.)

- [ ] **Step 8: Прогнать frontend-тесты кода**

Run: `cd frontend && npx vitest run src/components/code/`
Expected: PASS (DiffViewer, useCodeWorkbench, FileEditorPane).

- [ ] **Step 9: Сборка фронта (нет сломанных импортов)**

Run: `cd frontend && npm run test:build`
Expected: build успешен.

- [ ] **Step 10: Commit**

```bash
git add frontend/src/components/code/runCodeDataSource.js \
        frontend/src/components/code/FileEditorPane.jsx \
        frontend/src/components/code/FileEditorPane.test.jsx \
        frontend/src/components/code/CodeChangesWorkbench.jsx \
        frontend/src/components/run/RunCodeEditor.jsx
git commit -m "feat(frontend): editable Code tab — FileEditorPane, workbench editMode, saveFile"
```

---

## Финальная проверка Фазы 1

- [ ] **Backend:** `cd backend && ./gradlew test` — все зелёные (особенно `RunCodeEditorEndpointTest`, `ArchitectureTest`).
- [ ] **Frontend:** `cd frontend && npm test` — все зелёные.
- [ ] **Ручная проверка (H2):** запустить backend (`./gradlew bootRun`) и frontend (`npm run dev`), открыть ран в состоянии `WAITING_GATE`, вкладка Code → выбрать файл в дереве → отредактировать → **Save** → правка на диске, hash обновился; для терминального рана редактор read-only, кнопок Save нет.

---

## Self-Review (проверено при написании плана)

- **Покрытие спеки (Фаза 1):** `PUT /file` с hash-блокировкой (Task 1-3) ✓; маппинг статусов→editMode (Task 3 guard'ы + Task 7 фронт) ✓; три режима — `readonly`/`direct-save` реализованы, `buffered` (гейт) — Фаза 4, вне scope ✓; polling↔dirty-guard (Task 5) ✓; редактируемый Monaco (Task 4) ✓. Preview/формы/гейт — явно последующие фазы.
- **Плейсхолдеры:** нет — каждый шаг с полным кодом и командой.
- **Согласованность типов:** `saveFile(path, { content, baseHash })` одинаково в тесте хука, реализации хука и data source; поле ответа `hash` (backend `SaveFileResponse.hash` → `res.hash`); `contentHash` в backend-record'ах, `hash` в JSON. `editMode` значения `'readonly'|'direct-save'` согласованы между `RunCodeEditor`, `CodeChangesWorkbench`, `FileEditorPane`, `useCodeWorkbench`.
