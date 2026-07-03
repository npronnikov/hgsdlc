# Phase 2 — Preview / диаграммы в workbench — Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Добавить в код-поверхность вкладки Code режим **Preview** для markdown+mermaid, standalone `.mmd`/`.mermaid`, `.dbml` (через `@dbml/core` → mermaid `erDiagram`) и растровых/векторных изображений (PNG/JPEG/GIF/WEBP/SVG), с новым backend-эндпоинтом отдачи сырых байтов.

**Architecture:** `MermaidBlock` выносится из `MarkdownPreview.jsx` в переиспользуемый модуль `components/code/MermaidBlock.jsx`. Новый диспетчер `FilePreview.jsx` выбирает рендер по расширению файла: markdown → `MarkdownPreview`, `.mmd`/`.mermaid` → `MermaidBlock`, `.dbml` → парсинг `@dbml/core` в mermaid `erDiagram` → `MermaidBlock`, изображения → `<img src=blobURL>` из байтов, загруженных через новый `loadRaw`. `FileEditorPane` (создан в Фазе 1) получает третий режим тумблера — `Preview`, доступный только для поддерживаемых расширений. Backend отдаёт сырые байты новым эндпоинтом `GET /api/runs/{runId}/file/raw`, реализованным по образцу существующего `GET /file` (та же санитизация пути и guard workspace).

**Tech Stack:** Spring Boot 3.3 / Java 21 (backend), React + Vite + Ant Design + Monaco + `@dbml/core` (frontend, новая зависимость). Тесты: JUnit + `@SpringBootTest` + MockMvc + H2 (backend), Vitest + Testing Library (frontend).

**Спека:** `docs/superpowers/specs/2026-07-03-code-workbench-gate-unification-design.md` (это Фаза 2 из 5).

**Зависит от Фазы 1** (`docs/superpowers/plans/2026-07-03-code-workbench-phase1-editable-code-tab.md`): предполагает уже существующими `frontend/src/components/code/FileEditorPane.jsx` (тумблер `Diff | Source`, пропы `selectedPath, viewMode, viewData, diffMode, onDiffModeChange, editMode, editedContent, isDirty, onEdit, onSave, onRevert, saving, saveError`), `frontend/src/components/code/useCodeWorkbench.js` (пропы хука `{ dataSource, refreshKey, editMode }`, возвращает `{ ..., openDiff, openFile, viewMode, viewData, selectedPath }`), backend-поле `hash` в `GET /runs/{runId}/file`, `RunFileContentResult.contentHash`.

## Global Constraints

- Ветка работы ответвлена от `experimental` (`feature/code-workbench-gate-unification`), продолжаем на ней (мёржим в `experimental`).
- **Единственная новая npm-зависимость в Фазе 2 — `@dbml/core`** (используем стабильную линейку `^3.14.1`, НЕ alpha-тег `9.0.0-alpha.2`).
- **Никаких Liquibase-миграций** в Фазе 2 (нет изменений схемы БД).
- Backend-исключения из `ru.hgd.sdlc.domain.shared.*`; маппинг через существующий `GlobalExceptionHandler`:
  `ValidationException→400 (validation_error)`, `NotFoundException→404 (not_found)`,
  `ConflictException→409 (conflict)`, `ForbiddenException→403 (forbidden)`.
- Успешный JSON-ответ обёрнут в `{ "status": "ok", "data": ... }`; фронтовый `apiRequest` разворачивает `.data`.
  Ошибка: `{ "status": "error", "error": { "code", "message" } }`; `apiRequest` кидает `Error("code: message")`.
  **Raw-байтовый эндпоинт — исключение**: отдаёт тело файла напрямую (не JSON-конверт), поэтому фронт для него использует прямой `fetch`, а не `apiRequest`.
- Терминальные статусы рана: `COMPLETED, FAILED, CANCELLED, CRASHED` (для чтения/preview значения не имеют — raw-эндпоинт доступен всегда, где доступен workspace, т.к. это read-only просмотр).
- Тесты backend: профиль `test`, пользователь `test / test`, H2, тест-харнесс `backend/src/test/java/ru/hgd/sdlc/runtime/RunCodeEditorEndpointTest.java` с helpers `repo(name)`, `initRepoWithChanges(repo)`, `createRun(workspaceRoot, baseHeadSha)`.
- Frontend: JSX без TypeScript, компоненты в `frontend/src/components/`; тесты Vitest + Testing Library; Monaco мокается через `vi.mock('@monaco-editor/react', ...)`, тема — `vi.mock('../../theme/ThemeContext.jsx', () => ({ useThemeMode: () => ({ isDark: false }) }))`.
- Контроллеры возвращают `record`-типы внутри класса контроллера; `@JsonProperty` snake_case (для raw-эндпоинта JSON-обёртки нет — это не применимо).

---

## Файловая структура (Фаза 2)

**Backend — изменить:**
- `backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunCodeViewService.java` — новый метод `readRawFile(UUID runId, String path) -> RunRawFileResult`.
- `backend/src/main/java/ru/hgd/sdlc/application/execution/port/in/ExecutionFindUseCase.java` — метод `findRunRawFile`.
- `backend/src/main/java/ru/hgd/sdlc/application/execution/service/RuntimeQueryService.java` — реализация `findRunRawFile` (+ `authorizationService.requireRunView`).
- `backend/src/main/java/ru/hgd/sdlc/adapters/rest/runtime/RuntimeController.java` — эндпоинт `GET /runs/{runId}/file/raw`.

**Backend — создать:**
- `backend/src/main/java/ru/hgd/sdlc/application/execution/result/RunRawFileResult.java` — результат (байты + content-type).

**Backend — тесты:**
- `backend/src/test/java/ru/hgd/sdlc/runtime/RunCodeEditorEndpointTest.java` — расширить (raw success/404/traversal/content-type).

**Frontend — создать:**
- `frontend/src/components/code/MermaidBlock.jsx` — вынесенный из `MarkdownPreview.jsx` компонент.
- `frontend/src/components/code/MermaidBlock.test.jsx` — smoke-тест.
- `frontend/src/components/code/FilePreview.jsx` — диспетчер рендера по расширению.
- `frontend/src/components/code/FilePreview.test.jsx` — тесты диспетчера.
- `frontend/src/components/code/dbmlToMermaid.js` — чистая функция преобразования DBML→mermaid `erDiagram`.
- `frontend/src/components/code/dbmlToMermaid.test.js` — тесты преобразования.

**Frontend — изменить:**
- `frontend/src/components/MarkdownPreview.jsx` — убрать локальный `MermaidBlock`, импортировать из `components/code/MermaidBlock.jsx`.
- `frontend/src/components/code/runCodeDataSource.js` — добавить `loadRaw(path) -> Promise<Blob>`.
- `frontend/src/components/code/FileEditorPane.jsx` — добавить режим `Preview` в тумблер (пропы `previewKind`, `viewMode` расширяется значением `'preview'`).
- `frontend/package.json` / `package-lock.json` — добавить `@dbml/core`.

---

## Task 1: Backend — эндпоинт сырых байтов `GET /runs/{runId}/file/raw`

Добавить возможность отдавать бинарное содержимое файла workspace (для PNG/JPEG/GIF/WEBP/SVG preview) с угаданным `Content-Type`. Санитизация пути и guard workspace — как у существующего `GET /file`.

**Files:**
- Create: `backend/src/main/java/ru/hgd/sdlc/application/execution/result/RunRawFileResult.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunCodeViewService.java` (рядом с `readFile`, ~строки 201-227)
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/port/in/ExecutionFindUseCase.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/service/RuntimeQueryService.java` (рядом с `findRunFileContent`, ~строки 237-242)
- Modify: `backend/src/main/java/ru/hgd/sdlc/adapters/rest/runtime/RuntimeController.java` (рядом с `runCodeFile`, ~строки 423-431)
- Test: `backend/src/test/java/ru/hgd/sdlc/runtime/RunCodeEditorEndpointTest.java`

**Interfaces:**
- Consumes: `RunGitReviewCore.sanitizePath(String)`, `RunWorkspacePaths.resolveProjectRoot(RunEntity)`, `WorkspacePort.{exists,isDirectory,size,readAllBytes}` (уже существуют), `RunCodeViewService.MAX_CONTENT_BYTES` (существующая константа, package-private в том же классе).
- Produces: `RunRawFileResult(UUID runId, String path, byte[] content, String contentType, long sizeBytes, boolean tooLarge)`.
- Produces: `RunCodeViewService.readRawFile(UUID runId, String path) -> RunRawFileResult`.
- Produces: `ExecutionFindUseCase.findRunRawFile(UUID runId, String path, User user) -> RunRawFileResult`.
- Produces: `GET /runs/{runId}/file/raw?path=<rel/path>` → тело — сырые байты, заголовок `Content-Type` угадан по расширению (`image/png`, `image/jpeg`, `image/gif`, `image/webp`, `image/svg+xml`, иначе `application/octet-stream`); `404` если файл/workspace отсутствует; `400` при path traversal; `403 too_large` если файл больше `MAX_CONTENT_BYTES` (переиспользуем существующий лимит).

- [ ] **Step 1: Написать падающий тест (успешный путь + Content-Type)**

Добавить в `RunCodeEditorEndpointTest` (рядом с `fileContentWithDetectedLanguage`):

```java
@Test
void rawFileReturnsBytesWithGuessedContentType() throws Exception {
    Path repo = repo("raw");
    String baseSha = initRepoWithChanges(repo);
    // 1x1 PNG (валидный минимальный PNG-файл).
    byte[] png = java.util.Base64.getDecoder().decode(
            "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNk+A8AAQUBAScY42YAAAAASUVORK5CYII=");
    Files.write(repo.resolve("logo.png"), png);
    RunEntity run = createRun(repo, baseSha);

    MvcResult result = mockMvc.perform(get("/api/runs/{runId}/file/raw", run.getId())
                    .param("path", "logo.png")
                    .header("Authorization", "Bearer " + authToken))
            .andExpect(status().isOk())
            .andExpect(header().string("Content-Type", "image/png"))
            .andReturn();

    byte[] returned = result.getResponse().getContentAsByteArray();
    Assertions.assertArrayEquals(png, returned);
}

@Test
void rawFileGuessesSvgContentType() throws Exception {
    Path repo = repo("raw-svg");
    String baseSha = initRepoWithChanges(repo);
    Files.writeString(repo.resolve("diagram.svg"),
            "<svg xmlns=\"http://www.w3.org/2000/svg\"></svg>", StandardCharsets.UTF_8);
    RunEntity run = createRun(repo, baseSha);

    mockMvc.perform(get("/api/runs/{runId}/file/raw", run.getId())
                    .param("path", "diagram.svg")
                    .header("Authorization", "Bearer " + authToken))
            .andExpect(status().isOk())
            .andExpect(header().string("Content-Type", "image/svg+xml"));
}

@Test
void rawFileMissingReturns404() throws Exception {
    Path repo = repo("raw-missing");
    String baseSha = initRepoWithChanges(repo);
    RunEntity run = createRun(repo, baseSha);

    mockMvc.perform(get("/api/runs/{runId}/file/raw", run.getId())
                    .param("path", "does/not/exist.png")
                    .header("Authorization", "Bearer " + authToken))
            .andExpect(status().isNotFound());
}

@Test
void rawFilePathTraversalIsRejected() throws Exception {
    Path repo = repo("raw-safety");
    String baseSha = initRepoWithChanges(repo);
    RunEntity run = createRun(repo, baseSha);

    mockMvc.perform(get("/api/runs/{runId}/file/raw", run.getId())
                    .param("path", "../outside.png")
                    .header("Authorization", "Bearer " + authToken))
            .andExpect(status().isBadRequest());
}
```

Добавить импорт: `import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;`

- [ ] **Step 2: Запустить тесты — убедиться, что падают**

Run: `cd backend && ./gradlew test --tests "ru.hgd.sdlc.runtime.RunCodeEditorEndpointTest.rawFile*"`
Expected: FAIL — эндпоинт `GET /runs/{runId}/file/raw` не существует (404 not_found от Spring за отсутствием маппинга, либо 405).

- [ ] **Step 3: Создать `RunRawFileResult`**

```java
package ru.hgd.sdlc.application.execution.result;

import java.util.UUID;

/** Результат чтения сырых байтов файла workspace (бинарный preview: изображения/SVG). */
public record RunRawFileResult(
        UUID runId,
        String path,
        byte[] content,
        String contentType,
        long sizeBytes,
        boolean tooLarge
) {}
```

- [ ] **Step 4: Добавить `readRawFile` в `RunCodeViewService`**

Добавить метод сразу после `readFile` (после строки `227` — закрывающая скобка `readFile`) в
`backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunCodeViewService.java`:

```java
    private static final java.util.Map<String, String> RAW_CONTENT_TYPES = java.util.Map.ofEntries(
            java.util.Map.entry("png", "image/png"),
            java.util.Map.entry("jpg", "image/jpeg"),
            java.util.Map.entry("jpeg", "image/jpeg"),
            java.util.Map.entry("gif", "image/gif"),
            java.util.Map.entry("webp", "image/webp"),
            java.util.Map.entry("svg", "image/svg+xml")
    );

    private static String guessContentType(String path) {
        int dot = path.lastIndexOf('.');
        if (dot < 0 || dot == path.length() - 1) {
            return "application/octet-stream";
        }
        String ext = path.substring(dot + 1).toLowerCase(Locale.ROOT);
        return RAW_CONTENT_TYPES.getOrDefault(ext, "application/octet-stream");
    }

    @Transactional(readOnly = true)
    public RunRawFileResult readRawFile(UUID runId, String path) {
        RunEntity run = getRun(runId);
        String sanitized = gitReviewCore.sanitizePath(path);
        Path projectRoot = runWorkspacePaths.resolveProjectRoot(run);
        Path resolved = projectRoot.resolve(sanitized).normalize();
        if (!resolved.startsWith(projectRoot)) {
            throw new ValidationException("path escapes repository root");
        }
        if (!workspacePort.exists(resolved) || workspacePort.isDirectory(resolved)) {
            throw new NotFoundException("File not found: " + sanitized);
        }
        long size = safeSize(resolved) == null ? 0L : safeSize(resolved);
        String contentType = guessContentType(sanitized);
        if (size > MAX_CONTENT_BYTES) {
            return new RunRawFileResult(runId, sanitized, null, contentType, size, true);
        }
        try {
            byte[] content = workspacePort.readAllBytes(resolved);
            return new RunRawFileResult(runId, sanitized, content, contentType, size, false);
        } catch (IOException ex) {
            throw new ValidationException("Failed to read file content for path: " + sanitized);
        }
    }
```

(`RunRawFileResult` требует импорта — добавить `import ru.hgd.sdlc.application.execution.result.RunRawFileResult;` в блок импортов файла; `getRun`, `safeSize`, `gitReviewCore`, `workspacePort`, `runWorkspacePaths` — уже используемые в классе поля/методы, `Locale` уже импортирован.)

- [ ] **Step 5: Добавить метод в `ExecutionFindUseCase`**

```java
// в конце интерфейса, перед закрывающей `}`:
    RunRawFileResult findRunRawFile(UUID runId, String path, User user);
```

Добавить импорт `import ru.hgd.sdlc.application.execution.result.RunRawFileResult;`.

- [ ] **Step 6: Реализовать в `RuntimeQueryService`**

Рядом с `findRunFileContent` (после строки 242):

```java
    @Override
    @Transactional(readOnly = true)
    public RunRawFileResult findRunRawFile(UUID runId, String path, User user) {
        authorizationService.requireRunView(runId, user);
        return runCodeViewService.readRawFile(runId, path);
    }
```

- [ ] **Step 7: Добавить эндпоинт в `RuntimeController`**

Рядом с `runCodeFile` (после строки 431), добавить импорт `org.springframework.http.HttpHeaders`,
`org.springframework.http.MediaType`, `org.springframework.http.ResponseEntity` (если ещё не
импортированы — проверить, `HttpStatus` уже импортирован):

```java
    @GetMapping("/runs/{runId}/file/raw")
    public org.springframework.http.ResponseEntity<byte[]> runCodeFileRaw(
            @PathVariable UUID runId,
            @RequestParam("path") String path,
            @AuthenticationPrincipal User user
    ) {
        RunRawFileResult result = executionQueryUseCase.findRunRawFile(runId, path, user);
        if (result.tooLarge()) {
            throw new ru.hgd.sdlc.domain.shared.ValidationException("File is too large for raw preview: " + result.path());
        }
        return org.springframework.http.ResponseEntity.ok()
                .contentType(org.springframework.http.MediaType.parseMediaType(result.contentType()))
                .body(result.content());
    }
```

(`RunRawFileResult` доступен через `ru.hgd.sdlc.application.execution.result.*` — уже импортирован
общим wildcard-импортом `import ru.hgd.sdlc.application.execution.result.*;` в шапке файла.)

- [ ] **Step 8: Запустить тесты — убедиться, что проходят**

Run: `cd backend && ./gradlew test --tests "ru.hgd.sdlc.runtime.RunCodeEditorEndpointTest.rawFile*"`
Expected: PASS (все 4).

- [ ] **Step 9: Прогнать весь класс — регресс**

Run: `cd backend && ./gradlew test --tests "ru.hgd.sdlc.runtime.RunCodeEditorEndpointTest"`
Expected: PASS.

- [ ] **Step 10: Commit**

```bash
git add backend/src/main/java/ru/hgd/sdlc/application/execution/result/RunRawFileResult.java \
        backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunCodeViewService.java \
        backend/src/main/java/ru/hgd/sdlc/application/execution/port/in/ExecutionFindUseCase.java \
        backend/src/main/java/ru/hgd/sdlc/application/execution/service/RuntimeQueryService.java \
        backend/src/main/java/ru/hgd/sdlc/adapters/rest/runtime/RuntimeController.java \
        backend/src/test/java/ru/hgd/sdlc/runtime/RunCodeEditorEndpointTest.java
git commit -m "feat(backend): GET /runs/{id}/file/raw returns raw bytes with guessed content-type"
```

---

## Task 2: Frontend — `loadRaw` в data source

Добавить в `runCodeDataSource.js` метод `loadRaw(path)`, возвращающий `Blob`. `apiRequest` не умеет
работать с бинарными телами (он либо парсит JSON, либо возвращает текст) — поэтому `loadRaw` делает
прямой `fetch` с Bearer-токеном из `localStorage`, минуя `apiRequest`.

**Files:**
- Modify: `frontend/src/components/code/runCodeDataSource.js`
- Test: `frontend/src/components/code/runCodeDataSource.test.js` (создать)

**Interfaces:**
- Produces: `createRunCodeDataSource(runId).loadRaw(path) -> Promise<Blob>`, запрашивает
  `GET /api/runs/${runId}/file/raw?path=<enc(path)>` с заголовком `Authorization: Bearer <token>`
  (токен из `localStorage.getItem('authToken')`); при не-ok статусе бросает `Error` с текстом тела ответа.

- [ ] **Step 1: Написать падающий тест**

Create `frontend/src/components/code/runCodeDataSource.test.js`:

```js
import { describe, it, expect, vi, beforeEach, afterEach } from 'vitest';
import { createRunCodeDataSource } from './runCodeDataSource.js';

describe('runCodeDataSource.loadRaw', () => {
  const runId = 'run-1';
  let fetchMock;

  beforeEach(() => {
    localStorage.setItem('authToken', 'TOKEN123');
    fetchMock = vi.fn();
    vi.stubGlobal('fetch', fetchMock);
  });

  afterEach(() => {
    localStorage.removeItem('authToken');
    vi.unstubAllGlobals();
  });

  it('делает прямой fetch с Bearer-токеном и возвращает blob', async () => {
    const blob = new Blob(['binary-bytes'], { type: 'image/png' });
    fetchMock.mockResolvedValue({
      ok: true,
      status: 200,
      blob: () => Promise.resolve(blob),
    });

    const ds = createRunCodeDataSource(runId);
    const result = await ds.loadRaw('assets/logo.png');

    expect(fetchMock).toHaveBeenCalledWith(
      '/api/runs/run-1/file/raw?path=assets%2Flogo.png',
      expect.objectContaining({
        headers: expect.objectContaining({ Authorization: 'Bearer TOKEN123' }),
      }),
    );
    expect(result).toBe(blob);
  });

  it('бросает ошибку при не-ok ответе', async () => {
    fetchMock.mockResolvedValue({
      ok: false,
      status: 404,
      text: () => Promise.resolve('not_found: File not found'),
    });

    const ds = createRunCodeDataSource(runId);
    await expect(ds.loadRaw('missing.png')).rejects.toThrow(/not_found/);
  });
});
```

- [ ] **Step 2: Запустить — убедиться, что падает**

Run: `cd frontend && npx vitest run src/components/code/runCodeDataSource.test.js`
Expected: FAIL — `loadRaw` не определён (`ds.loadRaw is not a function`).

- [ ] **Step 3: Реализовать `loadRaw`**

В `frontend/src/components/code/runCodeDataSource.js` добавить в возвращаемый объект (после
`loadFile`):

```js
    loadRaw(path) {
      const token = localStorage.getItem('authToken');
      const headers = {};
      if (token) headers.Authorization = `Bearer ${token}`;
      return fetch(`/api/runs/${runId}/file/raw?path=${enc(path)}`, { headers })
        .then(async (response) => {
          if (!response.ok) {
            const message = await response.text();
            throw new Error(message || response.statusText);
          }
          return response.blob();
        });
    },
```

- [ ] **Step 4: Запустить — убедиться, что проходит**

Run: `cd frontend && npx vitest run src/components/code/runCodeDataSource.test.js`
Expected: PASS (оба теста).

- [ ] **Step 5: Commit**

```bash
git add frontend/src/components/code/runCodeDataSource.js frontend/src/components/code/runCodeDataSource.test.js
git commit -m "feat(frontend): loadRaw fetches binary file bytes via direct fetch (apiRequest can't do blobs)"
```

---

## Task 3: Вынести `MermaidBlock` в переиспользуемый модуль

`MermaidBlock` сейчас объявлен внутри `frontend/src/components/MarkdownPreview.jsx` (~строка 35) и не
переиспользуется вне markdown-рендера. Выносим его в `components/code/MermaidBlock.jsx`, чтобы им мог
пользоваться standalone `.mmd`-preview и DBML→mermaid preview, не утаскивая за собой весь
`react-markdown`.

**Files:**
- Create: `frontend/src/components/code/MermaidBlock.jsx`
- Create: `frontend/src/components/code/MermaidBlock.test.jsx`
- Modify: `frontend/src/components/MarkdownPreview.jsx`

**Interfaces:**
- Produces: `export default function MermaidBlock({ chart: string })` — рендерит SVG-диаграмму через
  `mermaid.render`, локальную ошибку парсинга показывает как `<pre>` с исходным текстом + текст ошибки
  (то же поведение, что было внутри `MarkdownPreview.jsx`), не пробрасывает исключение наружу.
- Consumes (в `MarkdownPreview.jsx`): `import MermaidBlock from './code/MermaidBlock.jsx';`.

- [ ] **Step 1: Написать падающий smoke-тест**

Create `frontend/src/components/code/MermaidBlock.test.jsx`:

```jsx
import { describe, it, expect, vi } from 'vitest';
import { render, screen, waitFor } from '@testing-library/react';
import MermaidBlock from './MermaidBlock.jsx';

const renderMock = vi.fn();
vi.mock('mermaid', () => ({
  default: {
    initialize: vi.fn(),
    setParseErrorHandler: vi.fn(),
    render: (...args) => renderMock(...args),
  },
}));

describe('MermaidBlock', () => {
  it('рендерит SVG, полученный от mermaid.render', async () => {
    renderMock.mockResolvedValue({ svg: '<svg data-testid="mermaid-svg"></svg>', bindFunctions: undefined });
    const { container } = render(<MermaidBlock chart="graph TD; A-->B;" />);
    await waitFor(() => {
      expect(container.querySelector('[data-testid="mermaid-svg"]')).not.toBeNull();
    });
  });

  it('показывает локальную ошибку без падения компонента при синтаксической ошибке', async () => {
    renderMock.mockRejectedValue(new Error('Parse error: syntax error in text'));
    render(<MermaidBlock chart="not a diagram" />);
    await waitFor(() => {
      expect(screen.getByText(/Mermaid syntax error/i)).toBeInTheDocument();
    });
  });
});
```

- [ ] **Step 2: Запустить — убедиться, что падает**

Run: `cd frontend && npx vitest run src/components/code/MermaidBlock.test.jsx`
Expected: FAIL — модуль `./MermaidBlock.jsx` не существует.

- [ ] **Step 3: Создать `MermaidBlock.jsx` (перенос кода из `MarkdownPreview.jsx`)**

Create `frontend/src/components/code/MermaidBlock.jsx`:

```jsx
import { useEffect, useRef, useState } from 'react';

let mermaidModulePromise = null;
let mermaidConfigured = false;

function formatMermaidError(error) {
  const raw = error instanceof Error ? error.message : String(error ?? 'Unknown Mermaid error');
  if (/syntax error in text/i.test(raw)) {
    return 'Mermaid syntax error. Check diagram definition.';
  }
  return raw;
}

async function getMermaid() {
  if (!mermaidModulePromise) {
    mermaidModulePromise = import('mermaid').then((module) => module.default);
  }
  const mermaid = await mermaidModulePromise;
  if (!mermaidConfigured) {
    mermaid.initialize({
      startOnLoad: false,
      theme: 'default',
      securityLevel: 'loose',
      suppressErrorRendering: true,
    });
    // Keep parser errors local to the component; do not render global Mermaid error output.
    mermaid.setParseErrorHandler(() => {});
    mermaidConfigured = true;
  }
  return mermaid;
}

/**
 * Renders a single Mermaid diagram from its source text. Shared by MarkdownPreview
 * (fenced ```mermaid blocks), standalone .mmd/.mermaid file preview and DBML→mermaid
 * preview, so it lives independently of the markdown renderer.
 */
export default function MermaidBlock({ chart }) {
  const containerRef = useRef(null);
  const [error, setError] = useState('');

  useEffect(() => {
    let cancelled = false;

    const renderChart = async () => {
      if (!containerRef.current) {
        return;
      }
      containerRef.current.innerHTML = '';
      setError('');
      try {
        const mermaid = await getMermaid();
        const id = `code-mermaid-${Date.now()}-${Math.random().toString(16).slice(2)}`;
        const { svg, bindFunctions } = await mermaid.render(id, chart);
        if (cancelled || !containerRef.current) {
          return;
        }
        containerRef.current.innerHTML = svg;
        if (typeof bindFunctions === 'function') {
          bindFunctions(containerRef.current);
        }
      } catch (err) {
        if (cancelled) {
          return;
        }
        setError(formatMermaidError(err));
      }
    };

    void renderChart();
    return () => {
      cancelled = true;
    };
  }, [chart]);

  if (error) {
    return (
      <div className="human-gate-mermaid-error">
        <pre className="frontmatter-block" style={{ marginBottom: 8 }}>{chart}</pre>
        <p className="human-gate-mermaid-error-text">{error}</p>
      </div>
    );
  }

  return <div ref={containerRef} className="human-gate-mermaid" />;
}
```

- [ ] **Step 4: Обновить `MarkdownPreview.jsx` — удалить локальный `MermaidBlock`, импортировать вынесенный**

В `frontend/src/components/MarkdownPreview.jsx`:

Заменить импорты (строки 1-3) на:

```jsx
import { useMemo } from 'react';
import ReactMarkdown from 'react-markdown';
import remarkGfm from 'remark-gfm';
import MermaidBlock from './code/MermaidBlock.jsx';
```

Удалить весь блок кода из старой версии файла — строки 5-83 (переменные `mermaidModulePromise`,
`mermaidConfigured`, функции `formatMermaidError`, `getMermaid`, компонент `MermaidBlock`) — этот код
теперь целиком живёт в `components/code/MermaidBlock.jsx`. Остаётся только `export default function
MarkdownPreview(...)` (используется без изменений — он уже вызывает `<MermaidBlock chart={value} />`
внутри `code(...)`-рендерера, и после замены импорта это резолвится на вынесенный модуль).

Итоговый файл `frontend/src/components/MarkdownPreview.jsx`:

```jsx
import { useMemo } from 'react';
import ReactMarkdown from 'react-markdown';
import remarkGfm from 'remark-gfm';
import MermaidBlock from './code/MermaidBlock.jsx';

export default function MarkdownPreview({ markdown = '', className = '' }) {
  const content = useMemo(() => String(markdown ?? ''), [markdown]);
  const classes = ['markdown-preview', className].filter(Boolean).join(' ');

  return (
    <div className={classes}>
      <ReactMarkdown
        remarkPlugins={[remarkGfm]}
        components={{
          code({ inline, node, className: codeClassName, children, ...props }) {
            const languageMatch = /language-([a-z0-9_-]+)/i.exec(codeClassName || '');
            const language = (languageMatch?.[1] || '').toLowerCase();
            const value = String(children ?? '').replace(/\n$/, '');
            const spansMultipleLines = !!(
              node?.position?.start?.line
              && node?.position?.end?.line
              && node.position.end.line > node.position.start.line
            );
            const isInlineCode = inline === true || (inline == null && !codeClassName && !spansMultipleLines);

            if (!isInlineCode && language === 'mermaid') {
              return <MermaidBlock chart={value} />;
            }
            if (!isInlineCode) {
              return (
                <pre className="human-gate-markdown-code">
                  <code className={codeClassName} {...props}>{value}</code>
                </pre>
              );
            }
            return <code className={`human-gate-markdown-inline-code ${codeClassName || ''}`.trim()} {...props}>{value}</code>;
          },
          a({ href, children, ...props }) {
            return (
              <a href={href} target="_blank" rel="noreferrer" {...props}>
                {children}
              </a>
            );
          },
        }}
      >
        {content}
      </ReactMarkdown>
    </div>
  );
}
```

- [ ] **Step 5: Запустить тесты — убедиться, что проходят**

Run: `cd frontend && npx vitest run src/components/code/MermaidBlock.test.jsx`
Expected: PASS (оба теста).

- [ ] **Step 6: Прогнать существующие тесты, использующие `MarkdownPreview`**

Run: `cd frontend && npx vitest run --grep "Markdown"`
Expected: PASS — поведение `MarkdownPreview` не изменилось (mermaid-фенсы по-прежнему рендерятся через
`MermaidBlock`, только теперь импортированный). Если grep не находит существующих тестов
`MarkdownPreview` — это ожидаемо (файл мог не иметь прямых unit-тестов до этой фазы); в этом случае
достаточно сборки без ошибок (Step 7).

- [ ] **Step 7: Сборка фронта — нет сломанных импортов**

Run: `cd frontend && npm run test:build`
Expected: build успешен.

- [ ] **Step 8: Commit**

```bash
git add frontend/src/components/code/MermaidBlock.jsx \
        frontend/src/components/code/MermaidBlock.test.jsx \
        frontend/src/components/MarkdownPreview.jsx
git commit -m "refactor(frontend): extract MermaidBlock into reusable components/code module"
```

---

## Task 4: `@dbml/core` — установка и `dbmlToMermaid` преобразование

Устанавливаем единственную новую зависимость фазы и пишем чистую функцию, конвертирующую распарсенный
DBML в текст диаграммы mermaid `erDiagram`. Неподдержанные конструкции (enum-блоки, сложные indexes)
игнорируются с предупреждением, а не роняют преобразование.

**Files:**
- Modify: `frontend/package.json`, `frontend/package-lock.json`
- Create: `frontend/src/components/code/dbmlToMermaid.js`
- Create: `frontend/src/components/code/dbmlToMermaid.test.js`

**Interfaces:**
- Produces: `dbmlToMermaid(dbmlSource: string) -> { chart: string, warnings: string[] }`. Бросает
  `Error('DBML parse error: <message>')` только при полностью невалидном DBML (парсер `@dbml/core` не
  смог построить модель); частично неподдержанные конструкции (enum, composite indexes) не бросают —
  попадают в `warnings`.

- [ ] **Step 1: Установить `@dbml/core`**

Run: `cd frontend && npm install @dbml/core@^3.14.1`
Expected: `package.json`/`package-lock.json` обновлены, добавлена запись `"@dbml/core": "^3.14.1"` в
`dependencies`.

- [ ] **Step 2: Написать падающий тест**

Create `frontend/src/components/code/dbmlToMermaid.test.js`:

```js
import { describe, it, expect } from 'vitest';
import { dbmlToMermaid } from './dbmlToMermaid.js';

describe('dbmlToMermaid', () => {
  it('конвертирует простые таблицы и связь в mermaid erDiagram', () => {
    const dbml = `
Table users {
  id int [pk]
  email varchar
}

Table posts {
  id int [pk]
  user_id int
  title varchar
}

Ref: posts.user_id > users.id
`;
    const { chart, warnings } = dbmlToMermaid(dbml);
    expect(chart).toMatch(/^erDiagram/);
    expect(chart).toContain('users');
    expect(chart).toContain('posts');
    expect(chart).toContain('||--o{');
    expect(warnings).toEqual([]);
  });

  it('невалидный DBML бросает понятную ошибку, а не падает молча', () => {
    expect(() => dbmlToMermaid('Table { garbage')).toThrow(/DBML parse error/);
  });

  it('enum-блоки игнорируются с предупреждением, но не роняют преобразование', () => {
    const dbml = `
Enum status {
  active
  inactive
}

Table users {
  id int [pk]
  status status
}
`;
    const { chart, warnings } = dbmlToMermaid(dbml);
    expect(chart).toMatch(/^erDiagram/);
    expect(chart).toContain('users');
    expect(warnings.some((w) => /enum/i.test(w))).toBe(true);
  });
});
```

- [ ] **Step 3: Запустить — убедиться, что падает**

Run: `cd frontend && npx vitest run src/components/code/dbmlToMermaid.test.js`
Expected: FAIL — модуль `./dbmlToMermaid.js` не существует.

- [ ] **Step 4: Реализовать `dbmlToMermaid`**

Create `frontend/src/components/code/dbmlToMermaid.js`:

```js
import { Parser } from '@dbml/core';

function sanitizeIdentifier(name) {
  return String(name ?? '').replace(/[^A-Za-z0-9_]/g, '_') || 'table';
}

function mermaidFieldType(fieldType) {
  const raw = (fieldType?.type_name || fieldType?.typeName || 'string').toString();
  // mermaid erDiagram field types must be a single token without spaces/parentheses.
  return raw.replace(/[^A-Za-z0-9_]/g, '_') || 'string';
}

function relationSymbol(relation) {
  // DBML relation tokens: '1' (one), '*' (many), etc. Mermaid ER cardinality:
  // one-and-only-one: ||   zero-or-many: o{   one-or-many: |{   zero-or-one: o|
  switch (relation) {
    case '1':
      return '||';
    case '*':
      return 'o{';
    default:
      return '||';
  }
}

/**
 * Parses DBML source into a Mermaid `erDiagram` definition. Unsupported DBML constructs
 * (enum blocks, composite/complex indexes, table groups) are skipped and reported as
 * warnings instead of failing the whole preview.
 *
 * @param {string} dbmlSource
 * @returns {{ chart: string, warnings: string[] }}
 */
export function dbmlToMermaid(dbmlSource) {
  const parser = new Parser();
  let database;
  try {
    database = parser.parse(dbmlSource, 'dbml');
  } catch (err) {
    const message = err instanceof Error ? err.message : String(err);
    throw new Error(`DBML parse error: ${message}`);
  }

  const warnings = [];
  const schema = database?.schemas?.[0];
  const tables = schema?.tables || [];
  const refs = schema?.refs || [];
  const enums = schema?.enums || [];

  if (enums.length > 0) {
    warnings.push(`Skipped ${enums.length} enum definition(s) — not representable in erDiagram.`);
  }

  const lines = ['erDiagram'];

  for (const table of tables) {
    const tableName = sanitizeIdentifier(table.name);
    lines.push(`  ${tableName} {`);
    for (const field of table.fields || []) {
      const type = mermaidFieldType(field.type);
      const fieldName = sanitizeIdentifier(field.name);
      const attrs = [];
      if (field.pk) attrs.push('PK');
      if (field.not_null === false) attrs.push('nullable');
      const suffix = attrs.length > 0 ? ` ${attrs.join(',')}` : '';
      lines.push(`    ${type} ${fieldName}${suffix}`);
    }
    lines.push('  }');
  }

  for (const ref of refs) {
    const endpoints = ref.endpoints || [];
    if (endpoints.length !== 2) {
      warnings.push('Skipped a ref with unsupported endpoint count (expected exactly 2).');
      continue;
    }
    const [from, to] = endpoints;
    const fromTable = sanitizeIdentifier(from?.tableName);
    const toTable = sanitizeIdentifier(to?.tableName);
    const fromSymbol = relationSymbol(from?.relation);
    const toSymbol = relationSymbol(to?.relation);
    lines.push(`  ${toTable} ${toSymbol}--${fromSymbol} ${fromTable} : "has"`);
  }

  return { chart: lines.join('\n'), warnings };
}
```

- [ ] **Step 5: Запустить — убедиться, что проходит**

Run: `cd frontend && npx vitest run src/components/code/dbmlToMermaid.test.js`
Expected: PASS (все 3). Если реальная форма `database.schemas[0].refs[].endpoints[].relation` в
установленной версии `@dbml/core` отличается (проверить через `console.log(JSON.stringify(database,
null, 2))` во временном скрипте, если тест падает на несовпадении строки `||--o{`) — скорректировать
`relationSymbol`/маппинг полей под фактическую структуру объекта, сохранив контракт функции
(`{ chart, warnings }`) и требование не падать на enum/composite index.

- [ ] **Step 6: Commit**

```bash
git add frontend/package.json frontend/package-lock.json \
        frontend/src/components/code/dbmlToMermaid.js \
        frontend/src/components/code/dbmlToMermaid.test.js
git commit -m "feat(frontend): add @dbml/core dependency and DBML-to-mermaid erDiagram conversion"
```

---

## Task 5: `FilePreview` — диспетчер рендера по расширению

Единая точка выбора preview-рендера: markdown → `MarkdownPreview`, `.mmd`/`.mermaid` → `MermaidBlock`,
`.dbml` → `dbmlToMermaid` → `MermaidBlock`, изображения → `<img src=blobURL>` из `loadRaw`.

**Files:**
- Create: `frontend/src/components/code/FilePreview.jsx`
- Create: `frontend/src/components/code/FilePreview.test.jsx`

**Interfaces:**
- Consumes: `MarkdownPreview` (default export, `frontend/src/components/MarkdownPreview.jsx`),
  `MermaidBlock` (Task 3), `dbmlToMermaid` (Task 4), `dataSource.loadRaw(path) -> Promise<Blob>`
  (Task 2), `dataSource.loadFile(path) -> Promise<{ content, ... }>` (существует).
- Produces: `export function previewKindForPath(path) -> 'markdown' | 'mermaid' | 'dbml' | 'image' |
  null` — чистая функция определения поддерживаемого preview-формата по расширению (используется и
  здесь, и в `FileEditorPane` для показа/скрытия таба Preview).
- Produces: `export default function FilePreview({ path, dataSource })` — сам грузит нужные данные
  (`loadFile` для текстовых форматов, `loadRaw` для изображений) и рендерит соответствующий блок;
  показывает локальную ошибку (не падает), если `previewKindForPath(path)` вернул `null` — рендерит
  `null` (вызывающий код должен был скрыть таб Preview заранее через `previewKindForPath`).

- [ ] **Step 1: Написать падающий тест**

Create `frontend/src/components/code/FilePreview.test.jsx`:

```jsx
import { describe, it, expect, vi, beforeEach } from 'vitest';
import { render, screen, waitFor } from '@testing-library/react';
import FilePreview, { previewKindForPath } from './FilePreview.jsx';

vi.mock('../MarkdownPreview.jsx', () => ({
  __esModule: true,
  default: ({ markdown }) => <div data-testid="markdown-preview">{markdown}</div>,
}));
vi.mock('./MermaidBlock.jsx', () => ({
  __esModule: true,
  default: ({ chart }) => <div data-testid="mermaid-block">{chart}</div>,
}));
vi.mock('./dbmlToMermaid.js', () => ({
  dbmlToMermaid: vi.fn(() => ({ chart: 'erDiagram\n  users {\n    int id\n  }', warnings: [] })),
}));

describe('previewKindForPath', () => {
  it('распознаёт поддерживаемые расширения', () => {
    expect(previewKindForPath('README.md')).toBe('markdown');
    expect(previewKindForPath('notes.markdown')).toBe('markdown');
    expect(previewKindForPath('flow.mmd')).toBe('mermaid');
    expect(previewKindForPath('flow.mermaid')).toBe('mermaid');
    expect(previewKindForPath('schema.dbml')).toBe('dbml');
    expect(previewKindForPath('logo.png')).toBe('image');
    expect(previewKindForPath('photo.JPG')).toBe('image');
    expect(previewKindForPath('anim.gif')).toBe('image');
    expect(previewKindForPath('pic.webp')).toBe('image');
    expect(previewKindForPath('icon.svg')).toBe('image');
  });

  it('возвращает null для неподдерживаемых расширений', () => {
    expect(previewKindForPath('App.java')).toBeNull();
    expect(previewKindForPath('data.json')).toBeNull();
    expect(previewKindForPath(null)).toBeNull();
  });
});

function makeDataSource(overrides = {}) {
  return {
    loadFile: vi.fn().mockResolvedValue({ content: '# Hello', language: 'markdown', hash: 'H1' }),
    loadRaw: vi.fn().mockResolvedValue(new Blob(['bytes'], { type: 'image/png' })),
    ...overrides,
  };
}

describe('FilePreview', () => {
  beforeEach(() => {
    global.URL.createObjectURL = vi.fn(() => 'blob:mock-url');
    global.URL.revokeObjectURL = vi.fn();
  });

  it('рендерит MarkdownPreview для .md через loadFile', async () => {
    const ds = makeDataSource();
    render(<FilePreview path="README.md" dataSource={ds} />);
    await waitFor(() => expect(screen.getByTestId('markdown-preview')).toBeInTheDocument());
    expect(ds.loadFile).toHaveBeenCalledWith('README.md');
    expect(screen.getByTestId('markdown-preview')).toHaveTextContent('# Hello');
  });

  it('рендерит MermaidBlock для .mmd через loadFile (standalone)', async () => {
    const ds = makeDataSource({ loadFile: vi.fn().mockResolvedValue({ content: 'graph TD; A-->B;' }) });
    render(<FilePreview path="flow.mmd" dataSource={ds} />);
    await waitFor(() => expect(screen.getByTestId('mermaid-block')).toBeInTheDocument());
    expect(screen.getByTestId('mermaid-block')).toHaveTextContent('graph TD; A-->B;');
  });

  it('рендерит MermaidBlock из dbmlToMermaid для .dbml', async () => {
    const ds = makeDataSource({ loadFile: vi.fn().mockResolvedValue({ content: 'Table users { id int }' }) });
    render(<FilePreview path="schema.dbml" dataSource={ds} />);
    await waitFor(() => expect(screen.getByTestId('mermaid-block')).toBeInTheDocument());
    expect(screen.getByTestId('mermaid-block')).toHaveTextContent('erDiagram');
  });

  it('рендерит img с blob src для изображений через loadRaw', async () => {
    const ds = makeDataSource();
    render(<FilePreview path="assets/logo.png" dataSource={ds} />);
    await waitFor(() => expect(screen.getByRole('img')).toBeInTheDocument());
    expect(ds.loadRaw).toHaveBeenCalledWith('assets/logo.png');
    expect(screen.getByRole('img')).toHaveAttribute('src', 'blob:mock-url');
  });

  it('svg тоже рендерится через img+blob (скрипты внутри не исполняются)', async () => {
    const ds = makeDataSource({ loadRaw: vi.fn().mockResolvedValue(new Blob(['<svg></svg>'], { type: 'image/svg+xml' })) });
    render(<FilePreview path="diagram.svg" dataSource={ds} />);
    await waitFor(() => expect(screen.getByRole('img')).toBeInTheDocument());
    expect(ds.loadRaw).toHaveBeenCalledWith('diagram.svg');
  });

  it('невалидный DBML показывает локальную ошибку, не падает', async () => {
    const { dbmlToMermaid } = await import('./dbmlToMermaid.js');
    dbmlToMermaid.mockImplementationOnce(() => { throw new Error('DBML parse error: unexpected token'); });
    const ds = makeDataSource({ loadFile: vi.fn().mockResolvedValue({ content: 'garbage' }) });
    render(<FilePreview path="broken.dbml" dataSource={ds} />);
    await waitFor(() => expect(screen.getByText(/DBML parse error/i)).toBeInTheDocument());
  });
});
```

- [ ] **Step 2: Запустить — убедиться, что падает**

Run: `cd frontend && npx vitest run src/components/code/FilePreview.test.jsx`
Expected: FAIL — модуль `./FilePreview.jsx` не существует.

- [ ] **Step 3: Реализовать `FilePreview`**

Create `frontend/src/components/code/FilePreview.jsx`:

```jsx
import { useEffect, useState } from 'react';
import { Alert, Spin } from 'antd';
import MarkdownPreview from '../MarkdownPreview.jsx';
import MermaidBlock from './MermaidBlock.jsx';
import { dbmlToMermaid } from './dbmlToMermaid.js';

const IMAGE_EXTENSIONS = new Set(['png', 'jpg', 'jpeg', 'gif', 'webp', 'svg']);

function extensionOf(path) {
  if (!path) return '';
  const dot = path.lastIndexOf('.');
  if (dot < 0 || dot === path.length - 1) return '';
  return path.slice(dot + 1).toLowerCase();
}

/**
 * Determines which preview renderer (if any) applies to a file path, based on its
 * extension. Returns null when the file has no preview support — callers use this to
 * decide whether to show the Preview tab at all.
 */
export function previewKindForPath(path) {
  const ext = extensionOf(path);
  if (ext === 'md' || ext === 'markdown') return 'markdown';
  if (ext === 'mmd' || ext === 'mermaid') return 'mermaid';
  if (ext === 'dbml') return 'dbml';
  if (IMAGE_EXTENSIONS.has(ext)) return 'image';
  return null;
}

function ImagePreview({ path, dataSource }) {
  const [blobUrl, setBlobUrl] = useState(null);
  const [error, setError] = useState('');

  useEffect(() => {
    let cancelled = false;
    let currentUrl = null;
    setError('');
    setBlobUrl(null);
    dataSource.loadRaw(path).then((blob) => {
      if (cancelled) return;
      currentUrl = URL.createObjectURL(blob);
      setBlobUrl(currentUrl);
    }).catch((err) => {
      if (!cancelled) setError(err?.message || 'Failed to load image');
    });
    return () => {
      cancelled = true;
      if (currentUrl) URL.revokeObjectURL(currentUrl);
    };
  }, [path, dataSource]);

  if (error) {
    return <Alert type="error" showIcon message="Preview error" description={error} />;
  }
  if (!blobUrl) {
    return <Spin />;
  }
  return <img src={blobUrl} alt={path} style={{ maxWidth: '100%', maxHeight: '100%', objectFit: 'contain' }} />;
}

function TextBasedPreview({ path, kind, dataSource }) {
  const [content, setContent] = useState(null);
  const [error, setError] = useState('');

  useEffect(() => {
    let cancelled = false;
    setError('');
    setContent(null);
    dataSource.loadFile(path).then((data) => {
      if (!cancelled) setContent(data?.content ?? '');
    }).catch((err) => {
      if (!cancelled) setError(err?.message || 'Failed to load file');
    });
    return () => { cancelled = true; };
  }, [path, dataSource]);

  if (error) {
    return <Alert type="error" showIcon message="Preview error" description={error} />;
  }
  if (content == null) {
    return <Spin />;
  }
  if (kind === 'markdown') {
    return <MarkdownPreview markdown={content} />;
  }
  if (kind === 'mermaid') {
    return <MermaidBlock chart={content} />;
  }
  if (kind === 'dbml') {
    try {
      const { chart, warnings } = dbmlToMermaid(content);
      return (
        <div>
          {warnings.length > 0 && (
            <Alert
              type="warning"
              showIcon
              style={{ marginBottom: 8 }}
              message="Some DBML constructs were skipped"
              description={warnings.join(' ')}
            />
          )}
          <MermaidBlock chart={chart} />
        </div>
      );
    } catch (err) {
      return <Alert type="error" showIcon message="Preview error" description={err?.message || 'Invalid DBML'} />;
    }
  }
  return null;
}

/**
 * Dispatches to the right renderer for a file's preview tab, based on its extension:
 * markdown+mermaid fences, standalone .mmd/.mermaid, .dbml (converted to a mermaid
 * erDiagram), and raster/vector images rendered via a blob-backed <img>.
 */
export default function FilePreview({ path, dataSource }) {
  const kind = previewKindForPath(path);
  if (!kind) {
    return null;
  }
  if (kind === 'image') {
    return <ImagePreview path={path} dataSource={dataSource} />;
  }
  return <TextBasedPreview path={path} kind={kind} dataSource={dataSource} />;
}
```

- [ ] **Step 4: Запустить — убедиться, что проходит**

Run: `cd frontend && npx vitest run src/components/code/FilePreview.test.jsx`
Expected: PASS (все тесты — 2 в `previewKindForPath` + 6 в `FilePreview`).

- [ ] **Step 5: Commit**

```bash
git add frontend/src/components/code/FilePreview.jsx frontend/src/components/code/FilePreview.test.jsx
git commit -m "feat(frontend): FilePreview dispatches markdown/mermaid/dbml/image renderers by extension"
```

---

## Task 6: Тумблер `Preview` в `FileEditorPane`

Добавить третий режим тумблера `Diff | Source | Preview` в правый пейн код-поверхности. `Preview`
показывается только когда `previewKindForPath(selectedPath)` не `null`; `Diff` — только когда файл
изменён (как и раньше — `viewMode === 'diff'` доступен). Переключение табов — локальный state пейна;
режим `Preview` не завязан на `viewMode`/`editMode` хука (это read-only рендер поверх содержимого,
независимый от dirty-буфера редактирования).

**Files:**
- Modify: `frontend/src/components/code/FileEditorPane.jsx`
- Test: `frontend/src/components/code/FileEditorPane.test.jsx` (расширить существующий из Фазы 1)

**Interfaces:**
- Consumes: `previewKindForPath` и `FilePreview` (Task 5, `./FilePreview.jsx`).
- Produces: `FileEditorPane` получает новый обязательный проп `dataSource` (нужен `FilePreview` для
  `loadFile`/`loadRaw`) и опциональный `hasChanges: boolean` (есть ли изменённая версия файла — то
  есть доступен ли таб `Diff`; по умолчанию `true` для обратной совместимости, но `CodeChangesWorkbench`
  из Фазы 1 будет передавать явное значение — см. Task 7). Внутренний state `activeTab: 'diff' |
  'source' | 'preview'`, синхронизируется с `viewMode` хука через `useEffect` при смене файла (диф →
  таб `diff` по умолчанию, файл без диффа → `source`).

- [ ] **Step 1: Написать падающие тесты (расширение существующего файла тестов)**

В `frontend/src/components/code/FileEditorPane.test.jsx` (файл уже существует после Фазы 1) добавить
мок `FilePreview` в шапку и новые тесты в конец `describe('FileEditorPane', ...)`:

```jsx
// добавить рядом с существующими vi.mock(...) в шапке файла:
vi.mock('./FilePreview.jsx', () => ({
  __esModule: true,
  default: ({ path }) => <div data-testid="file-preview">preview:{path}</div>,
  previewKindForPath: (path) => {
    if (!path) return null;
    if (path.endsWith('.md')) return 'markdown';
    if (path.endsWith('.png')) return 'image';
    return null;
  },
}));

// новые тесты (добавить в конец describe-блока):
it('показывает таб Preview для preview-форматов и рендерит FilePreview при выборе', () => {
  render(<FileEditorPane {...base} selectedPath="README.md" dataSource={{}} />);
  const previewTab = screen.getByRole('button', { name: /preview/i });
  expect(previewTab).toBeInTheDocument();
  fireEvent.click(previewTab);
  expect(screen.getByTestId('file-preview')).toHaveTextContent('preview:README.md');
});

it('не показывает таб Preview для файлов без поддержки preview', () => {
  render(<FileEditorPane {...base} selectedPath="App.java" dataSource={{}} />);
  expect(screen.queryByRole('button', { name: /preview/i })).toBeNull();
});

it('не показывает таб Diff когда у файла нет изменений', () => {
  render(<FileEditorPane {...base} selectedPath="README.md" dataSource={{}} hasChanges={false} />);
  expect(screen.queryByRole('button', { name: /^diff$/i })).toBeNull();
});
```

(Существующие тесты Фазы 1 — `Save задизейблен...`, `Save активен...`, `в readonly-режиме...` —
остаются без изменений и должны продолжать проходить; они используют `base`, дополним `base`
пропом `dataSource: {}` — см. Step 3.)

- [ ] **Step 2: Запустить — убедиться, что падает**

Run: `cd frontend && npx vitest run src/components/code/FileEditorPane.test.jsx`
Expected: FAIL — новых тестов на таб Preview ещё нет в реализации (`screen.getByRole('button', {
name: /preview/i })` не найден).

- [ ] **Step 3: Обновить `base` в тесте — добавить `dataSource`**

В `frontend/src/components/code/FileEditorPane.test.jsx` обновить объект `base`:

```jsx
const base = {
  selectedPath: 'README.md', viewMode: 'file',
  viewData: { content: 'hello', language: 'markdown', hash: 'H1' },
  diffMode: 'side-by-side', onDiffModeChange: () => {},
  editMode: 'direct-save', editedContent: 'hello', isDirty: false,
  onEdit: vi.fn(), onSave: vi.fn(), onRevert: vi.fn(), saving: false, saveError: '',
  dataSource: {}, hasChanges: true,
};
```

- [ ] **Step 4: Добавить тумблер и таб Preview в `FileEditorPane.jsx`**

Переписать `frontend/src/components/code/FileEditorPane.jsx` (файл создан в Фазе 1 — расширяем его):

```jsx
import { useEffect, useState } from 'react';
import { Button, Segmented, Space, Typography } from 'antd';
import DiffViewer from './DiffViewer.jsx';
import FilePreview, { previewKindForPath } from './FilePreview.jsx';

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

/**
 * Правый пейн код-поверхности: тумблер Diff | Source | Preview, заголовок с diff-режимом
 * и Save/Revert + просмотрщик/редактор/preview.
 *
 * `Diff` доступен только когда у файла есть изменения (`hasChanges`); `Preview` — только
 * для форматов, распознаваемых `previewKindForPath` (markdown/mermaid/dbml/image).
 */
export default function FileEditorPane({
  selectedPath, viewMode, viewData, diffMode, onDiffModeChange,
  editMode = 'readonly', editedContent, isDirty = false,
  onEdit, onSave, onRevert, saving = false, saveError = '',
  dataSource, hasChanges = true,
}) {
  const editable = editMode !== 'readonly';
  const showEditActions = editable && viewMode !== undefined && !!selectedPath;
  const previewKind = previewKindForPath(selectedPath);
  const canPreview = !!previewKind;
  const canDiff = hasChanges && !!selectedPath;

  const defaultTab = viewMode === 'diff' && canDiff ? 'diff' : 'source';
  const [activeTab, setActiveTab] = useState(defaultTab);

  // Reset to a sensible tab whenever the selected file (or its capabilities) changes.
  useEffect(() => {
    if (activeTab === 'diff' && !canDiff) {
      setActiveTab('source');
    } else if (activeTab === 'preview' && !canPreview) {
      setActiveTab('source');
    } else {
      setActiveTab(viewMode === 'diff' && canDiff ? 'diff' : (activeTab === 'preview' ? 'preview' : 'source'));
    }
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [selectedPath]);

  const tabOptions = [];
  if (canDiff) tabOptions.push({ label: 'Diff', value: 'diff' });
  tabOptions.push({ label: 'Source', value: 'source' });
  if (canPreview) tabOptions.push({ label: 'Preview', value: 'preview' });

  const showSaveActions = editable && activeTab === 'source' && !!selectedPath;

  return (
    <div style={{ flex: 1, minWidth: 0, display: 'flex', flexDirection: 'column' }}>
      <div style={{ padding: '6px 10px', borderBottom: '1px solid var(--border)', display: 'flex', alignItems: 'center', gap: 12 }}>
        <Text className="mono" ellipsis style={{ flex: 1, fontSize: 12 }}>{selectedPath || '—'}</Text>
        {selectedPath && tabOptions.length > 1 && (
          <Segmented size="small" value={activeTab} onChange={setActiveTab} options={tabOptions} />
        )}
        {activeTab === 'diff' && selectedPath && (
          <Segmented
            size="small" value={diffMode} onChange={onDiffModeChange}
            options={[
              { label: 'Side by side', value: 'side-by-side' },
              { label: 'Inline', value: 'inline' },
              { label: 'Patch', value: 'patch' },
            ]}
          />
        )}
        {showSaveActions && (
          <Space size={6}>
            {saveError && <Text type="danger" style={{ fontSize: 12 }}>{saveError}</Text>}
            <Button size="small" onClick={onRevert} disabled={!isDirty || saving}>Revert</Button>
            <Button size="small" type="primary" onClick={onSave} disabled={!isDirty} loading={saving}>Save</Button>
          </Space>
        )}
      </div>
      <div style={{ flex: 1, minHeight: 0, overflow: activeTab === 'preview' ? 'auto' : 'hidden' }}>
        {!selectedPath ? (
          <DiffViewer mode="file" content={null} emptyText="Select a file to view its changes" />
        ) : activeTab === 'preview' ? (
          <div style={{ padding: 12 }}>
            <FilePreview path={selectedPath} dataSource={dataSource} />
          </div>
        ) : activeTab === 'source' ? (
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

- [ ] **Step 5: Запустить тесты пейна — убедиться, что все проходят**

Run: `cd frontend && npx vitest run src/components/code/FileEditorPane.test.jsx`
Expected: PASS (тесты Фазы 1 + три новых теста Фазы 2).

- [ ] **Step 6: Commit**

```bash
git add frontend/src/components/code/FileEditorPane.jsx frontend/src/components/code/FileEditorPane.test.jsx
git commit -m "feat(frontend): add Preview tab to FileEditorPane toggle (Diff | Source | Preview)"
```

---

## Task 7: Подключить `loadRaw` и `hasChanges` в `CodeChangesWorkbench`

`FileEditorPane` теперь требует `dataSource` (для `FilePreview`) и `hasChanges` (чтобы скрывать таб
Diff для неизменённых файлов). `CodeChangesWorkbench` (собран в Фазе 1, Task 6) уже владеет
`dataSource` и списком `changes` — прокидываем оба значения.

**Files:**
- Modify: `frontend/src/components/code/CodeChangesWorkbench.jsx`
- Test: обновить существующие тесты `CodeChangesWorkbench`, если они есть (см. Step 1)

**Interfaces:**
- Consumes: `FileEditorPane` пропы `dataSource`, `hasChanges` (Task 6).
- Produces: без изменений публичного API `CodeChangesWorkbench` — проп `editMode` (Фаза 1) остаётся
  единственным новым пропом компонента; `dataSource`/`hasChanges` вычисляются и передаются внутри.

- [ ] **Step 1: Проверить, есть ли уже тесты `CodeChangesWorkbench`**

Run: `ls frontend/src/components/code/CodeChangesWorkbench.test.jsx 2>/dev/null || echo "no test file"`

Если файла нет — Фаза 1 не добавляла отдельных unit-тестов для оркестратора (он тонкий layout-компонент,
логика вынесена в `useCodeWorkbench`), пропустить написание нового тестового файла в этой задаче и
полагаться на regression-прогон Step 3 (`npx vitest run src/components/code/` + `npm run test:build`).
Если файл существует — прочитать его и добавить мок `./FilePreview.jsx` по аналогии с Task 6 Step 1
перед выполнением Step 2.

- [ ] **Step 2: Передать `dataSource` и `hasChanges` в `FileEditorPane`**

В `frontend/src/components/code/CodeChangesWorkbench.jsx` найти рендер `<FileEditorPane ... />`
(создан в Фазе 1, Task 6) и добавить два пропа:

```jsx
      <FileEditorPane
        selectedPath={wb.selectedPath} viewMode={wb.viewMode} viewData={wb.viewData}
        diffMode={diffMode} onDiffModeChange={setDiffMode}
        editMode={editMode} editedContent={wb.editedContent} isDirty={wb.isDirty}
        onEdit={wb.onEdit} onSave={wb.save} onRevert={wb.revert}
        saving={wb.saving} saveError={wb.saveError}
        dataSource={dataSource}
        hasChanges={wb.changes.some((c) => c.path === wb.selectedPath)}
      />
```

(`wb.changes` — массив из `useCodeWorkbench`, каждый элемент имеет `path`; `dataSource` — уже проп
верхнего уровня `CodeChangesWorkbench`, без изменений сигнатуры.)

- [ ] **Step 3: Прогнать весь набор frontend-тестов кода**

Run: `cd frontend && npx vitest run src/components/code/`
Expected: PASS — все тесты `code/` директории (Фаза 1 + Фаза 2: `DiffViewer`, `useCodeWorkbench`,
`FileEditorPane`, `MermaidBlock`, `FilePreview`, `dbmlToMermaid`, `runCodeDataSource`).

- [ ] **Step 4: Сборка фронта**

Run: `cd frontend && npm run test:build`
Expected: build успешен, нет сломанных импортов.

- [ ] **Step 5: Полный прогон фронтовых тестов**

Run: `cd frontend && npm test`
Expected: PASS (весь набор, включая `node --test` unit-тесты и vitest компонентные).

- [ ] **Step 6: Commit**

```bash
git add frontend/src/components/code/CodeChangesWorkbench.jsx
git commit -m "feat(frontend): wire dataSource and hasChanges into FileEditorPane from workbench"
```

---

## Финальная проверка Фазы 2

- [ ] **Backend:** `cd backend && ./gradlew test` — все зелёные (особенно `RunCodeEditorEndpointTest`,
  `ArchitectureTest`).
- [ ] **Frontend:** `cd frontend && npm test` — все зелёные.
- [ ] **Ручная проверка (H2):** запустить backend (`./gradlew bootRun`) и frontend (`npm run dev`),
  открыть ран с изменённым `README.md` и добавить в workspace тестовый `schema.dbml` (пара таблиц +
  `Ref:`) и `logo.png` — на вкладке Code открыть каждый файл, переключить таб **Preview**: markdown
  рендерится с mermaid-фенсами, `.dbml` — как ER-диаграмма, `.png` — как картинка через `<img>`; для
  файла без изменений (например только что добавленный `.png`) таб **Diff** не показывается; для
  `.java`/`.json` таб **Preview** не показывается.

---

## Self-Review (проверено при написании плана)

- **Покрытие спеки (Фаза 2):**
  - Вынос `MermaidBlock` в `components/code/MermaidBlock.jsx`, `MarkdownPreview` продолжает
    использовать его импортом — Task 3 ✓.
  - `FilePreview` — диспетчер по расширению: `.md`/`.markdown` → `MarkdownPreview`, `.mmd`/`.mermaid` →
    `MermaidBlock` standalone, `.dbml` → `@dbml/core` → mermaid `erDiagram` → `MermaidBlock`,
    `.png/.jpg/.jpeg/.gif/.webp/.svg` → `<img src=blobURL>` из `loadRaw` — Task 5 ✓ (таблица
    расширений спеки воспроизведена в тестах `previewKindForPath` буквально).
  - DBML: неподдержанные конструкции (enum) → предупреждение, не падение — Task 4 ✓ (тест
    `enum-блоки игнорируются...`); полностью невалидный DBML → понятная ошибка, локальная (не рушит
    панель) — Task 4 (throw с `DBML parse error:`) + Task 5 (`FilePreview` ловит и показывает `Alert`,
    не пробрасывает) ✓.
  - Тумблер `Diff | Source | Preview` в `FileEditorPane`: Preview только для preview-форматов, Diff
    только для изменённых файлов — Task 6 ✓.
  - Backend `GET /api/runs/{runId}/file/raw` — сырые байты, угаданный Content-Type, та же
    санитизация/guard workspace, 404 при отсутствии, лимит размера как `MAX_CONTENT_BYTES` — Task 1 ✓
    (реализация рядом с `RunCodeViewService.readFile`, эндпоинт в `RuntimeController` рядом с
    `runCodeFile`, делегирование через `ExecutionQueryUseCase`/`RuntimeQueryService` с
    `authorizationService.requireRunView`, как у `findRunFileContent`).
  - `loadRaw(path)` в `runCodeDataSource.js` — прямой `fetch` с Bearer-токеном из
    `localStorage('authToken')`, а не `apiRequest` (который не умеет blob) — Task 2 ✓, явно
    задокументировано ограничение `apiRequest` в Global Constraints и в описании Task 2.
  - `@dbml/core` — единственная новая npm-зависимость фазы, шаг `npm install` + коммит
    `package.json`/`package-lock.json` — Task 4 Step 1 и Step 6 ✓.
  - Тест-стратегия из брифа: backend endpoint-тесты (raw возвращает байты картинки + правильный
    Content-Type — Task 1 Step 1 `rawFileReturnsBytesWithGuessedContentType`/`rawFileGuessesSvgContentType`;
    404 на отсутствии — `rawFileMissingReturns404`; path traversal 400 —
    `rawFilePathTraversalIsRejected`) ✓. Frontend unit на `FilePreview` (выбор рендера по расширению,
    dbml→mermaid, image→img[src] blob — Task 5) ✓, unit на `MermaidBlock` после выноса (smoke —
    Task 3) ✓. Monaco замокан через существующий паттерн (`FileEditorPane.test.jsx` уже мокает
    `@monaco-editor/react`/`ThemeContext`/`monacoTheme` из Фазы 1 — Task 6 переиспользует те же моки).
- **Плейсхолдеры:** нет — каждый код-шаг содержит полный код файла или полного добавляемого блока;
  команды и ожидаемый результат явные. Единственное намеренное «мягкое» место — Task 4 Step 5
  предупреждает, что реальная форма `endpoints[].relation` в установленной версии `@dbml/core` может
  отличаться, и даёт точную инструкцию, что поправить (не абстрактное «доработать», а конкретный
  файл/функция/контракт для сверки).
- **Согласованность типов:**
  - `loadRaw(path) -> Promise<Blob>` — одинаково в спеке dataSource контракта, тесте
    `runCodeDataSource.test.js`, `FilePreview.test.jsx` (`loadRaw: vi.fn().mockResolvedValue(new
    Blob(...))`) и в `ImagePreview` (`dataSource.loadRaw(path).then((blob) => ...)`).
  - `previewKindForPath(path) -> 'markdown'|'mermaid'|'dbml'|'image'|null` — единая сигнатура в
    `FilePreview.jsx` (экспорт), тесте `FilePreview.test.jsx`, и в моке/использовании внутри
    `FileEditorPane.jsx`/`FileEditorPane.test.jsx`.
  - `dbmlToMermaid(source) -> { chart, warnings }` — одинаково в `dbmlToMermaid.js`,
    `dbmlToMermaid.test.js`, и в использовании внутри `FilePreview.jsx` (`TextBasedPreview`, ветка
    `kind === 'dbml'`).
  - `RunRawFileResult(runId, path, content, contentType, sizeBytes, tooLarge)` — согласовано между
    `RunRawFileResult.java` (Task 1 Step 3), `RunCodeViewService.readRawFile` (Step 4),
    `RuntimeQueryService.findRunRawFile` (Step 6), контроллером (Step 7: `result.tooLarge()`,
    `result.contentType()`, `result.content()`, `result.path()`).
  - `FileEditorPane` пропы: `dataSource`, `hasChanges` заведены в Task 6 (реализация + тест с `base`) и
    потреблены без переименования в Task 7 (`CodeChangesWorkbench`).
  - Ссылки на артефакты Фазы 1 (`FileEditorPane.jsx`, `useCodeWorkbench.js`, `CodeChangesWorkbench.jsx`,
    поле `hash` в `GET /file`) используются только по именам/сигнатурам, зафиксированным в плане Фазы 1
    (`docs/superpowers/plans/2026-07-03-code-workbench-phase1-editable-code-tab.md`), без расхождений.
</content>
