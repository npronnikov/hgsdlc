---
name: run-publish-codes
description: "Поиск: **BY PUBLISH ERROR CODE** (git/PR pipeline). Разбор publish_failed по шагу commit|push|create_pr|publish → errorCode → фикс"
---

# run-publish-codes — скилл разбора проблем

Поиск: **BY PUBLISH ERROR CODE** (git/PR pipeline). Разбор `run.status=publish_failed` по шагу публикации (`commit | push | create_pr | publish`) → `errorCode` → фикс. Шаг сужает причину быстрее, чем код отдельно: commit = локальный git/индекс/стратегия, push = sync/конфликт/защита ветки, create_pr = SCM-конфиг/API, publish = generic/рестарт/снапшот. Расширяет `run.md` «publish_failed→Retry publish» конкретной картой шаг→код→фикс. Также разбирает `awaiting_merge`: PR-группа открыта, publish SUCCEEDED, ран ждёт ручного мёрджа в SCM-хосте.

## Что наблюдать
Из page_data: `run.status`, `run.errorCode`, `run.errorMessage` (обрезанный git stderr), `run.publishMode`, `run.targetBranch`, `run.workBranch`; AUDIT `eventType` + payload (`step`, `error_code`, `reason`); terminal node-execution status; per-repo `RUN_REPOSITORIES.publishStatus/prUrl`; живые `merged/closed` по PR-группе — UI вкладка «Публикация» (данные `GET /api/runs/{runId}/pr-states`: alias, pr_url, pr_number, merged, closed, merge_commit_sha, unavailable; в page_data их НЕТ). ⚠ Полей `publishErrorStep` и run-level `publishStatus` в page_data НЕТ: шаг бери из AUDIT `publish_failed {step}` либо выводи из errorCode (таблицы ниже сгруппированы по шагам). Пейлоады аудита замаскированы (`***`) — не проси вставить замаскированное; серверные логи publish/backend тебе недоступны, опирайсь на errorCode/errorMessage/audit.

## Решающая лестница (сигнал → смысл → действие)

| Сигнал | Смысл | Действие |
|---|---|---|
| `status=publish_failed` | publish-пайплайн упал; граф уже `succeeded` | читай `errorCode` + шаг (AUDIT `publish_failed {step}`) → каталог ниже; почти всегда Retry publish |
| terminal node `succeeded` + `publish_failed` | упал ТОЛЬКО publish, исполнение цело | Retry publish, а НЕ «повторить ноду» / «восстановить ран» |
| `status=waiting_publish` | publish в процессе/ждёт (`RunStatus` не меняется во время publish — есть отдельное `publishStatus`) | это не зависание; если пережил рестарт backend → станет `publish_failed` / `PUBLISH_INTERRUPTED` |
| `status=awaiting_merge` (publishMode=PR) | PR-группа создана (все репо: commit+push+PR `succeeded`, publishStatus=SUCCEEDED, audit `publish_awaiting_pr_merge`); ран ждёт ручного мёрджа в SCM-хосте | это не зависание: мёрдж выполняют люди; шедулер RunPrStateService опрашивает PR (~30с, `runtime.pr-state-poll-interval-ms`) и завершит ран `completed` (audit `publish_pr_group_merged`), когда смёрджены ВСЕ PR группы; ссылки и live-статусы — вкладка Публикация → репо-строки (`GET /runs/{runId}/pr-states`) |
| `awaiting_merge` + pr-states: PR `closed` без `merged` | человек закрыл PR без мёрджа | ран НЕ финализируется — ждёт решения человека: смёрджить (все PR → ран завершится сам) либо Cancel рана; при новом publish-проходе закрытый PR пересоздаётся, а не re-use `pr_url` (audit `publish_stale_pr_recreated`) |
| pr-states `unavailable=true` | SCM-вызов состояния PR не удался (токен/провайдер/сеть) по репо-строке | это НЕ ошибка рана и не publish_failed: тик опроса просто пропускается; проверить `scm_api_token`/`scm_api_base_url` → статус станет живым на следующем тике |
| AUDIT `publish_failed {step, error_code}` | publish упал (НЕ `run_failed`) | `step` — главный ключ разбора |
| AUDIT `publish_commit_skipped {reason=workspace_not_git_repository}` | LOCAL без git-worktree; run `completed` без коммита (НЕ ошибка) | пересоздать run с git-workspace или сменить publishMode |
| после рестарта backend + `PUBLISH_INTERRUPTED` | `waiting_publish` пережил рестарт (RunLifecycleService.recoverActiveRuns) | Retry publish |

## Главное правило Retry publish
Все `publish_failed` / `waiting_publish` → Retry publish, **КРОМЕ логических блоков** (retry их не изменит — нужен re-launch с другой конфигурацией): `PROJECT_NOT_FOUND`. `NO_CHANGES_TO_PUBLISH` блоком НЕ является: retry сработает, как только в воркспейсе появится что публиковать (правки в рабочем дереве либо новый коммит в work-ветке) — re-launch нужен лишь тогда, когда работы нет вообще и делать её в этом воркспейсе не планируется. Ещё три **конфиг-блока** требуют re-launch, потому что поле фиксируется при старте: `PUSH_REPO_URL_MISSING`, `REPO_URL_MISSING`, `FLOW_SNAPSHOT_INVALID`. Остальные конфиг-коды (`LOCAL_AUTH_INVALID`, `REMOTE_AUTH_MISSING`, `SCM_API_BASE_URL_MISSING`, `SCM_PROVIDER_MISSING`) читаются **live** при publish — правь Settings и сразу Retry. Мультирепо-раны в publishMode=PR не застревают в publish-пайплайне: после открытия всех PR ран переходит в `awaiting_merge` (publish уже SUCCEEDED — Retry publish неприменим, даст 409), мёрдж — вручную в SCM-хосте, завершение автоматическое (строки выше).

## Каталог: шаг → errorCode → фикс

### step = commit

| Код | Симптом / на что похоже | Почему | Что делать |
|---|---|---|---|
| `LOCAL_AUTH_INVALID` | «Runtime local git identity is empty» | пустые `localGitUsername`/`localGitEmail` → BranchSyncException → PublishException commit (RunBranchSyncService.configureLocalGitIdentity, RunPublishService) | Settings: заполнить local git username/email → Retry publish |
| `GIT_COMMAND_FAILED` | errorMessage = обрезанный stderr git; step commit (config user) или push (BRANCH/PR push) | `runGitOrThrow` exit!=0 (RunBranchSyncService); для push — auth/remote-rejected | Retry publish; для push-отказа — валидный SCM-токен; non-FF push work-ветки теперь отдельный код `WORK_BRANCH_REJECTED` (см. step=push) |
| `PUBLISH_STEP_FAILED` | «<op> failed with exit code N; stderr=…», op ∈ {final_add, final_status, final_commit, final_rev_parse} | `git add -A` / `git diff --cached --name-only` / `commit` / `rev-parse` exit!=0 (RunPublishService.createFinalCommit): старый git, битый индекс, pre-commit hook. Признак «есть что коммитить» читается из ИНДЕКСА, а не из `git status`: грязный submodule (`git add -A` его не подготовит) больше не приводит к коммиту без изменений | обновить git на backend; отключить hooks в workspace → Retry publish |
| `FINAL_COMMIT_SHA_MISSING` | «Failed to resolve final commit sha» или «Cannot resolve HEAD for …» | Git вернул пустой SHA или при Retry publish не смог прочитать HEAD рабочей ветки | Проверить `git rev-parse HEAD` в workspace указанного репозитория и повторить публикацию после восстановления ветки |
| `WORKSPACE_REPOSITORY_MISSING` | «Selected repositories are missing git worktrees: <aliases>»; publishMode=LOCAL | MIX валидных и невалидных git-probe (RunPublishService.checkGitWorkspaces); все-невалидны → тихий skip, все-валидны → ок | восстановить ВСЕ worktrees → Retry publish; если workspace утерян — пересоздать run |
| `NO_CHANGES_TO_PUBLISH` | publishMode=PR: «Work branch has no commits to publish» | Нечего коммитить И HEAD уже достижим из целевой ветки (`merge-base --is-ancestor`, target читается с remote: `fetch`, при недоступности сети — локальные `origin/<target>`/`<target>`). Покрывает и равенство ветвей, и ранее влитую мёрдж-коммитом работу — хост отказался бы сам («no commits between base and head») | добавить работу в воркспейс (правки или коммит) → Retry publish; если работы нет — re-launch |
| `TEMPLATE_SYNTAX_ERROR` / `TEMPLATE_VAR_UNRESOLVED` | «…template syntax error…»/«…variable is unresolved…» при publish_failed, шаг commit/create_pr | FreeMarker-ошибка в `publish_commit_message`/`publish_pr_title`/`publish_pr_body` (Settings, читаются live) | править шаблон в Settings → Retry publish; полный разбор — `run-node-error-codes` |

### step = push  (DIRECT_PUSH — target-ветка; PR/BRANCH — work-ветка)

| Код | Симптом | Почему | Что делать |
|---|---|---|---|
| `TARGET_SYNC_FAILED` | «Failed to fetch target branch»; AUDIT `publish_target_sync_started` без `…_finished` | `fetchBranch` упал — сеть/auth/ветки нет на remote (RunPublishService.fetchTargetBranch) | проверить remote, существование target_branch, токен → Retry publish |
| `TARGET_BRANCH_MOVED` | «Target branch moved and is not ancestor of HEAD»; `publish_target_ff_check_passed` отсутствует | кто-то пушил в target между fetch и push (RunPublishService.ensureHeadContainsTarget) | ребейзить работу поверх нового target и Retry, либо PR/BRANCH; тот же retry провалится, пока HEAD не содержит target |
| `TARGET_PUSH_REJECTED` | «…target branch changed» (non-fast-forward) ИЛИ «…remote policy» (branch protection) | `mapDirectPushError` парсит stderr push (RunPublishService) | non-ff гонка → Retry; branch-protection → снять protection либо PR/BRANCH |
| `WORK_BRANCH_REJECTED` | «Push rejected: work branch diverged on remote»; publishMode=PR/BRANCH, push work-ветки | remote `work_branch` разошлась с локальной — имя занято чужой веткой/прошлым run-ом (проверка на checkout могла пропустить из-за гонки); `mapWorkBranchPushError` парсит stderr (RunPublishService) | re-launch с другим work_branch ЛИБО удалить/переименовать remote-ветку (или вручную force-обновить свою) → затем Retry publish; retry без изменений упадёт снова |
| `TARGET_PUSH_AUTH_FAILED` | «Push authentication failed»; stderr с authentication / permission denied / 403 | SCM-токен не годится для push (mapDirectPushError) | обновить `scm_api_token`, проверить write-доступ → Retry publish |
| `PUSH_REPO_URL_MISSING` | «Repository repo_url is empty» | `repository.repoUrl` пуст при сборке push-команды (RunPublishService.buildPushCommand) | **БЛОК**: заполнить `repo_url` и re-launch (поле фиксируется при старте) |
| `GIT_COMMAND_IO_FAILED` | «Failed to execute git command: Process timeout after Ns» / IO | IOException из ProcessExecutionPort, в т.ч. timeout (RunPublishService.runGit); наблюдаемый шаг чаще `publish`, реже commit/push через BranchSyncException | поднять `runtime.git.timeout-seconds` (или переменную окружения `HGSDLC_GIT_TIMEOUT_SECONDS`) и перезапустить backend → Retry publish; не отменять run в момент publish |

### step = create_pr  (publishMode=PR)

| Код | Симптом | Почему | Что делать |
|---|---|---|---|
| `PR_STATE_UNAVAILABLE` | «Cannot verify the previous pull request for …» | HEAD изменился после публикации, а состояние предыдущего PR недоступно | Проверить доступ к PR в SCM и повторить публикацию |
| `REPO_URL_MISSING` | «Repository repo_url is required for PR publishing» | `repoUrl` пуст перед парсингом owner/repo (RunPublishService.createOrFindPullRequest) | **БЛОК**: заполнить `repo_url` и re-launch |
| `REMOTE_AUTH_MISSING` | «scm_api_token must be configured to create a pull request» | `providerConfig.apiToken` пуст (RunPublishService) | Settings: указать `scm_api_token` → Retry publish (читается live) |
| `SCM_API_BASE_URL_MISSING` | «scm_api_base_url must be configured to create a pull request» | `normalizeScmApiBaseUrl` → null (RunPublishService) | Settings: указать `scm_api_base_url` (напр. `https://api.github.com`) → Retry publish |
| `SCM_PROVIDER_MISSING` | «SCM provider must be selected for project before creating a pull request» | `project.scmProviderId==null` (RunPublishService.resolveRunScmProvider); код шага всегда create_pr, даже из direct_push | привязать SCM-провайдер к проекту → Retry publish |
| `PR_CREATION_FAILED` | «PR creation failed: HTTP <code>…» / длина полей / IO | scmPrService ValidationException (RunPublishService); push УЖЕ прошёл (AUDIT `publish_push_succeeded`) | Retry publish безопасен (find-or-create по `pr_url`, повторный push не нужен); проверить права токена на PR, лимиты SCM; укоротить title/body (≤100 / ≤512) |
| `PROJECT_NOT_FOUND` | «Project not found: <projectId>» | проект удалён/невалиден (RunPublishService.resolveRunScmProvider) | **БЛОК**: восстановить проект с тем же id, иначе — пушить ветку вручную вне платформы |

### step = publish  (generic — не привязан к git-операции)

| Код | Симптом | Почему | Что делать |
|---|---|---|---|
| `PUBLISH_INTERRUPTED` | «Publish interrupted by backend restart reconciliation; retry publish manually» | `recoverActiveRuns`: `waiting_publish` пережил рестарт → `markPublishFailed(publish, PUBLISH_INTERRUPTED)` (RunLifecycleService, PublishPipelineTxService) | Retry publish (идемпотентно по шагам: созданные коммиты/PR переиспользуются) |
| `FLOW_SNAPSHOT_INVALID` | «Failed to parse flow snapshot: …» (рендер commit-message/PR-title/PR-body) | `flow_snapshot_json` не десериализуется в FlowModel (RunPublishService.parseFlowSnapshot) | **БЛОК**: re-launch (снапшот формируется при старте) |
| `PUBLISH_FAILED` (fallback) | произвольный errorMessage (stacktrace — только в недоступном backend-логе) | `catch(Exception)` в `publishRunInternal`: всё, что не PublishException (RunPublishService). Напр. ValidationException «SCM username and API token are required for HTTPS repository URL» при branch/PR push по HTTPS без кредов (ScmGitAuthService.applyHttpAuth); `NoSuchElementException` (нет репо) | читать errorMessage как реальную причину: SCM-креды → Settings username+token → Retry; пустой список репо / NPE → re-launch или баг |

## Тихие COMPLETED-ловушки (status=completed, НЕ publish_failed)

| AUDIT | Симптом | Почему | Что делать |
|---|---|---|---|
| `publish_commit_skipped {reason=workspace_not_git_repository}` | run «завершён», `publish_commit_succeeded` НЕТ, коммита нет | publishMode=LOCAL, ВСЕ репозитории не прошли git-probe (RunPublishService) → `markPublishCommitSkipped` + `markPublishCompletedAndStop` | вводящий в заблуждение «успех без коммита»; если ожидался коммит — пересоздать run с git-workspace или сменить publishMode (branch/pr/direct_push) |

## Симптом-карта частых жалоб

| Жалоба | Куда смотреть |
|---|---|
| «публикация не идёт / висит» | status: `waiting_publish` = в процессе (НЕ зависло); `publish_failed` = упал → `errorCode` + шаг из AUDIT `publish_failed {step}` |
| «после рестарта backend publish_failed» | `PUBLISH_INTERRUPTED` → Retry publish |
| «ран висит в awaiting_merge» | это ожидание мёрджа, не зависание: шедулер (~30с) финализирует ран, когда смёрджены ВСЕ PR; закрытый без мёрджа PR ран не завершает → Cancel или мёрдж; live-статусы — вкладка Публикация (`GET /runs/{runId}/pr-states`; `unavailable=true` = сбой SCM-опроса, не ошибка рана) |
| «ран завершён, но в репо ничего нет» | AUDIT `publish_commit_skipped` (LOCAL без git-worktree); иначе — publish упал на push/create_pr |
| «publish упал на commit» | `LOCAL_AUTH_INVALID`, `GIT_COMMAND_FAILED`, `PUBLISH_STEP_FAILED`, `FINAL_COMMIT_SHA_MISSING`, `WORKSPACE_REPOSITORY_MISSING`, `NO_CHANGES_TO_PUBLISH` |
| «publish упал на push (DIRECT_PUSH)» | `TARGET_SYNC_FAILED`, `TARGET_BRANCH_MOVED`, `TARGET_PUSH_REJECTED`, `TARGET_PUSH_AUTH_FAILED`, `PUSH_REPO_URL_MISSING`, `GIT_COMMAND_IO_FAILED` (timeout) |
| «publish упал на create_pr (PR)» | `REPO_URL_MISSING`, `REMOTE_AUTH_MISSING`, `SCM_API_BASE_URL_MISSING`, `SCM_PROVIDER_MISSING`, `PR_CREATION_FAILED`, `PROJECT_NOT_FOUND` |
| «publish упал, код не из списка» | `PUBLISH_FAILED` fallback — реальная причина в `errorMessage` |

## Подводные камни
- Шаг публикации (из AUDIT `publish_failed {step}`; поля `publishErrorStep` в page_data нет) сужает причину быстрее `errorCode`: всегда читай шаг первым. `step=publish` (generic) чаще всего — неперехваченный IOException/ValidationException, реальная причина только в `errorMessage`.
- Каким кодам Retry publish НЕ помогает (логические и конфиг-блоки → re-launch) — канонический список в «Главном правиле Retry publish» выше; не воспроизводи его по памяти.
- branch/PR push по HTTPS без кредов даёт **ошибочный** код `PUBLISH_FAILED` (generic, step=publish), а НЕ auth-код: errorMessage «SCM username and API token are required for HTTPS repository URL» — лечится Settings username+token (ScmGitAuthService).
- DIRECT_PUSH принципиально race-prone против движущегося target: `TARGET_BRANCH_MOVED`/`TARGET_PUSH_REJECTED` могут повторяться — предпочитай PR/BRANCH для шаренных веток.
- `PR_CREATION_FAILED` после AUDIT `publish_push_succeeded`: ветка уже в remote, retry безопасен (find-or-create по `pr_url`), повторный push не нужен.
- `publishStatus` — отдельное поле; `RunStatus=waiting_publish` сохраняется и во время активного publish, поэтому «ждёт» ≠ «зависло».
- `publish_commit_skipped` → status `completed` (НЕ `publish_failed`): это «успех без коммита», не падение — не предлагай Retry publish.
