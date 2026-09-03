# Run attachments (md/txt/docx/xlsx → `.hgsdlc/user_ctx`) — revised design (r2, post-critique)

Fork verdict unchanged: **FORK C, bounded** — small text inlined into the prompt under hard caps, bulky content referenced by path; base64-in-JSON on the existing `POST /runs`; metadata in the dormant `runs.context_file_manifest_json` (**no migration, no new table, no entity change**); JDK-only zip+StAX extraction (no POI); repeat-run = names hint + re-pick.

Revision r2 resolves: the truncation-marker yaml bug, the raw-bytes dead storage, the orphan-dir/audit-ordering gap, the Unicode filename holes, the pre-parse memory bound, the symlink/escape read path, the antd `maxCount` silent-drop, the Promise[] payload sketch, the triple manifest parser, and the inline/REF inconsistency (now one size-driven rule for every file). Inline/REF rationale stated honestly: **inline is a reliability optimization for small text under a hard token ceiling; ref is the size-driven fallback** — office extracts and md/txt are treated identically by size.

Context economics (unchanged): base agent context ~19.5–23k tokens, re-paid on EVERY ai-node invocation (ACP has no prompt caching). Total inline budget 16,384 **bytes** ≈ 4k tokens/node ceiling; typical 1–3 small files ≈ 0.5–2k tokens/node; ref lines ≈ 25–30 tokens/file/node.

---

## 1. REST API

Transport: **base64-in-JSON on the existing `POST /runs` and `POST /projects/{id}/runs`** — precedent `SubmittedArtifactRequest.content_base64`. No multipart (zero precedent; breaks `IdempotencyAspect` arg-hash; drags flow-debug and `apiRequest` FormData surgery), no separate upload endpoint (races the `afterCommit → dispatchStartRun`). `@Idempotent` hash stays correct (Jackson record serialization → deterministic sha256). **No aspect change.**

### Request — one optional field

```json
{
  "feature_request": "...",
  "user_files": [
    { "name": "spec.md",           "content_base64": "IyMgU3BlYy4uLg==" },
    { "name": "requirements.docx", "content_base64": "UEsDBBQK..." },
    { "name": "data.xlsx",         "content_base64": "UEsDBBQK..." }
  ]
}
```

- `RuntimeController` gains nested `record UserFileRequest(@JsonProperty("name") String name, @JsonProperty("content_base64") String contentBase64)`.
- `RunCreateRequest` / `ProjectRunCreateRequest` gain `@JsonProperty("user_files") List<UserFileRequest> userFiles` as the LAST component; telescoping/compat constructors default `List.of()`; `toRunCreateRequest(...)` threads it. Omitted/null/empty ⇒ exactly today's behavior (benchmarks, schedules, flow-debug, external `/api/external/v1` launch, API clients unaffected).
- Worst-case legit request ≈ 13.7 MB. JSON bodies have no container-level cap → the layered bounds in §4 are mandatory.

### Responses

- `GET /runs/{runId}` — `RunResponse` gains `@JsonProperty("user_files") List<String> userFiles` = manifest entries (`.hgsdlc/user_ctx/<stored>` paths), populated in `RuntimeRestMapper.toRunResponse` / `toRunResponseWithFlowSnapshot` via the shared parser (§3); static `RunResponse.from(...)` short forms pass `List.of()`. `[]` when none.
- `GET /runs/{runId}/launch-params` — `RunLaunchParamsResponse` gains `user_files List<String>` from the SAME entity column via `RunLaunchParamsService` (both `fromSnapshot` and `reconstruct` hold the `RunEntity`). `RunLaunchParams` record gains the field (+ compat ctor). `RunLaunchSnapshot` / `launch_params_json` deliberately untouched — no duplication into a second JSON column; base64 never enters launch params.

No new endpoints. No authz changes.

### Error contract (all `ValidationException` → 400, English literals, local `@ExceptionHandler` style)

| Condition | Message |
|---|---|
| Content-Length > 32 MB on any `@Idempotent` POST | `request body too large` |
| >10 files | `too many user files (max 10)` |
| base64 string > 7,000,000 chars (pre-decode) OR decoded > 5 MB | `user file too large: {name} (max 5 MB)` |
| decoded total > 10 MB | `user files exceed total size limit (max 10 MB)` |
| bad extension (.doc/.xls/.exe/no-extension/…) | `unsupported user file type: {name} (allowed: md, txt, docx, xlsx)` |
| bad filename (separator, `..`, control/Cf/biDi chars, `:`, leading dot, >200 chars) | `invalid user file name: {name}` |
| duplicate stored name, case-insensitive, NFC (incl. derived: `a.docx` + `a.docx.txt`) | `duplicate user file name: {name}` |
| base64 undecodable | `invalid content_base64 for user file: {name}` |
| md/txt not UTF-8 | `user file is not valid UTF-8 text: {name}` |
| docx/xlsx bytes not starting `PK\x03\x04` | `user file is not a valid office document: {name}` |
| corrupt zip / missing `word/document.xml` / no worksheets | `cannot extract text from user file: {name}` |
| zip-bomb / entry caps exceeded | `user file exceeds extraction limits: {name}` |

## 2. Storage layout and write point

**Only readable artifacts are stored — raw office originals are NOT retained** (no reader exists: agent cannot read zip binaries, `user_ctx` is hidden from the Code tab, no download endpoint, extracts never regenerate; the audit checksum in §2.1 preserves the forensic value of the original bytes):

```
<workspaceRoot>/<runId>/
  .hgsdlc/user_ctx/
    spec.md                ← md/txt stored NORMALIZED (strict UTF-8, BOM stripped, CRLF→LF), NFC filename
    notes.txt
    requirements.docx.txt  ← docx extract (plain text), truncated at 256 KB
    data.xlsx.csv          ← xlsx extract (TSV, "## sheet: <name>" headers), truncated at 256 KB
```

Extract suffix rule: docx → `<name>.docx.txt`, xlsx → `<name>.xlsx.csv` (deterministic; display name derivation strips the trailing `.txt`/`.csv`).

**Write point: `RunLifecycleService.createRun` — `storeUserFiles` runs BEFORE `workspaceFs.createDirectories(runWorkspaceRoot)` (line 219), and the whole region through the run insert is failure-cleaned:**

```java
var runWorkspaceRoot = runWorkspacePaths.resolveRunWorkspaceRoot(...);   // line 218 (pure computation)
List<RunUserFileService.StoredUserFile> stored = List.of();
try {
    stored = runUserFileService.storeUserFiles(runWorkspaceRoot, command.userFiles()); // validate ALL in memory first, then write
    workspaceFs.createDirectories(runWorkspaceRoot);                     // line 219, idempotent
    ... existing lines 221–252 (launchParamsJson, snapshot, manifestJson from stored entries) ...
    RunEntity run = runStateTxService.createRun(...);                    // line 254, REQUIRES_NEW
} catch (RuntimeException e) {
    bestEffortDeleteRunWorkspace(runWorkspaceRoot);                      // listDescendantsReverse + deleteIfExists; log-warn on cleanup failure, never masks original
    throw e;
}
```

- `storeUserFiles` is validate-everything-then-write: every 400 in §1 leaves **zero filesystem traces** (the run root itself is never created — `writeFile` auto-creates parents only on success). The last pre-existing user-correctable throw (`resolveWorkBranch`, line 208) is already above this region.
- The try/catch closes the orphan gap: a failure in [storeUserFiles .. runStateTxService.createRun] (snapshot, DB insert) best-effort-deletes the freshly created run dir — at that point only our writes exist there (dispatch is post-commit, single-threaded). Failures AFTER the insert commits (repo-row `saveAll` etc.) do NOT delete: the row exists, `resumeRun` re-prepares the workspace, files must survive. Idempotent failure-retry rewrites cleanly (`IdempotencyService` deletes its record on RuntimeException).

**2.1 Audit.** After a successful insert (and only when files exist), in `RunLifecycleService` (already injects `AuditTxService`; signature `appendAudit(runId, nodeExecutionId, gateId, eventType, actorType, actorId, payload)`):

- Event `user_files_attached`, **`ActorType.HUMAN`, actorId = `createdBy`** (same discipline as `run_created`, RunStateTxService.java:225-231 — NOT the SYSTEM/`runtime` checkout pattern), payload `[{"name":..., "size_bytes":..., "sha256":...}]` — name = NFC upload name, size/sha256 of the **decoded original bytes** (computed in memory during validation; `ChecksumUtil` gains a 3-line `sha256(byte[])` overload). The call is wrapped in try/catch log-warn: a committed run must not 500 because an audit row failed.

**Lifecycle safety (all verified, zero code):** files exist before the `afterCommit`/direct dispatch, so every `processRunStep` entry sees them. `RunWorkspaceBootstrap` never touches `user_ctx` (only rewrites `.hgsdlc/context/context-manifest.json` from the DB column). Age/low-disk cleanup deletes run-root children EXCEPT `.hgsdlc`. Revisit/retry/rework rollback is pure git with `-e .hgsdlc/` protection; container-layout repo roots live outside `.hgsdlc`. `CheckpointService` git-add excludes `.hgsdlc/**`. `RunScopeSnapshotService` keeps only `nodes/**` → zero gate-diff noise. Bootstrap's git info/exclude already ignores `.hgsdlc/*`. Low-disk pre-launch cleanup cannot hit the fresh RUNNING run.

## 3. Metadata persistence — NO migration, ONE parser

Reuse the dormant `runs.context_file_manifest_json` (TEXT, migration 017; today always `"[]"`; already Hibernate-mapped and materialized by `RunWorkspaceBootstrap.writeContextManifest` into `.hgsdlc/context/context-manifest.json` — the free agent-discovery channel starts working with zero new code):

- Content: `[".hgsdlc/user_ctx/spec.md", ".hgsdlc/user_ctx/requirements.docx.txt", ".hgsdlc/user_ctx/data.xlsx.csv"]` — **stored-file paths, run-root-relative (= agent-cwd-relative), in request order**. Only readable artifacts are listed (raw originals don't exist).
- **One shared parser:** `static List<String> RunUserFileService.parseManifestEntries(String manifestJson)` (tolerant: null/blank/parse error → `List.of()`; non-string entries dropped). Used by (1) `resolvePromptEntries` (§5), (2) `RuntimeRestMapper` for both responses, (3) `RunLaunchParamsService`, and (4) `RunWorkspaceBootstrap` — whose private `parseContextManifestEntries` (lines 302-318) is **deleted and replaced** by the shared call (behavior-identical). No third private copy, no drift.
- **Liquibase: no changelog edit; 099 stays free; `RunEntity`, `RunStateTxService`, `RunWorkspaceBootstrap` persist/parse paths otherwise unchanged.**

## 4. Validation, caps, extraction, request bound

New `RunUserFileService` (application/execution/service/, `@Service`; deps: `WorkspaceFs`, `WorkspacePort`, `RunWorkspacePaths`) — `List<StoredUserFile> storeUserFiles(Path runWorkspaceRoot, List<UserFilePayload> files)`:

1. null/empty → `List.of()` (no disk touched).
2. Count → **pre-decode base64 string length** (`contentBase64.length() > 7_000_000` ⇒ `user file too large` — fires BEFORE `Base64.decode`, killing the decode-allocation copy) → decode (undecodable ⇒ 400) → per-file/total size on decoded bytes → filename rules → extension whitelist → duplicate set.
3. **Filenames:** `Normalizer.normalize(name, Form.NFC)` FIRST; the NFC form is what every check sees and what is written (macOS NFD uploads canonicalize — one name, one file, deterministic across platforms; kills the APFS silent-overwrite). Single segment, ≤200 chars; reject NUL, `/`, `\`, `.`/`..` segments, leading `.`, ISO control chars, `Character.getType == FORMAT` (covers U+202A–U+202E) plus U+061C/U+200E/U+200F (biDi), and `:` (`SkillPackageService.normalizePath` strictness + the Unicode holes). Duplicate set = lowercased NFC **stored** names (md/txt → own name; docx → `<name>.docx.txt`; xlsx → `<name>.xlsx.csv`) — catches `a.docx` + `a.docx.txt`.
4. md/txt: strict UTF-8 decode (`CharsetDecoder` REPORT ⇒ 400), strip BOM, CRLF→LF — normalized bytes are written.
5. docx/xlsx: **magic check `PK\x03\x04`** (first 4 decoded bytes) ⇒ else `user file is not a valid office document`; extract in memory (§4.1), truncate at 256 KB + `\n[extracted text truncated]` marker; write the extract ONLY.
6. Return `StoredUserFile(entry, name, sizeBytes, sha256)` per file, request order; `entry` = `.hgsdlc/user_ctx/<stored name>`.

**Pre-parse request bound (memory):** `IdempotencyInterceptor.preHandle` — after resolving the `@Idempotent` annotation, reject `request.getContentLengthLong() > 32 MB` with `request body too large`. This is the only existing pre-Jackson-binding hook and covers all six `@Idempotent` POST endpoints (`runs.create`, `runs.project.create`, `runs.external.launch`, `flows/skills/subagents.save` — none legitimately exceeds; /runs worst case ≈ 13.7 MB). It bounds both the Jackson binding and the `IdempotencyAspect` full-body re-serialization. Residual: chunked requests without Content-Length pass the guard — a pre-existing posture hole for ALL JSON endpoints (e.g. `feature_request` is uncapped today), documented in §13, not fixed by machinery here.

Caps (private static finals, cap-ladder style):

| Rule | Value |
|---|---|
| Files per run | 10 |
| base64 string per file (pre-decode) | 7,000,000 chars |
| Decoded per file | 5 MB |
| Decoded total | 10 MB |
| Content-Length, any `@Idempotent` POST | 32 MB |
| Extensions | `md`, `txt`, `docx`, `xlsx` case-insensitive (`.doc`/`.xls` OLE2 rejected; no extension rejected) |
| Filename | NFC-normalized; single segment, ≤200 chars; no NUL `/` `\` `.`/`..` leading-dot ISO-control Cf/biDi `:`; duplicates case-insensitive on NFC stored names |
| Zip extraction | ≤200 entries, ≤10 MB decompressed/entry, ≤50 MB total — STREAMING counters on `ZipInputStream` (entry headers lie) |
| XML | StAX `SUPPORT_DTD=false`, `IS_SUPPORTING_EXTERNAL_ENTITIES=false` |
| Extracted text on disk | 256 KB + truncation marker |

**4.1** `OfficeTextExtractor` (application/execution/service/, final, static, pure JDK, ~200-250 lines): `docxToText(byte[])` (zip entry `word/document.xml`; `w:t` chars, `w:p`→`\n`, `w:tab`→`\t`, `w:br`/`w:cr`→`\n`; missing entry ⇒ 400) and `xlsxToTsv(byte[])` (`xl/sharedStrings.xml` `<si>` concatenation; sheet names from `xl/workbook.xml` document order, fallback `Sheet N`; per `xl/worksheets/sheetN.xml`: `"## sheet: <name>"` + one TSV row per `<row>` — `t="s"` shared string, `inlineStr` `is/t`, else raw `v`; tabs/newlines in values → spaces; no worksheets ⇒ 400). Zip/IO failures → `cannot extract text from user file`. **No POI/tika** (15–20 MB jars, flagged CVE, conflict surface, output truncated at 256 KB anyway).

## 5. Prompt integration (exact files to touch)

Seam: **`AgentPromptBuilder.build(...)`** — already receives the `RunEntity`; works for every ai-node, every attempt, both languages. One new constructor dep: `RunUserFileService`. Command/human nodes have no prompt — N/A (files sit in their cwd anyway).

**One size-driven rule for ALL manifest entries** (md/txt and office extracts alike — no type branching at prompt time):

- `backend/src/main/resources/runtime/prompt-template.md` — NO change (rides `{{INPUTS_SECTION}}`).
- `AgentPromptBuilder.summarizePromptInputs` (line 293): after the `artifact_ref` loop, append one line per entry from `runUserFileService.resolvePromptEntries(run)` (below). Empty manifest → no lines → prompts of attachment-less runs stay **byte-identical** (`buildInputsSection` returns `""` for an empty list).
- `PromptTexts` record + `readPromptTexts` gain three components; `text()` (line 281) throws at startup on any missing/blank key in EITHER yaml — both files MUST be updated. **Values carry NO leading whitespace** — `text()` applies `TextUtil.trimToNull` (line 286), which strips a leading `\n`; the newline before the truncation marker is rendered in Java instead.

`prompt-texts.en.yaml` (append under `inputs:`):

```yaml
  # Added for user-attached files inlined into the prompt. Placeholders: {name}, {size_bytes}, {content}
  use_user_file_by_value: "{name} — user-attached file ({size_bytes} bytes):\n```text\n{content}\n```"
  # Appended (Java prepends "\n") when an inlined user file was truncated. Placeholders: {shown_chars}, {size_bytes}, {path}
  use_user_file_truncated: "[first {shown_chars} characters of {size_bytes} bytes — full file: {path}]"
  # Added for user files referenced by path only (over-budget files). Placeholders: {name}, {path}
  use_user_file_by_path: "{name} — user-attached file, read it before proceeding: {path}"
```

`prompt-texts.ru.yaml`:

```yaml
  use_user_file_by_value: "{name} — файл, приложенный пользователем ({size_bytes} байт):\n```text\n{content}\n```"
  use_user_file_truncated: "[показаны первые {shown_chars} символов из {size_bytes} байт — полный файл: {path}]"
  use_user_file_by_path: "{name} — файл, приложенный пользователем; прочитайте его перед началом работы: {path}"
```

`RunUserFileService.resolvePromptEntries(RunEntity run) → List<UserFilePromptEntry>` (record `name` [display: `….docx.txt`→`….docx`, `….xlsx.csv`→`….xlsx`], `path`, `content` nullable, `sizeBytes`, `truncated`):

1. `parseManifestEntries(run.getContextFileManifestJson())`, keep entries starting `.hgsdlc/user_ctx/`, stored order.
2. Root = `runWorkspacePaths.resolveRunWorkspaceRoot(run)` (the settings-fallback resolver — `run.getWorkspaceRoot()` is nullable and would NPE per ai-node). Containment: `resolved = root.resolve(entry).normalize(); if (!resolved.startsWith(root))` → skip the entry entirely (DB-tampered `../` never reaches the FS).
3. Read via `workspacePort.readFileSecurely(root, Path.of(entry), 32 * 1024 + 1)` — fd-relative, no-symlink-follow, byte-capped (closes the agent-planted-symlink → prompt.md → run-viewer exfiltration chain). Any IOException / `SecureFileAccessUnavailableException` → REF line with the stored path (log warn), never content.
4. Inline decision, per entry in order: decode UTF-8; truncate at **8192 chars** (never splitting a surrogate pair); `truncated = sizeBytes > 0 && (chars > 8192 || read was capped)`; inline bytes = UTF-8 length of the rendered content; if cumulative inline bytes + this file > **16384 bytes total** → this and all later files degrade to REF lines. Worst case ≈ 4k tokens per ai-node.
5. Rendering: `content != null` → `use_user_file_by_value` (+ Java-rendered `"\n" + use_user_file_truncated` when truncated); else `use_user_file_by_path`. Paths are minted by us in the exact `normalizePromptInputPath` output form — no normalization needed.

Example INPUTS_SECTION: `spec.md` (3 KB) inlines fully; `big-notes.txt` (20 KB) inlines 8192 chars + marker on its own line after the closing fence; `requirements.docx.txt` (2 KB extract) inlines fully (display name `requirements.docx`); a 100 KB extract → ref line.

## 6. Code-tab visibility

Add `"user_ctx"` to `HIDDEN_HGSDLC_DIRECTORIES` in `application/execution/service/RunCodePathVisibility.java` (line 9; `context` already hidden by the same mechanism). Rationale: `PUT /runs/{runId}/file` would let a viewer overwrite an attachment mid-run and silently diverge it from the manifest/prompt. Files remain fully visible to the agent on disk and as names in Run Info.

## 7. Frontend

No `shared/api/request.ts` changes (body stays JSON). jsdom-safe: text-list Upload, no previews (no `URL.createObjectURL` path).

- `run-launch/ui/ParamsSection.tsx` — after `feature_request`: `Form.Item name="user_files"` with antd `Upload`(`multiple`, `accept=".md,.txt,.docx,.xlsx"`, **NO `maxCount`** — installed antd slices the fileList to `maxCount` and silently discards the excess, which would dead-letter the validator and silently lose files; the count error must surface as a field error instead — `beforeUpload={() => false}`, standard `getValueFromEvent` normalization) + exported `userFilesValidator` mirroring server caps: count ≤10, per-file ≤5 MB, total ≤10 MB, extension whitelist, duplicate names (compare `name.normalize('NFC').toLowerCase()`). Below it, the read-only `prev_user_files` hint row (§8). `canLaunch` untouched.
- `run-launch/api/runLaunchApi.ts` — exported `fileToBase64(file)` (`FileReader.readAsDataURL` → `split(',')[1]`); in `createRun`:
  ```ts
  user_files: await Promise.all((values.user_files || []).map(async f => ({
    name: f.name, content_base64: await fileToBase64(f.originFileObj ?? f),
  }))),
  ```
  (`await` inside a plain `.map` produced `Promise[]` → `JSON.stringify` → `{}` → guaranteed 400; `Promise.all` is mandatory.)
- `run-launch/model/types.ts` — `RunLaunchFormValues.user_files?: UploadFile[]`, `prev_user_files?: string[]`; `RunLaunchParams.user_files?: string[]`.
- `runtime/lib/userFiles.ts` (new, shared) — `displayUserName(path)`: strip `.hgsdlc/user_ctx/` prefix; strip trailing `.txt` when base ends `.docx`, trailing `.csv` when base ends `.xlsx`.
- `run-detail/ui/RunInfoTab.tsx` — one `Descriptions.Item` ("Attached files") with `run.user_files?.map(displayUserName)` as Tags; hidden when empty (`RunLike` index signature passes the field through).
- `run-launch/hooks/useRunLaunchPrefill.ts` — `applyFormValues` sets `prev_user_files` from launch-params `user_files` (a plain text field, NOT the upload — File objects cannot be fabricated). Hook stays last in `useRunLaunchForm` (effect-order pin).

## 8. Repeat-run and adjacent semantics

- **Repeat-run** (`/run-launch?retryRunId=...`): launch-params return `user_files` names; the form shows "Attached in the source run: … — re-attach them to include in the new run". Picker starts EMPTY; the user re-picks local files (originals are not retained server-side anyway — only extracts). Server-side copy rejected: source workspaces get retention-purged, and copy-back couples createRun to another run's filesystem + authz.
- **Benchmark**: never reuses launch params (synthetic flows, `launchParamsJson=null`, manifest `"[]"`) — untouched. **Scheduled runs**: `toCreateRunCommand` passes `List.of()`; documented limitation. **Flow-debug / external API launch**: field absent — no breakage.
- **Prompt builder tolerance**: purged workspace or unreadable file → REF line or nothing; no crash.

## 9. i18n

New keys in BOTH `frontend/src/shared/i18n/locales/en.json` and `ru.json` (parity enforced; vitest runs EN — tests assert EN literals). Placeholders use react-i18next **double-brace** interpolation:

| Key | EN | RU |
|---|---|---|
| `runLaunch.fieldUserFiles` | Attached files | Приложенные файлы |
| `runLaunch.userFilesHint` | md, txt, docx, xlsx; up to 10 files, 5 MB each, 10 MB total; docx/xlsx are converted to plain text | md, txt, docx, xlsx; до 10 файлов, не более 5 МБ каждый, суммарно до 10 МБ; docx/xlsx конвертируются в простой текст |
| `runLaunch.userFilesTooMany` | No more than 10 files | Не более 10 файлов |
| `runLaunch.userFilesTooLarge` | File is too large: {{name}} (max 5 MB) | Файл слишком большой: {{name}} (не более 5 МБ) |
| `runLaunch.userFilesTotalTooLarge` | Attached files must not exceed 10 MB in total | Суммарный размер файлов не должен превышать 10 МБ |
| `runLaunch.userFilesBadType` | Unsupported file type: {{name}} (allowed: md, txt, docx, xlsx) | Неподдерживаемый тип файла: {{name}} (допустимы: md, txt, docx, xlsx) |
| `runLaunch.userFilesDuplicate` | Duplicate file name: {{name}} | Дубликат имени файла: {{name}} |
| `runLaunch.userFilesPrevAttached` | Attached in the source run: {{names}} — re-attach them to include in the new run | В исходном прогоне приложены: {{names}} — приложите их заново, чтобы включить в новый запуск |
| `runInfo.attachedFiles` | Attached files | Приложенные файлы |

RU rules respected (extensions/format names Latin). Backend prompt texts per §5.

## 10. Tests

Backend (`cd backend && ./gradlew test`):
1. **`OfficeTextExtractorTest`** (plain JUnit): in-test zip-built docx/xlsx — `w:t`/paragraph extraction, sharedStrings + inlineStr + numeric cells, 2 sheets with `## sheet:` headers, name fallback; 256 KB truncation marker; zip bomb → `exceeds extraction limits`; >200 entries; missing `word/document.xml`; DOCTYPE payload inert; **non-`PK` payload → `not a valid office document`**.
2. **`RunUserFileServiceTest`**: md normalization (BOM, CRLF, invalid UTF-8 → 400); docx/xlsx → extract written, **raw original NOT on disk**; manifest entries (order, prefix, extract paths); every cap/name error incl. **base64-length pre-decode rejection**, **NFC/NFD `é` pair → `duplicate user file name`**, **Cf/biDi/`:` names → `invalid user file name`**, `a.docx` + `a.docx.txt` conflict; `parseManifestEntries` tolerant cases.
3. **`RuntimeControllerTest`** (extend): POST /runs with `user_files` → 201; files under `.hgsdlc/user_ctx/`; entity `context_file_manifest_json`; `GET /runs/{id}` and `GET /runs/{id}/launch-params` expose them (snapshot AND reconstruct paths); POST without `user_files` → byte-identical behavior; **Content-Length > 32 MB → 400 `request body too large`**; **`user_files_attached` audit row: HUMAN actor, createdBy, payload name/size_bytes/sha256**; validation 400 leaves NO run directory.
4. **`RunLifecycleServiceTest`** (new, mocked `RunStateTxService` throwing): best-effort workspace delete fires (dir gone), original exception rethrown; audit append failure does not fail a committed create.
5. **`AgentPromptBuilderTest`** (extend): small md AND small docx extract inline (size-driven parity); >8192 chars → truncated + marker ON ITS OWN LINE after the fence; total-bytes budget exhaustion → later files path-only; `workspace_root = null` run → no NPE; symlinked `user_ctx` file → REF line, no content inlined; manifest `../`-escape entry → skipped; EN and RU; empty/`[]` manifest → prompt byte-identical (snapshot guard; NO `-Druntime.snapshot.update=true`).
6. **`RunWorkspaceBootstrapTest`** (extend): `context-manifest.json` contains `user_ctx` entries; re-entry does NOT delete `user_ctx`.
7. **`RunCodePathVisibilityTest`** (extend): `.hgsdlc/user_ctx/*` hidden (GET/PUT `/runs/{id}/file` → NotFound).

Frontend (`npm run typecheck && npx vitest run`, EN):
8. `ParamsSection.test.tsx`: EN label/hint (incl. lossy note); validator rejects `.exe`, 6 MB file, 11th file (fileList CAN exceed 10 — no maxCount), duplicate name incl. NFC pair; `beforeUpload` false; no `createObjectURL`.
9. `runLaunchApi` test: `fileToBase64` round-trip with a real `File`; `createRun` payload `user_files[0].content_base64` is a **non-empty base64 string** (mock `postRun` capture).
10. `useRunLaunchActions.test.tsx` (extend): `user_files` from `validateFields` → payload passthrough.
11. `RunInfoTab.test.tsx` (extend): display names (`requirements.docx` from `….docx.txt`); empty → no row.
12. `useRunLaunchPrefill.composed.test.tsx` (extend): launch-params `user_files` → hint rendered, upload stays empty.

## 11. Migration

**None.** `runs.context_file_manifest_json` (migration 017) reused as-is; `db.changelog-master.yaml` untouched (099 stays free); no JPA entity change → nothing for Hibernate validate; no H2 multi-ADD hazard.

## 12. Implementation steps

1. `application/execution/command/UserFilePayload.java` (new) — record `(String name, String contentBase64)`.
2. `application/execution/command/CreateRunCommand.java` — add `List<UserFilePayload> userFiles` as last canonical component (null → `List.of()` in compact canonical); telescoping constructors pass `List.of()`.
3. `domain/shared/util/ChecksumUtil.java` — add `sha256(byte[])` overload (3 lines, domain-pure).
4. `application/execution/service/OfficeTextExtractor.java` (new) — JDK zip+StAX extractors, streaming decompression counters, XXE-off factory.
5. `application/execution/service/RunUserFileService.java` (new) — `StoredUserFile` + `UserFilePromptEntry` records; `storeUserFiles` (NFC names, caps, pre-decode length, magic bytes, UTF-8/extraction, writes extracts only, sha256/size of originals); `resolvePromptEntries` (resolveRunWorkspaceRoot + containment + `readFileSecurely`, size-driven inline 8192 chars / 16384 bytes total, REF fallback); `static parseManifestEntries`.
6. `application/execution/service/RunLifecycleService.java` — inject service; try/catch region [storeUserFiles → runStateTxService.createRun] with `bestEffortDeleteRunWorkspace`; manifest entries from `stored`; guarded `user_files_attached` audit (HUMAN, createdBy) after the insert.
7. `application/execution/RunLaunchParamsService.java` — fill `userFiles` in `fromSnapshot` + `reconstruct` via shared parse; extend `RunLaunchParams` record (+ compat ctor).
8. `resources/runtime/prompt-texts.en.yaml` + `.ru.yaml` — three `inputs.*` keys each (§5; no leading whitespace).
9. `application/execution/AgentPromptBuilder.java` — inject `RunUserFileService`; extend `PromptTexts` + `readPromptTexts`; append user-file lines in `summarizePromptInputs` (Java-rendered `"\n"` + marker).
10. `application/execution/support/RunWorkspaceBootstrap.java` — replace private `parseContextManifestEntries` with shared `RunUserFileService.parseManifestEntries`.
11. `application/execution/service/RunCodePathVisibility.java` — add `"user_ctx"` to `HIDDEN_HGSDLC_DIRECTORIES`.
12. `adapters/rest/idempotency/IdempotencyInterceptor.java` — Content-Length > 32 MB ⇒ `ValidationException("request body too large")` for `@Idempotent` handlers (existing ValidationException-from-preHandle pattern).
13. `adapters/rest/runtime/RuntimeController.java` — nested `UserFileRequest`; `user_files` on both create records (+ compat ctors, threading) + on `RunResponse` + `RunLaunchParamsResponse`.
14. `adapters/rest/runtime/RuntimeRestMapper.java` — map `user_files` in `toCreateRunCommand`; populate responses via shared parse (filter `user_ctx`).
15. Fix `CreateRunCommand` positional call sites (`RunScheduleService`, external controller, tests) — compile-driven.
16. `frontend/src/domains/runtime/lib/userFiles.ts` (new) — `displayUserName`.
17. `frontend/src/domains/runtime/run-launch/` — `api/runLaunchApi.ts` (`fileToBase64` + `Promise.all` payload), `model/types.ts`, `ui/ParamsSection.tsx` (Upload without maxCount + validator + prev hint), `hooks/useRunLaunchPrefill.ts` (`prev_user_files`).
18. `frontend/src/domains/runtime/run-detail/ui/RunInfoTab.tsx` — attached-files item.
19. `frontend/src/shared/i18n/locales/en.json` + `ru.json` — §9 keys (double-brace placeholders).
20. Tests per §10; run backend suite (NO snapshot update), frontend typecheck + vitest.

Commits (Conventional Commits, no Co-Authored-By trailer): `feat(run): attach user files at launch` (backend 1–15), `feat(run-launch): attach files on launch form` (frontend 16–19), tests inside each or `test(run): cover user file attachments`.

## 13. Known limitations (accepted, documented)

- **Originals not retained**: only normalized md/txt and docx/xlsx extracts are stored; the audit keeps sha256+size of the decoded originals. No in-UI download of originals in v1 (names in Run Info; the author has the files).
- xlsx extraction is lossy (serial dates, unresolved merged cells, cached `<v>` values not formulas — numbers may differ from a recalculated sheet); the launch-form hint discloses the conversion. Escape hatch if practice demands: upgrade only the xlsx branch to poi-ooxml (deliberately not taken).
- Chunked requests without Content-Length bypass the 32 MB interceptor guard (pre-existing posture for all JSON endpoints; `feature_request` is similarly uncapped today). Service-level caps still bound /runs after parse.
- The ```` ```text ```` inline fence is breakable by triple-backtick content — identical to existing `by_value` artifact rendering; consistency chosen.
- user_ctx hidden from the run Code tab: no in-UI viewing/editing of attachment content in v1.
- Failures after the run-row commit (repo-row saves etc.) can still leave a CREATED run without dispatch — pre-existing shape; files survive, `resumeRun` re-preps.
- No attachments on scheduled/benchmark/external launches; repeat-run re-picks files; no post-launch editing/regeneration of extracts.
## 14. r3 addendum (2026-09-03): расширенные форматы, лист→csv, docx→md

Поверх r2, по решению владельца:

**Форматы.** Whitelist: `md, txt, json, xml, xsd, yaml, yml, docx, doc, xlsx, xls`. Текстовое семейство (`md/txt/json/xml/xsd/yaml/yml`) — как раньше (строгий UTF-8, нормализация, хранение как есть).

**docx/doc → Markdown** (суффиксы `<base>.docx.md` / `<base>.doc.md`): docx — расширение нашего StAX-экстрактора (Heading1–6/Title/Subtitle → `#`, `w:b`/`w:i` → `**`/`*`, `w:numPr` → `- `, таблицы → GFM pipe-table с экранированием `|`, `w:hyperlink` → `[текст](цель)` через `document.xml.rels`; локализованные id стилей не мапятся — лосси). doc — POI HWPF `WordExtractor` (абзацный plain text в md-контейнере).

**xls/xlsx → по одному csv на лист** (кап 100 листов на книгу → `exceeds extraction limits`), имя `<лист>.<base-книги>.csv` (base — имя без расширения): xlsx — прежняя StAX-механика без `## sheet:`-заголовков, RFC 4180-квотинг вместо TSV-санитизации; xls — POI HSSF (string/bool/numeric через `BigDecimal.toPlainString`, даты `yyyy-MM-dd[ HH:mm:ss]` по стилю ячейки, формулы — cached). Имя листа санитизируется под правила имён (`/ \ :` Cc/Cf → `_`, без ведущих точек, NFC, fallback `Sheet N`, бюджет 200 символов на всё имя). Коллизии санитизации внутри одной книги → `~2`, `~3`…; коллизии между загрузками → `duplicate user file name`.

**POI.** Пин «No POI» из §4.1 снят владельцем: legacy OLE2 без POI не читается. Подключены только `poi` (HSSF) + `poi-scratchpad` (HWPF), 5.5.1 (Snyk: без известных CVE); `poi-ooxml` НЕ подключён — docx/xlsx остаются на JDK-экстракторе. Ввод ограничен капами 5/10 МБ, все POI-ошибки → 400 `cannot extract text from user file`.

**Экстракция — пост-ревьюные пины.** Вложенные docx-таблицы уплощаются в ячейку (END `w:tc`/`w:tr` матчатся по глубине открытия); math-руны (`m:t` в OMML) собираются как plain text; дубликаты отображаемых имён листов (напр. видимый «X (hidden)» + скрытый «X») получают суффикс ` ~N` уже в экстракторе; HWPF-текст чистится от `\u0007` (метки конца ячеек); бюджет имени листа считается в UTF-16 char (без разрыва суррогатных пар).

**Контракт хранения.** `StoredUserFile.entry` → `entries: List<String>` (одна запись манифеста на артефакт: лист = отдельный путь; порядок — запрос, затем порядок листов). Аудит `user_files_attached` не изменился (per-upload name/size/sha256 оригинала). Магия контейнера: docx/xlsx — `PK\x03\x04`, doc/xls — OLE2 `D0CF11E0A1B11AE1`; несоответствие → прежняя ошибка `not a valid office document`.

**Обратная совместимость.** Старые манифесты (`.docx.txt`/`.xlsx.csv`) живут в БД: `displayUserName` (backend + frontend `userFiles.ts`) срезает и старые, и новые суффиксы; листовые csv отображаются как есть (имя самодостаточно). Предсказание коллизий на клиенте — только для docx/doc→`.md` (артефакты листов непредсказуемы, их ловит сервер). Repeat-run хинт называет артефакты листов как есть (исходное имя книги из манифеста невосстановимо) и просит приложить «исходные файлы» — переформулировка r3-ревью. Косметика (осознанно): `displayUserName` может срезать `.csv` у листового артефакта книги с двойным расширением (`spec.xlsx.xlsx`).

**Инлайн-бюджеты промпта** прежние (8192 симв./16384 байт на прогон): много-листовая книга быстро исчерпывает инлайн и деградирует в REF-строки — осознанно.
