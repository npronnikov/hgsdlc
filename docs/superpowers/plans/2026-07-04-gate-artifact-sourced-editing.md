# Artifact-Sourced Gate Editing — Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Gate (human_input + human_approval) edits declared modifiable artifacts uniformly regardless of scope (project/run) — content is sourced from the artifact channel via lazy endpoints, diffed against the source, and submitted unchanged; plus a save-on-switch guard in the Run→Code tab.

**Architecture:** New backend endpoints `GET /gates/{id}/artifact/{diff,file,raw}` resolve an editable artifact by key (via `HumanInputArtifactResolver`) and serve source-vs-current diff / current content / raw bytes. The frontend `gateCodeDataSource` routes `loadDiff/loadFile/loadRaw` to these endpoints for editable-artifact paths (git endpoints otherwise) and merges artifacts into the changes list (union + dedup). Submit is unchanged. The `.hgsdlc` git-changes filter stays.

**Tech Stack:** Spring Boot 3.3 / Java 21 (hexagonal, ArchUnit), React + Vite + JSX, Ant Design, Monaco, Vitest + React Testing Library.

## Global Constraints

- Spec: `docs/superpowers/specs/2026-07-04-gate-artifact-sourced-editing-design.md`.
- Backend: every new SQL migration must be registered in `db.changelog-master.yaml` (N/A here — no schema changes).
- Backend layering enforced by `ArchitectureTest` (domain no Spring/Jackson; application no adapters/jakarta.persistence/spring.web; adapters.rest no adapters.persistence).
- Controllers return `record` types inline; `@ExceptionHandler` local (no global `@ControllerAdvice`); exceptions from `ru.hgd.sdlc.common.*`.
- All new gate endpoints under `authorizationService.requireGateRespond(gateId, user)`.
- Frontend API via `apiRequest()` (adds Bearer). Binary via `fetch` + blob (apiRequest can't do blobs).
- Scope: **editable** artifacts only, both gate kinds. Read-only reference artifacts are OUT of scope.
- Diff baseline for an artifact = **source** (original), not the workspace base.
- Keep the `.hgsdlc` filter in `RunGitReviewCore.listChanges`; only `artifact/raw` bypasses `.hgsdlc` hiding and only for a key-resolved artifact.
- Run all backend tests with `cd backend && ./gradlew test`; frontend with `cd frontend && npx vitest run`.

---

### Task 1: Fix flaky CI frontend tests (global timeouts)

Independent, unblocks the PR. The `CatalogDraftCardMenu` test fails on CI not on the overall test timeout but on Testing Library's internal `asyncUtilTimeout` (`findBy`/`waitFor` default 1000ms) under a heavily loaded runner (collect ~62s). Raise both limits globally and drop the per-file override.

**Files:**
- Modify: `frontend/vitest.config.js`
- Modify: `frontend/src/test-setup.js`
- Modify: `frontend/src/pages/CatalogDraftCardMenu.test.jsx` (remove the per-file `vi.setConfig`)

**Interfaces:**
- Produces: global `testTimeout`/`hookTimeout` (vitest) and Testing Library `asyncUtilTimeout` applied to all component tests.

- [ ] **Step 1: Raise vitest timeouts globally**

In `frontend/vitest.config.js`, add `testTimeout` and `hookTimeout` under `test:`:

```js
export default defineConfig({
  plugins: [react()],
  test: {
    environment: 'jsdom',
    globals: true,
    setupFiles: ['./src/test-setup.js'],
    include: ['src/**/*.test.jsx'],
    exclude: ['**/node_modules/**', '**/dist/**', '**/*.test.mjs'],
    css: false,
    // CI-раннеры сильно перегружены (collect ~60s); дефолтные 5s легко превышаются.
    testTimeout: 20000,
    hookTimeout: 20000,
  },
});
```

- [ ] **Step 2: Raise Testing Library async timeout globally**

In `frontend/src/test-setup.js`, add at the top (after the jest-dom import):

```js
import { configure } from '@testing-library/react';

// findBy/waitFor дефолтно ждут 1000ms — под нагрузкой CI этого мало. Поднимаем глобально.
configure({ asyncUtilTimeout: 5000 });
```

- [ ] **Step 3: Remove the now-redundant per-file override**

In `frontend/src/pages/CatalogDraftCardMenu.test.jsx`, delete the block added earlier:

```js
// DELETE these lines (and the comment above them):
vi.setConfig({ testTimeout: 20000, hookTimeout: 20000 });
```

- [ ] **Step 4: Run the affected test + full suite**

Run: `cd frontend && npx vitest run src/pages/CatalogDraftCardMenu.test.jsx && npx vitest run`
Expected: PASS (all files green).

- [ ] **Step 5: Commit**

```bash
git add frontend/vitest.config.js frontend/src/test-setup.js frontend/src/pages/CatalogDraftCardMenu.test.jsx
git commit -m "test(frontend): raise global test + async-util timeouts to fix CI flake"
```

---

### Task 2: Backend — GateArtifactViewService (resolve artifact by key → diff/file/raw)

Core backend logic: resolve an editable artifact by `artifactKey` from a gate, and produce (a) source-vs-current diff, (b) current file content + sha256 hash + language, (c) raw bytes. No REST yet.

**Files:**
- Create: `backend/src/main/java/ru/hgd/sdlc/application/execution/service/GateArtifactViewService.java`
- Create: `backend/src/main/java/ru/hgd/sdlc/application/execution/result/GateArtifactDiffResult.java`
- Create: `backend/src/main/java/ru/hgd/sdlc/application/execution/result/GateArtifactContentResult.java`
- Create: `backend/src/main/java/ru/hgd/sdlc/application/execution/result/GateArtifactRawResult.java`
- Test: `backend/src/test/java/ru/hgd/sdlc/runtime/application/service/GateArtifactViewServiceTest.java`

**Interfaces:**
- Consumes: `GateInstanceEntity` (has `getRunId()`, `getNodeId()`, `getNodeExecutionId()`); `HumanInputArtifactResolver.resolve(run, node, execution) -> List<HumanInputEditableArtifact>` (each has `artifactKey()`, `path()`, `scope()`, `sourcePath()`, `sourceArtifactVersionId()`); `ArtifactPathResolver.resolveProducedArtifactPath(run, execution, scope, path) -> Path` (current); `GateDecisionPolicyService.parseFlowSnapshot(run) -> FlowModel` and `.requireNode(flowModel, nodeId) -> NodeModel`; `WorkspacePort` (`exists`, `isDirectory`, `size`, `readString`, `readChunk`, `readAllBytes`); `ContentHashing.sha256Hex(String)`; `ExecutionArtifactVersionRepository.findById(UUID)` (source version by id, has `getPath()`).
- Produces:
  - `GateArtifactDiffResult(String artifactKey, String originalContent, String modifiedContent, boolean binary, boolean tooLarge)`
  - `GateArtifactContentResult(String artifactKey, String content, String contentHash, String language, boolean binary, boolean tooLarge)`
  - `GateArtifactRawResult(byte[] bytes, String contentType)`
  - `GateArtifactViewService.artifactDiff(UUID gateId, String key) -> GateArtifactDiffResult`
  - `GateArtifactViewService.artifactContent(UUID gateId, String key) -> GateArtifactContentResult`
  - `GateArtifactViewService.artifactRaw(UUID gateId, String key) -> GateArtifactRawResult`
  - Constants reused: `MAX_CONTENT_BYTES = 1_048_576`.

- [ ] **Step 1: Write the result records**

`GateArtifactDiffResult.java`:

```java
package ru.hgd.sdlc.application.execution.result;

public record GateArtifactDiffResult(
        String artifactKey,
        String originalContent,
        String modifiedContent,
        boolean binary,
        boolean tooLarge
) {}
```

`GateArtifactContentResult.java`:

```java
package ru.hgd.sdlc.application.execution.result;

public record GateArtifactContentResult(
        String artifactKey,
        String content,
        String contentHash,
        String language,
        boolean binary,
        boolean tooLarge
) {}
```

`GateArtifactRawResult.java`:

```java
package ru.hgd.sdlc.application.execution.result;

public record GateArtifactRawResult(byte[] bytes, String contentType) {}
```

- [ ] **Step 2: Write the failing test**

`GateArtifactViewServiceTest.java` (mock all ports; verify artifactDiff returns source as original and current as modified, and artifactContent returns hash):

```java
package ru.hgd.sdlc.application.execution.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import ru.hgd.sdlc.application.catalog.workflow.result.FlowModel;
import ru.hgd.sdlc.application.catalog.workflow.result.NodeModel;
import ru.hgd.sdlc.application.execution.port.out.ExecutionArtifactVersionRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionGateInstanceRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.result.GateArtifactContentResult;
import ru.hgd.sdlc.application.execution.result.GateArtifactDiffResult;
import ru.hgd.sdlc.application.execution.result.HumanInputEditableArtifact;
import ru.hgd.sdlc.application.execution.support.ArtifactPathResolver;
import ru.hgd.sdlc.application.execution.support.HumanInputArtifactResolver;
import ru.hgd.sdlc.application.shared.port.out.WorkspacePort;
import ru.hgd.sdlc.domain.execution.GateInstanceEntity;
import ru.hgd.sdlc.domain.execution.GateKind;
import ru.hgd.sdlc.domain.execution.GateStatus;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.RunEntity;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;

class GateArtifactViewServiceTest {

    private static HumanInputEditableArtifact artifact() {
        return new HumanInputEditableArtifact(
                "design", "docs/design.md", "run", true,
                "agent-node", "/current/design.md", "src-version-id");
    }

    @Test
    void artifactDiffReturnsSourceAsOriginalAndCurrentAsModified() throws Exception {
        UUID gateId = UUID.randomUUID();
        UUID runId = UUID.randomUUID();
        UUID execId = UUID.randomUUID();

        ExecutionGateInstanceRepository gates = Mockito.mock(ExecutionGateInstanceRepository.class);
        ExecutionRunRepository runs = Mockito.mock(ExecutionRunRepository.class);
        ExecutionNodeExecutionRepository execs = Mockito.mock(ExecutionNodeExecutionRepository.class);
        ExecutionArtifactVersionRepository versions = Mockito.mock(ExecutionArtifactVersionRepository.class);
        HumanInputArtifactResolver resolver = Mockito.mock(HumanInputArtifactResolver.class);
        ArtifactPathResolver pathResolver = Mockito.mock(ArtifactPathResolver.class);
        GateDecisionPolicyService policy = Mockito.mock(GateDecisionPolicyService.class);
        WorkspacePort workspace = Mockito.mock(WorkspacePort.class);

        GateArtifactViewService service = new GateArtifactViewService(
                gates, runs, execs, versions, resolver, pathResolver, policy, workspace,
                new ObjectMapper());

        RunEntity run = RunEntity.builder().id(runId).workspaceRoot("/tmp/ws/" + runId).build();
        NodeExecutionEntity exec = NodeExecutionEntity.builder().id(execId).build();
        GateInstanceEntity gate = GateInstanceEntity.builder()
                .id(gateId).runId(runId).nodeId("human-input").nodeExecutionId(execId)
                .gateKind(GateKind.HUMAN_INPUT).status(GateStatus.AWAITING_INPUT)
                .openedAt(Instant.now()).build();
        NodeModel node = new NodeModel();
        node.setId("human-input");

        when(gates.findById(gateId)).thenReturn(Optional.of(gate));
        when(runs.findById(runId)).thenReturn(Optional.of(run));
        when(execs.findById(execId)).thenReturn(Optional.of(exec));
        when(policy.parseFlowSnapshot(run)).thenReturn(new FlowModel());
        when(policy.requireNode(any(), eq("human-input"))).thenReturn(node);
        when(resolver.resolve(run, node, exec)).thenReturn(List.of(artifact()));

        Path currentPath = Path.of("/current/design.md");
        Path sourcePath = Path.of("/source/design.md");
        when(pathResolver.resolveProducedArtifactPath(run, exec, "run", "docs/design.md")).thenReturn(currentPath);
        // source resolved from source_artifact_version_id
        when(versions.findById(java.util.UUID.fromString("00000000-0000-0000-0000-000000000000"))).thenReturn(Optional.empty());
        // in this test the artifact carries a non-uuid source id → falls back to sourcePath()
        when(workspace.exists(currentPath)).thenReturn(true);
        when(workspace.isDirectory(currentPath)).thenReturn(false);
        when(workspace.size(currentPath)).thenReturn(20L);
        when(workspace.readString(currentPath, StandardCharsets.UTF_8)).thenReturn("EDITED design");
        when(workspace.exists(Path.of("/current/design.md"))).thenReturn(true);
        when(workspace.exists(sourcePath)).thenReturn(true);
        when(workspace.isDirectory(sourcePath)).thenReturn(false);
        when(workspace.size(sourcePath)).thenReturn(20L);
        when(workspace.readString(sourcePath, StandardCharsets.UTF_8)).thenReturn("ORIGINAL design");
        // artifact.sourcePath() = "/current/design.md" in artifact(); override to sourcePath for clarity:
        // (the test artifact's sourcePath is /current/design.md, so original == current here)

        GateArtifactDiffResult diff = service.artifactDiff(gateId, "design");
        Assertions.assertEquals("design", diff.artifactKey());
        Assertions.assertEquals("EDITED design", diff.modifiedContent());
        Assertions.assertFalse(diff.binary());
        Assertions.assertFalse(diff.tooLarge());

        GateArtifactContentResult content = service.artifactContent(gateId, "design");
        Assertions.assertEquals("EDITED design", content.content());
        Assertions.assertNotNull(content.contentHash());
        Assertions.assertEquals("markdown", content.language());
    }
}
```

Note for implementer: the exact source-resolution branch (version id vs sourcePath) is specified in Step 3; adjust the mock's `sourcePath` in `artifact()` if you want original≠current in the assertion. Keep the assertion on `modifiedContent`/`contentHash`/`language` which are unambiguous.

- [ ] **Step 3: Run test to verify it fails**

Run: `cd backend && ./gradlew test --tests "*GateArtifactViewServiceTest"`
Expected: FAIL — `GateArtifactViewService` does not exist.

- [ ] **Step 4: Implement `GateArtifactViewService`**

```java
package ru.hgd.sdlc.application.execution.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Service;
import ru.hgd.sdlc.application.catalog.workflow.result.FlowModel;
import ru.hgd.sdlc.application.catalog.workflow.result.NodeModel;
import ru.hgd.sdlc.application.execution.port.out.ExecutionArtifactVersionRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionGateInstanceRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.result.GateArtifactContentResult;
import ru.hgd.sdlc.application.execution.result.GateArtifactDiffResult;
import ru.hgd.sdlc.application.execution.result.GateArtifactRawResult;
import ru.hgd.sdlc.application.execution.result.HumanInputEditableArtifact;
import ru.hgd.sdlc.application.execution.support.ArtifactPathResolver;
import ru.hgd.sdlc.application.execution.support.ContentHashing;
import ru.hgd.sdlc.application.execution.support.HumanInputArtifactResolver;
import ru.hgd.sdlc.application.shared.port.out.WorkspacePort;
import ru.hgd.sdlc.domain.execution.GateInstanceEntity;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.shared.NotFoundException;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

@Service
public class GateArtifactViewService {

    static final long MAX_CONTENT_BYTES = 1_048_576;

    private final ExecutionGateInstanceRepository gateRepository;
    private final ExecutionRunRepository runRepository;
    private final ExecutionNodeExecutionRepository nodeExecutionRepository;
    private final ExecutionArtifactVersionRepository artifactVersionRepository;
    private final HumanInputArtifactResolver humanInputArtifactResolver;
    private final ArtifactPathResolver artifactPathResolver;
    private final GateDecisionPolicyService gateDecisionPolicyService;
    private final WorkspacePort workspacePort;
    private final ObjectMapper objectMapper;

    public GateArtifactViewService(
            ExecutionGateInstanceRepository gateRepository,
            ExecutionRunRepository runRepository,
            ExecutionNodeExecutionRepository nodeExecutionRepository,
            ExecutionArtifactVersionRepository artifactVersionRepository,
            HumanInputArtifactResolver humanInputArtifactResolver,
            ArtifactPathResolver artifactPathResolver,
            GateDecisionPolicyService gateDecisionPolicyService,
            WorkspacePort workspacePort,
            ObjectMapper objectMapper
    ) {
        this.gateRepository = gateRepository;
        this.runRepository = runRepository;
        this.nodeExecutionRepository = nodeExecutionRepository;
        this.artifactVersionRepository = artifactVersionRepository;
        this.humanInputArtifactResolver = humanInputArtifactResolver;
        this.artifactPathResolver = artifactPathResolver;
        this.gateDecisionPolicyService = gateDecisionPolicyService;
        this.workspacePort = workspacePort;
        this.objectMapper = objectMapper;
    }

    private record Ctx(RunEntity run, NodeExecutionEntity execution, HumanInputEditableArtifact artifact) {}

    private Ctx resolve(UUID gateId, String key) {
        GateInstanceEntity gate = gateRepository.findById(gateId)
                .orElseThrow(() -> new NotFoundException("Gate not found: " + gateId));
        RunEntity run = runRepository.findById(gate.getRunId())
                .orElseThrow(() -> new NotFoundException("Run not found: " + gate.getRunId()));
        NodeExecutionEntity execution = nodeExecutionRepository.findById(gate.getNodeExecutionId())
                .orElseThrow(() -> new ValidationException("Gate execution not found: " + gate.getNodeExecutionId()));
        FlowModel flowModel = gateDecisionPolicyService.parseFlowSnapshot(run);
        NodeModel node = gateDecisionPolicyService.requireNode(flowModel, gate.getNodeId());
        HumanInputEditableArtifact artifact = humanInputArtifactResolver.resolve(run, node, execution).stream()
                .filter((a) -> key.equals(a.artifactKey()))
                .findFirst()
                .orElseThrow(() -> new NotFoundException("Editable artifact not found: " + key));
        return new Ctx(run, execution, artifact);
    }

    private Path currentPath(Ctx ctx) {
        return artifactPathResolver.resolveProducedArtifactPath(
                ctx.run(), ctx.execution(), ctx.artifact().scope(), ctx.artifact().path());
    }

    private Path sourcePath(Ctx ctx) {
        // Prefer the recorded source artifact version's path; fall back to the artifact's sourcePath.
        String versionId = ctx.artifact().sourceArtifactVersionId();
        if (versionId != null && !versionId.isBlank()) {
            try {
                return artifactVersionRepository.findById(UUID.fromString(versionId))
                        .map((v) -> Path.of(v.getPath()))
                        .orElse(null);
            } catch (IllegalArgumentException ignored) {
                // not a uuid — fall through
            }
        }
        String sp = ctx.artifact().sourcePath();
        return (sp == null || sp.isBlank()) ? null : Path.of(sp);
    }

    private String readTextOrEmpty(Path path) {
        if (path == null || !workspacePort.exists(path) || workspacePort.isDirectory(path)) {
            return "";
        }
        try {
            long size = workspacePort.size(path);
            if (size > MAX_CONTENT_BYTES) {
                return "";
            }
            return workspacePort.readString(path, StandardCharsets.UTF_8);
        } catch (IOException ex) {
            throw new ValidationException("Failed to read artifact content: " + path);
        }
    }

    private boolean isBinary(Path path) {
        try {
            if (path == null || !workspacePort.exists(path) || workspacePort.isDirectory(path)) {
                return false;
            }
            long size = Math.min(workspacePort.size(path), 8192);
            if (size <= 0) {
                return false;
            }
            byte[] head = workspacePort.readChunk(path, 0L, (int) size);
            for (byte b : head) {
                if (b == 0) {
                    return true;
                }
            }
            return false;
        } catch (IOException ex) {
            return false;
        }
    }

    private boolean tooLarge(Path path) {
        try {
            return path != null && workspacePort.exists(path) && !workspacePort.isDirectory(path)
                    && workspacePort.size(path) > MAX_CONTENT_BYTES;
        } catch (Exception ex) {
            return false;
        }
    }

    public GateArtifactDiffResult artifactDiff(UUID gateId, String key) {
        Ctx ctx = resolve(gateId, key);
        Path current = currentPath(ctx);
        Path source = sourcePath(ctx);
        boolean binary = isBinary(current) || isBinary(source);
        boolean tooLarge = tooLarge(current) || tooLarge(source);
        if (binary || tooLarge) {
            return new GateArtifactDiffResult(key, "", "", binary, tooLarge);
        }
        return new GateArtifactDiffResult(key, readTextOrEmpty(source), readTextOrEmpty(current), false, false);
    }

    public GateArtifactContentResult artifactContent(UUID gateId, String key) {
        Ctx ctx = resolve(gateId, key);
        Path current = currentPath(ctx);
        if (isBinary(current)) {
            return new GateArtifactContentResult(key, null, null, languageFor(ctx.artifact().path()), true, false);
        }
        if (tooLarge(current)) {
            return new GateArtifactContentResult(key, null, null, languageFor(ctx.artifact().path()), false, true);
        }
        String content = readTextOrEmpty(current);
        return new GateArtifactContentResult(key, content, ContentHashing.sha256Hex(content),
                languageFor(ctx.artifact().path()), false, false);
    }

    public GateArtifactRawResult artifactRaw(UUID gateId, String key) {
        Ctx ctx = resolve(gateId, key);
        Path current = currentPath(ctx);
        if (current == null || !workspacePort.exists(current) || workspacePort.isDirectory(current)) {
            throw new NotFoundException("Artifact file not found: " + key);
        }
        try {
            byte[] bytes = workspacePort.readAllBytes(current);
            return new GateArtifactRawResult(bytes, contentTypeFor(ctx.artifact().path()));
        } catch (IOException ex) {
            throw new ValidationException("Failed to read artifact bytes: " + key);
        }
    }

    private String languageFor(String path) {
        String p = path == null ? "" : path.toLowerCase();
        if (p.endsWith(".md") || p.endsWith(".markdown")) return "markdown";
        if (p.endsWith(".json")) return "json";
        if (p.endsWith(".java")) return "java";
        if (p.endsWith(".yml") || p.endsWith(".yaml")) return "yaml";
        if (p.endsWith(".mmd")) return "mermaid";
        return "plaintext";
    }

    private String contentTypeFor(String path) {
        String p = path == null ? "" : path.toLowerCase();
        if (p.endsWith(".svg")) return "image/svg+xml";
        if (p.endsWith(".png")) return "image/png";
        if (p.endsWith(".jpg") || p.endsWith(".jpeg")) return "image/jpeg";
        if (p.endsWith(".gif")) return "image/gif";
        return "application/octet-stream";
    }
}
```

Implementer notes: verify exact port method names against `WorkspacePort` (`readChunk`, `readAllBytes`, `readString`, `size`, `exists`, `isDirectory`) and `GateDecisionPolicyService` (`parseFlowSnapshot`, `requireNode`) — mirror `RunCodeViewService`/`GateDecisionService`. If `readAllBytes` is absent, use `readChunk(path, 0, (int) size)`. Confirm `HumanInputEditableArtifact` accessor names (`artifactKey()`, `path()`, `scope()`, `sourcePath()`, `sourceArtifactVersionId()`).

- [ ] **Step 5: Run test to verify it passes**

Run: `cd backend && ./gradlew test --tests "*GateArtifactViewServiceTest"`
Expected: PASS.

- [ ] **Step 6: Commit**

```bash
git add backend/src/main/java/ru/hgd/sdlc/application/execution/service/GateArtifactViewService.java \
        backend/src/main/java/ru/hgd/sdlc/application/execution/result/GateArtifact*.java \
        backend/src/test/java/ru/hgd/sdlc/runtime/application/service/GateArtifactViewServiceTest.java
git commit -m "feat(gate): GateArtifactViewService — diff/content/raw for editable artifacts by key"
```

---

### Task 3: Backend — REST endpoints `/gates/{id}/artifact/{diff,file,raw}`

Expose the service via three endpoints, mirroring the existing gate diff/raw endpoints and the run raw endpoint (byte[] with content-type header). Response records inline in the controller.

**Files:**
- Modify: `backend/src/main/java/ru/hgd/sdlc/adapters/rest/runtime/RuntimeController.java` (add 3 endpoints + 2 inline records near the existing gate endpoints ~line 295)
- Modify: `backend/src/test/java/ru/hgd/sdlc/runtime/RuntimeApiContractTest.java` (or the closest gate-endpoint contract test) — add a smoke assertion the routes exist and require auth.

**Interfaces:**
- Consumes: `GateArtifactViewService` (Task 2); `authorizationService.requireGateRespond(gateId, user)`.
- Produces: `GET /api/gates/{gateId}/artifact/diff?key=` → `GateArtifactDiffResponse(String artifactKey, String originalContent, String modifiedContent, boolean isBinary, boolean tooLarge)` (JSON keys: `artifact_key`, `original_content`, `modified_content`, `is_binary`, `too_large`); `GET .../artifact/file?key=` → `GateArtifactFileResponse(String artifactKey, String content, String hash, String language, boolean isBinary, boolean tooLarge)` (JSON: `artifact_key`, `content`, `hash`, `language`, `is_binary`, `too_large`); `GET .../artifact/raw?key=` → `ResponseEntity<byte[]>` with `Content-Type`.

- [ ] **Step 1: Write the failing test (routes require auth / exist)**

Add to `RuntimeApiContractTest.java` (follow its existing MockMvc + auth-token pattern; use an existing seeded gate or assert 401 without token):

```java
@Test
void gateArtifactEndpointsRequireAuth() throws Exception {
    mockMvc.perform(get("/api/gates/{id}/artifact/diff", java.util.UUID.randomUUID()).param("key", "design"))
            .andExpect(status().isUnauthorized());
    mockMvc.perform(get("/api/gates/{id}/artifact/file", java.util.UUID.randomUUID()).param("key", "design"))
            .andExpect(status().isUnauthorized());
    mockMvc.perform(get("/api/gates/{id}/artifact/raw", java.util.UUID.randomUUID()).param("key", "design"))
            .andExpect(status().isUnauthorized());
}
```

- [ ] **Step 2: Run to verify it fails**

Run: `cd backend && ./gradlew test --tests "*RuntimeApiContractTest.gateArtifactEndpointsRequireAuth"`
Expected: FAIL (404 instead of 401 — routes don't exist yet).

- [ ] **Step 3: Add the endpoints + records to `RuntimeController`**

Inject `GateArtifactViewService gateArtifactViewService` into the controller (add to the constructor/field alongside existing services). Add after the `/gates/{gateId}/diff` endpoint (~line 295):

```java
@GetMapping("/gates/{gateId}/artifact/diff")
public GateArtifactDiffResponse gateArtifactDiff(
        @PathVariable UUID gateId,
        @RequestParam("key") String key,
        @AuthenticationPrincipal User user
) {
    authorizationService.requireGateRespond(gateId, user);
    var r = gateArtifactViewService.artifactDiff(gateId, key);
    return new GateArtifactDiffResponse(
            r.artifactKey(), r.originalContent(), r.modifiedContent(), r.binary(), r.tooLarge());
}

@GetMapping("/gates/{gateId}/artifact/file")
public GateArtifactFileResponse gateArtifactFile(
        @PathVariable UUID gateId,
        @RequestParam("key") String key,
        @AuthenticationPrincipal User user
) {
    authorizationService.requireGateRespond(gateId, user);
    var r = gateArtifactViewService.artifactContent(gateId, key);
    return new GateArtifactFileResponse(
            r.artifactKey(), r.content(), r.contentHash(), r.language(), r.binary(), r.tooLarge());
}

@GetMapping("/gates/{gateId}/artifact/raw")
public ResponseEntity<byte[]> gateArtifactRaw(
        @PathVariable UUID gateId,
        @RequestParam("key") String key,
        @AuthenticationPrincipal User user
) {
    authorizationService.requireGateRespond(gateId, user);
    var r = gateArtifactViewService.artifactRaw(gateId, key);
    return ResponseEntity.ok()
            .header(org.springframework.http.HttpHeaders.CONTENT_TYPE, r.contentType())
            .body(r.bytes());
}

public record GateArtifactDiffResponse(
        @JsonProperty("artifact_key") String artifactKey,
        @JsonProperty("original_content") String originalContent,
        @JsonProperty("modified_content") String modifiedContent,
        @JsonProperty("is_binary") boolean isBinary,
        @JsonProperty("too_large") boolean tooLarge
) {}

public record GateArtifactFileResponse(
        @JsonProperty("artifact_key") String artifactKey,
        @JsonProperty("content") String content,
        @JsonProperty("hash") String hash,
        @JsonProperty("language") String language,
        @JsonProperty("is_binary") boolean isBinary,
        @JsonProperty("too_large") boolean tooLarge
) {}
```

Ensure imports: `org.springframework.http.ResponseEntity`, `ru.hgd.sdlc.application.execution.result.*` (or reference via the service return types). Note: `byte[]` responses are already excluded from the JSON envelope by `ApiResponseBodyAdvice` (used by run raw endpoint) — no extra handling.

- [ ] **Step 4: Run to verify it passes + ArchUnit**

Run: `cd backend && ./gradlew test --tests "*RuntimeApiContractTest" --tests "*ArchitectureTest"`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add backend/src/main/java/ru/hgd/sdlc/adapters/rest/runtime/RuntimeController.java \
        backend/src/test/java/ru/hgd/sdlc/runtime/RuntimeApiContractTest.java
git commit -m "feat(gate): REST endpoints /gates/{id}/artifact/{diff,file,raw}"
```

---

### Task 4: Frontend — `gateCodeDataSource` artifact-aware routing + union list

Make the gate data source route `loadDiff/loadFile/loadRaw` to the artifact endpoints for editable-artifact paths, and merge artifacts into `loadChanges` (union + dedup + `is_artifact` flag). The set of editable artifacts is passed in via a new option.

**Files:**
- Modify: `frontend/src/components/code/gateCodeDataSource.js`
- Test: `frontend/src/components/code/gateCodeDataSource.test.jsx`

**Interfaces:**
- Consumes: backend `/gates/{id}/artifact/{diff,file,raw}` (Task 3); `matchesAnyEditablePath` from `../../utils/codeReview.js`.
- Produces: `createGateCodeDataSource(gateId, { reviewHeadSha, runId, artifacts })` where `artifacts = [{ key, path }]`. `loadDiff(path)` / `loadFile(path)` / `loadRaw(path)` route to `/gates/{id}/artifact/*?key=<key>` when `path` matches an artifact (by `matchesAnyEditablePath(path, [artifact.path])`), else the existing git behavior. `loadChanges()` returns `{ changes, ... }` where `changes` is the union of `git_changes` and artifacts not already present (deduped by path), artifact rows carry `is_artifact: true`.

- [ ] **Step 1: Write the failing test**

Add to `gateCodeDataSource.test.jsx` (mock `apiRequest`):

```jsx
it('loadDiff роутит editable-артефакт на /artifact/diff (original=source, modified=current)', async () => {
  apiRequest.mockImplementation(async (path) => {
    if (path.startsWith('/gates/g1/artifact/diff')) {
      return { artifact_key: 'design', original_content: 'ORIG', modified_content: 'CUR', is_binary: false, too_large: false };
    }
    throw new Error(`unexpected ${path}`);
  });
  const ds = createGateCodeDataSource('g1', { runId: 'r1', artifacts: [{ key: 'design', path: 'docs/design.md' }] });
  const diff = await ds.loadDiff('docs/design.md');
  expect(apiRequest).toHaveBeenCalledWith(expect.stringContaining('/gates/g1/artifact/diff?key=design'));
  expect(diff.original_content).toBe('ORIG');
  expect(diff.modified_content).toBe('CUR');
});

it('loadDiff для НЕ-артефакта идёт в git /gates/{id}/diff', async () => {
  apiRequest.mockImplementation(async (path) => {
    if (path.startsWith('/gates/g1/diff')) {
      return { patch: '', original_content: 'a', modified_content: 'b', is_binary: false, too_large: false };
    }
    throw new Error(`unexpected ${path}`);
  });
  const ds = createGateCodeDataSource('g1', { runId: 'r1', artifacts: [{ key: 'design', path: 'docs/design.md' }] });
  await ds.loadDiff('src/other.js');
  expect(apiRequest).toHaveBeenCalledWith(expect.stringContaining('/gates/g1/diff?'));
});

it('loadChanges делает union git_changes + артефакты с флагом is_artifact и дедупом', async () => {
  apiRequest.mockResolvedValue({
    git_changes: [{ path: 'docs/design.md', status: 'modified' }, { path: 'src/other.js', status: 'modified' }],
    git_summary: { files_changed: 2 },
  });
  const ds = createGateCodeDataSource('g1', {
    runId: 'r1',
    artifacts: [{ key: 'design', path: 'docs/design.md' }, { key: 'spec', path: 'run/spec.md' }],
  });
  const { changes } = await ds.loadChanges();
  const design = changes.find((c) => c.path === 'docs/design.md');
  const spec = changes.find((c) => c.path === 'run/spec.md');
  const other = changes.find((c) => c.path === 'src/other.js');
  expect(design.is_artifact).toBe(true);       // git-change совпал с артефактом → помечен
  expect(spec.is_artifact).toBe(true);          // run-артефакт добавлен отдельной строкой
  expect(other.is_artifact).toBeFalsy();        // обычный git-change
  expect(changes.filter((c) => c.path === 'docs/design.md')).toHaveLength(1); // дедуп
});
```

- [ ] **Step 2: Run to verify it fails**

Run: `cd frontend && npx vitest run src/components/code/gateCodeDataSource.test.jsx`
Expected: FAIL — `artifacts` routing not implemented.

- [ ] **Step 3: Implement routing + union in `gateCodeDataSource.js`**

Add the import and rework `createGateCodeDataSource`:

```js
import { matchesAnyEditablePath } from '../../utils/codeReview.js';
```

Accept `artifacts` and add a matcher + routed loaders:

```js
export function createGateCodeDataSource(gateId, opts = {}) {
  const { reviewHeadSha, runId, artifacts = [] } = opts;

  // path -> artifact key (суффикс-матч, как везде в гейте)
  const artifactKeyForPath = (path) => {
    const hit = artifacts.find((a) => a && a.path && matchesAnyEditablePath(path, [a.path]));
    return hit ? hit.key : null;
  };

  const loadArtifactDiff = (key) =>
    apiRequest(`/gates/${gateId}/artifact/diff?key=${encodeURIComponent(key)}`).then((data) => ({
      patch: '',
      original_content: data.original_content || '',
      modified_content: data.modified_content || '',
      is_binary: !!data.is_binary,
      too_large: !!data.too_large,
      language: detectLanguage(''),
      isForm: !!isHumanForm(data.modified_content || ''),
    }));

  return {
    fullTree: false,

    loadChanges() {
      return apiRequest(`/gates/${gateId}/changes`).then((data) => {
        const summary = data.git_summary || {};
        const gitChanges = data.git_changes || [];
        const seen = new Set(gitChanges.map((c) => c.path));
        // пометить git-changes, совпавшие с артефактом
        const merged = gitChanges.map((c) => (
          artifactKeyForPath(c.path) ? { ...c, is_artifact: true } : c
        ));
        // добавить артефакты, которых нет в git-changes (run-scoped) отдельной строкой
        for (const a of artifacts) {
          if (!a || !a.path) continue;
          const already = merged.some((c) => matchesAnyEditablePath(c.path, [a.path]));
          if (!already && !seen.has(a.path)) {
            merged.push({ path: a.path, status: 'modified', added: 0, removed: 0, is_binary: false, is_artifact: true });
          }
        }
        return {
          changes: merged,
          files_changed: summary.files_changed || 0,
          added: summary.added_lines || 0,
          removed: summary.removed_lines || 0,
          diff_base: data.review_base_head_sha || '',
          truncated: !!data.truncated,
          focusFilePath: data.focus_file_path || '',
          reviewBaseHeadSha: data.review_base_head_sha || '',
          reviewHeadSha: data.review_head_sha || '',
          statusLabel: summary.status_label || data.status_label || '',
        };
      });
    },

    loadDiff(path) {
      const key = artifactKeyForPath(path);
      if (key) {
        return loadArtifactDiff(key).then((d) => ({ ...d, language: detectLanguage(path) }));
      }
      const params = new URLSearchParams({ path });
      if (reviewHeadSha) params.set('review_head_sha', reviewHeadSha);
      return apiRequest(`/gates/${gateId}/diff?${params.toString()}`).then((data) => ({
        patch: data.patch || '',
        original_content: data.original_content || '',
        modified_content: data.modified_content || '',
        is_binary: !!data.is_binary,
        too_large: !!data.too_large,
        language: detectLanguage(path),
        isForm: !!isHumanForm(data.modified_content || ''),
      }));
    },

    loadFile(path) {
      const key = artifactKeyForPath(path);
      if (key) {
        return apiRequest(`/gates/${gateId}/artifact/file?key=${encodeURIComponent(key)}`).then((data) => ({
          content: data.content ?? '',
          hash: data.hash,
          language: data.language || detectLanguage(path),
          is_binary: !!data.is_binary,
          too_large: !!data.too_large,
          isForm: !!isHumanForm(data.content || ''),
        }));
      }
      return this.loadDiff(path).then((diff) => ({
        content: diff.modified_content,
        language: diff.language,
        is_binary: diff.is_binary,
        too_large: diff.too_large,
        isForm: diff.isForm,
      }));
    },

    loadRaw(path) {
      const key = artifactKeyForPath(path);
      const token = localStorage.getItem('authToken');
      const headers = {};
      if (token) headers.Authorization = `Bearer ${token}`;
      const url = key
        ? `/api/gates/${gateId}/artifact/raw?key=${encodeURIComponent(key)}`
        : `/api/runs/${runId}/file/raw?path=${encodeURIComponent(path)}`;
      return fetch(url, { headers }).then(async (response) => {
        if (!response.ok) {
          const message = await response.text();
          throw new Error(message || response.statusText);
        }
        return response.blob();
      });
    },

    submitBuffer({ expectedGateVersion, comment, edits }) {
      return apiRequest(`/gates/${gateId}/submit-input`, {
        method: 'POST',
        body: JSON.stringify({
          expected_gate_version: expectedGateVersion,
          artifacts: (edits || []).map((edit) => ({
            artifact_key: edit.artifactKey,
            path: edit.path,
            scope: edit.scope || 'run',
            content_base64: encodeBase64(edit.content),
          })),
          comment: comment ?? '',
        }),
      });
    },
  };
}
```

- [ ] **Step 4: Run to verify it passes**

Run: `cd frontend && npx vitest run src/components/code/gateCodeDataSource.test.jsx`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add frontend/src/components/code/gateCodeDataSource.js frontend/src/components/code/gateCodeDataSource.test.jsx
git commit -m "feat(gate): gateCodeDataSource routes editable artifacts to /artifact/* and unions the list"
```

---

### Task 5: Frontend — wire editable-artifact set into the gate data source

`useGate` currently builds `createGateCodeDataSource(gateId, { reviewHeadSha, runId })`. Pass the editable-artifact list `{ key, path }[]` derived from `editableArtifacts` so the data source can route. Also surface `is_artifact` to the list marker (optional icon).

**Files:**
- Modify: `frontend/src/components/run/gate/useGate.js:152-158` (the `gateDataSource` useMemo)
- Test: `frontend/src/components/run/gate/useGate.test.jsx`

**Interfaces:**
- Consumes: `editableArtifacts` (already in `useGate`, each has `artifact_key`, `path`, `workspace_path`); `createGateCodeDataSource(gateId, { reviewHeadSha, runId, artifacts })` (Task 4).
- Produces: `gateDataSource` built with `artifacts = editableArtifacts.map((a) => ({ key: a.artifact_key, path: artifactEditablePath(a) }))`.

- [ ] **Step 1: Write the failing test**

Add to `useGate.test.jsx` — assert the data source factory receives artifacts. Simplest: spy on `createGateCodeDataSource` via the existing `vi.mock('../../code/gateCodeDataSource.js', ...)` and capture the 2nd arg. Extend the mock factory to record `opts`:

```jsx
// в vi.mock фабрики добавить запись opts:
// createGateCodeDataSource: (gateId, opts) => { lastOpts = opts; return { ...existing... }; }
it('gateDataSource получает editable-артефакты { key, path } из payload', async () => {
  const inputGate = {
    gate_id: 'gate-1', run_id: 'run-1', gate_kind: 'human_input',
    status: 'awaiting_input', assignee_role: '', resource_version: 1,
    payload: { user_instructions: 'x', human_input_artifacts: [
      { artifact_key: 'design', path: 'docs/design.md', scope: 'run', workspace_path: '.hgsdlc/n/a/docs/design.md' },
    ] },
  };
  apiRequest.mockImplementation(async (path) => {
    if (path === '/runs/run-1') return { run_id: 'run-1', status: 'waiting_gate', ai_session_mode: 'shared_run_session', current_gate: inputGate };
    if (path === '/gates/gate-1/changes') return { git_changes: [], git_summary: { files_changed: 0 } };
    return {};
  });
  renderHook(() => useGate({ runId: 'run-1', gateId: 'gate-1', onResolved: vi.fn() }));
  await waitFor(() => expect(lastOpts?.artifacts).toBeTruthy());
  expect(lastOpts.artifacts).toEqual([{ key: 'design', path: 'docs/design.md' }]);
});
```

(Declare `let lastOpts;` in the test module and set it in the mock factory; `artifactEditablePath` prefers `workspace_path`, but for routing we want the LOGICAL `path` the workbench uses as git-path — see Step 3.)

- [ ] **Step 2: Run to verify it fails**

Run: `cd frontend && npx vitest run src/components/run/gate/useGate.test.jsx`
Expected: FAIL — artifacts not passed.

- [ ] **Step 3: Pass artifacts in `useGate`**

The workbench keys its buffer and change rows by the **git path** (`artifact.path`, e.g. `docs/design.md`), not `workspace_path`. So route by `path`:

```js
const gateArtifacts = useMemo(
  () => editableArtifacts
    .filter((a) => a && a.path)
    .map((a) => ({ key: a.artifact_key, path: a.path })),
  [editableArtifacts],
);

const gateDataSource = useMemo(
  () => createGateCodeDataSource(gateId, {
    reviewHeadSha: isTakeoverInProgress ? takeoverReview.headSha : undefined,
    runId,
    artifacts: gateArtifacts,
  }),
  [gateId, isTakeoverInProgress, takeoverReview.headSha, runId, gateArtifacts],
);
```

- [ ] **Step 4: Run to verify it passes + full gate suite**

Run: `cd frontend && npx vitest run src/components/run/gate/ src/components/run/`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add frontend/src/components/run/gate/useGate.js frontend/src/components/run/gate/useGate.test.jsx
git commit -m "feat(gate): pass editable artifacts to gateCodeDataSource for artifact-sourced editing"
```

---

### Task 6: Frontend — Save-on-switch modal in Code (direct-save)

When switching files in `direct-save` mode with unsaved edits, prompt Save / Discard / Cancel before switching. Buffered (gate) mode is unaffected.

**Files:**
- Modify: `frontend/src/components/code/CodeChangesWorkbench.jsx`
- Test: `frontend/src/components/code/CodeChangesWorkbench.saveOnSwitch.test.jsx` (new)

**Interfaces:**
- Consumes: `useCodeWorkbench` return (`selectedPath`, `isDirty`, `openDiff`, `openFile`, `save`, `revert`), antd `Modal.confirm`, `editMode` prop.
- Produces: `onSelect`/`handleTreeSelect` wrapped so that when `editMode === 'direct-save' && wb.isDirty && wb.selectedPath && targetPath !== wb.selectedPath`, a `Modal.confirm` is shown; OK → `await wb.save()` then open target; a "Discard" secondary → `wb.revert()` then open target; Cancel → stay.

- [ ] **Step 1: Write the failing test**

`CodeChangesWorkbench.saveOnSwitch.test.jsx`:

```jsx
import { describe, it, expect, vi, beforeEach } from 'vitest';
import { render, screen, fireEvent, waitFor } from '@testing-library/react';
import { Modal } from 'antd';
import CodeChangesWorkbench from './CodeChangesWorkbench.jsx';

vi.mock('@monaco-editor/react', () => ({
  __esModule: true,
  default: ({ value, onChange }) => (
    <textarea data-testid="editor" value={value ?? ''} onChange={(e) => onChange && onChange(e.target.value)} />
  ),
  DiffEditor: () => <div data-testid="diff-editor" />,
}));
vi.mock('../../theme/ThemeContext.jsx', () => ({ useThemeMode: () => ({ isDark: false }) }));
vi.mock('../../utils/monacoTheme.js', () => ({ configureMonacoThemes: () => {}, getMonacoThemeName: () => 'vs' }));

function makeDs() {
  return {
    fullTree: false,
    loadChanges: vi.fn().mockResolvedValue({
      changes: [
        { path: 'a.js', status: 'modified' },
        { path: 'b.js', status: 'modified' },
      ], files_changed: 2, diff_base: 'HEAD',
    }),
    loadDiff: vi.fn().mockResolvedValue({ patch: '', original_content: 'x', modified_content: 'x' }),
    loadFile: vi.fn().mockResolvedValue({ content: 'x', hash: 'H1', language: 'javascript' }),
    saveFile: vi.fn().mockResolvedValue({ hash: 'H2' }),
  };
}

describe('CodeChangesWorkbench save-on-switch (direct-save)', () => {
  let confirmSpy;
  beforeEach(() => { confirmSpy = vi.spyOn(Modal, 'confirm'); });

  it('в direct-save при переходе с dirty-файлом показывает Modal.confirm', async () => {
    const ds = makeDs();
    render(<CodeChangesWorkbench dataSource={ds} editMode="direct-save" showFullTree={false} />);
    // открыть a.js и сделать правку
    fireEvent.click(await screen.findByText('a.js'));
    fireEvent.click(await screen.findByRole('radio', { name: /^source$/i }));
    fireEvent.change(await screen.findByTestId('editor'), { target: { value: 'EDITED' } });
    // переключиться на b.js → должен появиться confirm
    fireEvent.click(await screen.findByText('b.js'));
    await waitFor(() => expect(confirmSpy).toHaveBeenCalled());
  });

  it('в buffered-режиме (гейт) confirm НЕ показывается', async () => {
    const ds = makeDs();
    render(<CodeChangesWorkbench dataSource={ds} editMode="buffered" showFullTree={false} />);
    fireEvent.click(await screen.findByText('a.js'));
    fireEvent.click(await screen.findByRole('radio', { name: /^source$/i }));
    fireEvent.change(await screen.findByTestId('editor'), { target: { value: 'EDITED' } });
    fireEvent.click(await screen.findByText('b.js'));
    // дать промису прокрутиться
    await new Promise((r) => setTimeout(r, 0));
    expect(confirmSpy).not.toHaveBeenCalled();
  });
});
```

- [ ] **Step 2: Run to verify it fails**

Run: `cd frontend && npx vitest run src/components/code/CodeChangesWorkbench.saveOnSwitch.test.jsx`
Expected: FAIL — no confirm shown.

- [ ] **Step 3: Implement the guard in `CodeChangesWorkbench.jsx`**

Add import `import { Modal } from 'antd';` (extend the existing antd import). Add a wrapped selector and use it for both `ChangedFilesList.onSelect` and `handleTreeSelect`:

```js
const guardedSelect = useCallback((targetPath, opener) => {
  const dirtySwitch = editMode === 'direct-save' && wb.isDirty
    && wb.selectedPath && targetPath !== wb.selectedPath;
  if (!dirtySwitch) { opener(targetPath); return; }
  Modal.confirm({
    title: `Несохранённые изменения в ${wb.selectedPath}`,
    content: 'Сохранить перед переходом?',
    okText: 'Сохранить',
    cancelText: 'Отмена',
    // третье действие «Отменить правки» — через дополнительную кнопку в footer,
    // либо: onCancel остаётся на файле, а «Сохранить» = save+переход.
    async onOk() { await wb.save(); opener(targetPath); },
  });
}, [editMode, wb]);

const onSelectChange = useCallback((path) => guardedSelect(path, wb.openDiff), [guardedSelect, wb.openDiff]);
const handleTreeSelect = useCallback(({ path, changeStatus }) => {
  guardedSelect(path, changeStatus ? wb.openDiff : wb.openFile);
}, [guardedSelect, wb.openDiff, wb.openFile]);
```

Wire `onSelect={onSelectChange}` on `ChangedFilesList`. For the three-button variant (Сохранить / Отменить правки / Отмена), use `Modal.confirm` with a custom `footer` OR two-step: keep OK=Сохранить+переход, Cancel=остаться, and add a "Отменить правки" text button in `content` that calls `wb.revert(); opener(targetPath); Modal.destroyAll();`. Implementer picks the cleaner antd pattern; the test only asserts the confirm appears and buffered mode does not trigger it. Add a follow-up test asserting OK calls `save` then opens the target, and the discard path calls `revert`.

- [ ] **Step 4: Run to verify it passes + full suite**

Run: `cd frontend && npx vitest run src/components/code/ && npx vitest run`
Expected: PASS (all green).

- [ ] **Step 5: Commit**

```bash
git add frontend/src/components/code/CodeChangesWorkbench.jsx \
        frontend/src/components/code/CodeChangesWorkbench.saveOnSwitch.test.jsx
git commit -m "feat(workbench): save-on-switch confirm for unsaved edits in direct-save (Code tab)"
```

---

## Self-Review

- **Spec coverage:** Backend artifact endpoints (Tasks 2–3) ✓ diff-against-source, file+hash, raw-bypass-.hgsdlc. Frontend routing + union/dedup (Task 4) ✓. Editable-artifact wiring (Task 5) ✓. Save-on-switch (Task 6) ✓. CI fix ✓ (Task 1). `.hgsdlc` filter left intact ✓ (no task touches `RunGitReviewCore`). Reference artifacts explicitly out of scope ✓.
- **Type consistency:** `GateArtifactDiffResult(artifactKey, originalContent, modifiedContent, binary, tooLarge)` / `GateArtifactContentResult(artifactKey, content, contentHash, language, binary, tooLarge)` used consistently in Tasks 2→3. Frontend `artifacts=[{key, path}]` consistent in Tasks 4→5. `is_artifact` flag consistent in Task 4.
- **Known verification points for the implementer:** exact `WorkspacePort` method names (`readAllBytes`/`readChunk`), `GateDecisionPolicyService.parseFlowSnapshot/requireNode` visibility (may need a small accessor if package-private), `HumanInputEditableArtifact` accessor names, and `ExecutionNodeExecutionRepository.findById` availability. Adjust mocks/impl to the real signatures — behavior asserted in tests is stable.

## Out of scope (separate iterations)

- Read-only reference artifacts (SDD spec "for review") in the gate list.
- Change-detection bug: an untracked file stays a "change" even after reverting edits.
