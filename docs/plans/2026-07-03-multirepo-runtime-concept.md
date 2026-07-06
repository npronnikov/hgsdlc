# Мультирепозиторий в runtime: концепт

Дата: 2026-07-03 (ред. 2026-07-04)
Статус: концепт / pre-design
Автор: Nick

## 1. Цель

Дать одному запуску Flow (Run) работать с **несколькими git-репозиториями** сразу:
кодинг-агент видит все репозитории в одном рабочем каталоге, изменения идут в нужные
репозитории, гейты показывают diff, сгруппированный по репозиториям, публикация
(commit/push/PR) выполняется per-repo.

### Принятые решения (зафиксированы с заказчиком)

1. **Модель НЕ меняем радикально.** Run по-прежнему ссылается на один `projectId`.
   Идея: **один «главный» (primary) репозиторий — как сейчас — плюс список
   «дополнительных» репозиториев под решение задачи** (каждый со своей веткой). Так
   однозначно понятно, где задача делается «в первую очередь» / владельцем какого
   репозитория является. Primary — это существующая модель (`projects.repo_url` +
   `default_branch`), её на уровне БД **не трогаем**; дополнительные репо — новая сущность.
2. **Layout рабочего каталога — все репозитории сиблингами в контейнере run'а:**
   ```
   {workspaceRoot}/{runId}/
     ├── .hgsdlc/          ← run-scope: логи, промпты, артефакты нод
     ├── CLAUDE.md         ← платформенный rules-файл (вне всех git-деревьев)
     ├── .claude/          ← платформенный agent scaffolding (skills и т.п.)
     ├── main/    (.git)   ← PRIMARY репозиторий
     ├── {name}/  (.git)   ← дополнительный репозиторий (своя ветка)
     └── {name}/  (.git)   ← ещё один дополнительный репозиторий
   ```
   Контейнер `{runId}/` — **CWD агента**, сам он не git-дерево. Клонирование —
   **полное, по веткам** (`--branch <b> --single-branch`). **git worktree не используем.**
3. **Run выбирает подмножество дополнительных репозиториев** на старте (не всегда все).
   Проект — каталог *возможных* репозиториев; какие клонировать в конкретный run —
   решается при запуске. Или может решаться автоматически по метаинформации о
   репозиториях (было бы очень круто — см. §9).
4. **MVP-допущение: спека/задача пишется «на все репозитории сразу».**
   Per-node targeting репозитория (когда одна нода правит только `{name}`) — вне scope
   MVP. Куда агенту писать — сообщается через манифест репозиториев в промпте (§3.4),
   а не жёсткой привязкой на уровне ноды.
5. **CLAUDE.md/AGENTS.md** — платформенный генерируемый файл кладём в **корень контейнера**
   (CWD агента), собственные `CLAUDE.md` внутри репозиториев **не трогаем** — агент читает
   их естественно при заходе в подпапку `main/` или `{name}/`.

---

## 2. Текущее состояние (как есть)

Ключевой факт: **сегодня `projectRoot` == корень run-каталога == git working tree**.
Репозиторий клонируется прямо в `{workspaceRoot}/{runId}/`, а `.hgsdlc`, `CLAUDE.md`,
`.claude/` — *внутри* этого клона (оттого и нужны обходные исключения при коммите).

| Аспект | Где в коде | Текущее поведение |
|--------|-----------|-------------------|
| Модель проекта | `domain/project/Project.java:29-33` | скалярные `repo_url` + `default_branch` — ровно один репозиторий |
| Run → project | `domain/execution/RunEntity.java:21` | один `UUID projectId` (не связь) |
| Команда запуска | `application/execution/command/CreateRunCommand.java:9` | один `projectId`, без списка репо |
| **Пути workspace** | `application/execution/support/RunWorkspacePaths.java:36-46` | `resolveProjectScopeRoot` = сам run root; `resolveRunScopeRoot` = run root + `/.hgsdlc` |
| Клонирование | `WorkBranchService.runGitCheckout:55-133` | один `git clone --branch <target> --single-branch <repoUrl> <projectRoot>` + `checkout -b workBranch` |
| Commit/push | `RunBranchSyncService.java` | всё с `-C projectRoot`; commit исключает `.hgsdlc` через `:(top,exclude).hgsdlc/**` (стр. 83); clean `-e .hgsdlc/` (стр. 134); push с токеном из `scmApiToken` |
| Промпт агента | `CodingAgentPort.materializeWorkspace:55-194` | CWD агента = `projectRoot`; пишет `.claude/`, `CLAUDE.md`, skills **внутрь репо**; патчит `.gitignore` (`ensureGitIgnoreContains:307`) |
| Промпт-шаблон | `AgentPromptBuilder.renderPrompt:98-108` | токен-замена секций в `runtime/prompt-template.md` (НЕ freemarker) |
| Карантин | `AgentWorkspaceQuarantineService` | регистрирует «runtime-owned» пути внутри репо, чтобы агент не закоммитил служебное |
| **Diff кода в гейтах** | `RunGitReviewCore.runGitQuery:294-317` | git-команды с cwd = единственный `resolveProjectRoot(run)` |
| **Run-артефакты в гейтах** | `GatePayloadBuilder` + `ArtifactPathResolver` | читаются **напрямую с диска** (не через git); пути — через `RunWorkspacePaths` |
| Артефакты | `domain/execution/ArtifactVersionEntity.java` | `run_id`, `node_id`, `path`, `scope` — **без** привязки к репо |
| Публикация run | `RunEntity.java:51-87` | по одному полю: `work_branch`, `target_branch`, `base_head_sha`, `pr_url`, `pr_number`, `publish_commit_sha` |

Текущий максимум миграций Liquibase — **069** (`db.changelog-master.yaml`).
(Примечание: CLAUDE.md указывает «051» — устарело.)

### Ключевое наблюдение: перенос primary — правка одного метода

Весь runtime адресует primary через `RunWorkspacePaths.resolveProjectRoot(run)` /
`resolvePath(...)` / `resolveProjectScopeRoot(...)`: так ходят `WorkBranchService`,
`RunBranchSyncService`, `RunGitReviewCore`, `ArtifactPathResolver` (стр. 102/117/181),
политика путей и glob-матчинг. Поэтому **перенос primary из корня в подпапку `main/` —
это изменение одного метода**:
```java
// было: return runWorkspaceRoot.toAbsolutePath().normalize();
public Path resolveProjectScopeRoot(Path runWorkspaceRoot) {
    return runWorkspaceRoot.resolve("main").toAbsolutePath().normalize();
}
```
Всё остальное (git-операции, резолв артефактов, анти-escape) каскадно переезжает в `main/`.
`resolveRunScopeRoot` (`.hgsdlc`) остаётся на корне контейнера — теперь `.hgsdlc` становится
**сиблингом** `main/`, а не вложен в него.

---

## 3. Целевая архитектура

### 3.1 Контейнер и репозитории

- **`runContainerRoot`** = `{workspaceRoot}/{runId}/` — контейнер. CWD агента, место
  scaffolding (`CLAUDE.md`, `.claude/`) и `.hgsdlc/`. **Сам он не git-дерево.**
- **`resolveProjectRoot(run)`** (primary) → `runContainerRoot/main/` (правка §2).
- **`resolveExtraRepoRoot(run, slug)`** → `runContainerRoot/{slug}/` — доп. репо.
  Git-команды для каждого репо — с `-C {repoRoot}`.

Новое в `RunWorkspacePaths`:
```java
Path resolveExtraRepoRoot(RunEntity run, String slug)   // container/{slug}
List<RunRepo> resolveAllRepos(RunEntity run)            // primary(main) + доп. репо
```

**Побочный выигрыш — упрощение, а не усложнение.** Так как `.hgsdlc`, `CLAUDE.md`,
`.claude/` теперь **вне** всех git-деревьев (сиблинги `main/`), становятся **не нужны**:
- commit-исключение `:(top,exclude).hgsdlc/**` и `clean -e .hgsdlc/` в `RunBranchSyncService`;
- патч `.gitignore` (`ensureGitIgnoreContains`) в `CodingAgentPort`;
- бо́льшая часть логики `AgentWorkspaceQuarantineService` (карантинить внутри репо почти
  нечего — служебное физически снаружи).

### 3.2 Почему этот layout (а не «primary в корне»)

Рассматривали альтернативу «primary остаётся в корне, доп. репо в `.repos/`». Отвергли:
доп. репо, вложенные в git-дерево primary, требуют exclusion-хаков, а служебные файлы
остаются внутри репо. Выбранный layout (все репо — сиблинги в контейнере) симметричен,
убирает вложенность и, как показано в §3.1, **упрощает** commit/clean/quarantine. Цена —
CWD и primary переезжают в `main/` (правка одного метода + промпт-манифест) и лёгкий
нюанс обратной совместимости для run'ов в процессе апгрейда (§4, Проблема G).

### 3.3 Модель данных

Primary остаётся на `projects.repo_url` / `default_branch` и на публикационных полях
`RunEntity` — **без миграции** (просто его рабочая папка теперь `main/`). Добавляем
сущности только для дополнительных репо.

**Каталог доп. репозиториев проекта:**
```
project_extra_repositories
  id             uuid pk
  project_id     uuid fk → projects
  slug           varchar(64)   -- имя папки, СТАБИЛЬНОЕ, задаётся явно (не "main")
  repo_url       varchar(512)
  default_branch varchar(255)
  sort_order     int
  unique(project_id, slug)
```
> `slug` — **явное** поле, не выводим из URL: два репо с одинаковым basename дали бы
> коллизию папок; slug стабилен при переименовании репо. `main` зарезервирован под primary.

**Выбор доп. репо на run + per-repo состояние публикации (снапшот):**
```
run_extra_repositories
  id                 uuid pk
  run_id             uuid fk → runs
  slug               varchar(64)   -- снапшот slug
  repo_url           varchar(512)  -- снапшот на момент запуска
  target_branch      varchar(255)
  work_branch        varchar(255)
  base_head_sha      varchar(64)
  publish_commit_sha varchar(64)
  push_status        varchar(32)
  pr_status          varchar(32)
  pr_url             varchar(1024)
  pr_number          int
  unique(run_id, slug)
```
> Снапшотим `slug`/`repo_url`/`branch` по аналогии с `flow_snapshot_json` — правка проекта
> задним числом не должна ломать старые run'ы.

**Артефакты** — nullable `repo_slug` (`null` = primary/`main` или run-scope, как сейчас):
```
artifact_versions.repo_slug varchar(64) null
```
Backfill не нужен: существующие строки — primary.

### 3.4 Роль primary и манифест репозиториев в промпте (idea 4)

Primary — явный дефолт-владелец задачи (`main/`). Чтобы агент понимал, где какой
репозиторий и куда писать, в промпт добавляется **секция-манифест**. Механически — новый
токен в `runtime/prompt-template.md` (напр. `{repositories_section}`), заполняемый
`AgentPromptBuilder` из primary + `run_extra_repositories`:

```
## Репозитории задачи
- main   (primary) → ./main         ветка: feature/x   ← основной, пиши сюда по умолчанию
- repo-b (extra)   → ./repo-b        ветка: feature/x
- repo-c (extra)   → ./repo-c        ветка: main
```

Это заменяет «молчаливый дефолт» явной инструкцией: агент видит список репо, их
относительные пути и роли. Тот же манифест позже позволит таргетировать репо прямо в
тексте задачи/ноды **без** изменения FlowModel/парсера.

### 3.5 Scaffolding и карантин (idea 3)

Так как scaffolding теперь в корне контейнера (вне репозиториев), карантин/патч
`.gitignore` **упрощаются, а не размножаются**:

- **Q-A (рекомендуется для MVP).** Flow-правила и skills материализуются только в корень
  контейнера (`CLAUDE.md`, `.claude/skills`). Агент видит их из CWD; собственные
  `main/CLAUDE.md`/`{name}/CLAUDE.md` читаются нативно при заходе в подпапку. Карантин
  почти не нужен (служебное вне всех git-деревьев).
  *Минус:* flow-level правила общие на все репо, не инжектятся в каждый репо отдельно.
- **Q-B (отложить).** Если понадобится материализовать flow-правила/skills в **каждый**
  репо (`main/CLAUDE.md`, `{name}/CLAUDE.md`, `{name}/.claude/skills`), то `CodingAgentPort`,
  `ensureGitIgnoreContains` и `AgentWorkspaceQuarantineService` придётся звать **в цикле
  по репозиториям** (карантин размножается на N + риск затереть собственный `CLAUDE.md`
  репо). Сложнее, ценность для MVP низкая.

**Выбор: Q-A.**

---

## 4. Проблемы и стратегии решения

### Проблема A — git-операции по нескольким деревьям

`WorkBranchService`, `RunBranchSyncService`, `RunGitReviewCore` завязаны на единственный
`projectRoot`.

- **A1 (рекомендуется).** После переноса primary в `main/` все три сервиса работают по
  **единому списку** `resolveAllRepos(run)` (primary + доп.) с `-C {repoRoot}`. Clone,
  checkout, diff, commit, push — цикл по репозиториям; primary — просто первый элемент
  со slug `main`. Diff и статусы агрегируются с тегом репо.
  *Плюсы:* нативная git-семантика, единообразная обработка primary и доп. репо.
  *Минусы:* нужно обернуть текущие одно-репо операции в цикл.
- **A2 — «доп. репо read-only».** Отвергнуто: агент не может менять доп. репо.
- **A3 — git submodule/superproject.** Отвергнуто: submodule-ад, коммиты всё равно per-repo.

**Выбор: A1.**

### Проблема H — отображение артефактов в гейтах (idea 2) — снимается

Ранее была тревога: «нет `.git` в корне контейнера → сломается показ run-артефактов через
`git diff`». Проверка кода показала, что тревога не подтверждается:
- **Run-артефакты** (`human_input_artifacts`, context, produced/ref) в `GatePayloadBuilder`
  читаются **напрямую с диска** через `ArtifactPathResolver` — git не участвует. `.hgsdlc`
  остаётся на корне контейнера → пути валидны, показ не меняется.
- **Diff кода** (`git_changes`) берётся per-repo из git-дерева `main/` и `{name}/` — каждое
  на месте.

Итог: **контейнеру `.git` не нужен**; вариант «`git init` в корне под run-scope» не требуется.

### Проблема C — агрегация diff кода в гейтах

- **C1 (рекомендуется).** `runGitQuery` параметризуется корнем репо (cwd). `GitChangeEntry`
  получает `repoSlug`. `listChanges` итерирует `resolveAllRepos(run)` (`main` + доп.) и
  конкатенирует с тегом. Фронт группирует по `repoSlug` (секции). `buildFileDiff` принимает
  `(repoSlug, path)`.
  *Минусы:* аддитивное расширение REST-контракта code-review (+`repoSlug`).
- **C2 — виртуальные префиксы `slug/path`.** Ломает `cat-file revision:path`. Отвергнуто.

**Выбор: C1.**

### Проблема D — commit/push/PR per-repo

- **D1 (рекомендуется).** `RunBranchSyncService` итерирует все репо: `status --porcelain`
  → пусто ⇒ **пропустить** (не пушить пустую ветку); иначе commit + push + (опц.) PR.
  Primary пишет статусы/sha/pr в `RunEntity` (как сейчас), доп. репо — в
  `run_extra_repositories`. Run успешен, когда все непустые репо опубликованы; репо без
  изменений — `SKIPPED`.
  *Тонкость:* частичный успех (primary ok, repo-b упал) — per-repo статус и повторная
  публикация только упавших.

### Проблема E — скоуп путей и артефактов

- **E1 (рекомендуется для MVP).** Project-scope путь по умолчанию = primary (`main/`);
  для доп. репо путь начинается со `{slug}/`. Анти-escape (`resolved.startsWith(root)`)
  работает от корня контейнера, покрывающего все репо. Артефакт получает `repo_slug` из
  префикса пути (или явно). Общая спека «на все репо» — в run-scope (`.hgsdlc`) или в primary.
  *Минус:* нода не «жёстко» ограничивает запись — договорённость через манифест (§3.4).
- **E2 (будущее).** Явный `targetRepo` на ноде Flow → `FlowModel`/`FlowYamlParser`/
  ReactFlow-редактор. Вне MVP.

**Выбор: E1 сейчас, E2 позже.**

### Проблема F — креды и identity

- **F1 (MVP).** Глобальный токен `scmApiToken`; предполагаем один SCM-хост/организацию.
- **F2 (будущее).** Per-repo credential ref в `project_extra_repositories` (заложить nullable).

### Проблема G — обратная совместимость

Модель БД для старых run'ов не меняется; `run_extra_repositories` пусто ⇒ мультирепо-логика
не активна. Единственный нюанс: **primary переезжает с плоского `{runId}/` на `{runId}/main/`**.
- Уже завершённые run'ы: их workspace — временный, обычно уже подчищен; чтение истории идёт
  через артефакты/БД, не через живой git-дерево → не затрагивается.
- Run'ы «в процессе» на момент апгрейда: код будет ждать primary в `main/`, а на диске он в
  корне. Варианты: (а) при старте шага детектить legacy-плоский layout и работать из корня;
  (б) принять, что незавершённые на момент деплоя run'ы переклонируются. Для MVP — (б)
  (workspace эфемерен), (а) — если понадобится бесшовность.

---

## 5. Миграции Liquibase

Primary — **без миграции**. Новые файлы (с 070; регистрировать в `db.changelog-master.yaml`):

- `070-project-extra-repositories.sql` — таблица `project_extra_repositories`.
- `071-run-extra-repositories.sql` — таблица `run_extra_repositories`.
- `072-artifact-repo-slug.sql` — `artifact_versions.repo_slug varchar(64) null`.

> Бэкфилл не нужен: существующие проекты/run'ы = «только primary», новые таблицы пустые,
> `repo_slug=null` корректен.

Формат:
```sql
--liquibase formatted sql
--changeset hgd:070-project-extra-repositories
...DDL...
```
Hibernate `validate` — забыть регистрацию = приложение не стартует.

---

## 6. Принцип работы (end-to-end, целевой)

1. **Настройка проекта.** Primary (как сейчас) + список доп. репозиториев (slug/url/branch).
2. **Запуск run.** UI-пикер доп. репозиториев; `CreateRunCommand` получает
   `List<ExtraRepoSelection>`; создаются `run_extra_repositories`.
3. **Bootstrap workspace.** Цикл клонирования: primary → `{runId}/main`, каждый доп. →
   `{runId}/{slug}`; на каждом `checkout -b <work>`. Scaffolding пишется в корень контейнера.
4. **AI-нода.** CWD агента = контейнер. В промпте — манифест репозиториев (§3.4); агент
   правит `main/` и/или `{slug}/`; вложенные `CLAUDE.md` читаются нативно.
5. **Гейт.** Diff кода — per-repo (`main` + доп.), группировка по `repoSlug`; run-артефакты —
   прямым чтением из `.hgsdlc` (как сейчас). Всё в одном гейте.
6. **Публикация.** Per-repo: пустые пропускаются; остальные commit/push/PR; статусы primary —
   в `RunEntity`, доп. — в `run_extra_repositories`.

---

## 7. Оценка объёма

| Слой | Изменения | Размер |
|------|-----------|--------|
| Миграции | 3 новых файла, без бэкфилла | S |
| `RunWorkspacePaths` | primary → `main/` (1 метод) + резолверы доп. репо | S |
| Domain | `ProjectExtraRepository`, `RunExtraRepository`, `repo_slug` | M |
| `WorkBranchService` | цикл клонирования по всем репо | M |
| `RunBranchSyncService` | per-repo commit/push/PR + частичный успех; убрать `.hgsdlc`-исключения | L |
| `RunGitReviewCore` + REST/фронт | `repoSlug` в diff, прогон по всем репо | L |
| `CodingAgentPort` | CWD=контейнер, scaffolding в корень, убрать `.gitignore`-патч | M |
| `AgentPromptBuilder` + `prompt-template.md` | секция-манифест репозиториев | S |
| Артефакты/валидаторы | `repo_slug`, project-scope из `main/`, доп. через `{slug}/` | M |
| UI запуска | пикер доп. репозиториев | M |
| Карантин | упрощение (Q-A) | S |

Итого — **средняя фича**: primary не мигрируем в БД, перенос в `main/` — правка одного
метода, служебные исключения/патчи/карантин **упрощаются**. Основной объём — цикл по репо
в clone/commit/push/diff, `repoSlug` в code-review UI и пикер запуска.

## 8. Рекомендованный набор стратегий (сводка)

- Layout — все репо сиблингами в контейнере; primary в `main/`, `.hgsdlc`/scaffolding в корне
- A1 — единый цикл git-операций по `resolveAllRepos` (primary + доп.)
- H — снимается: run-артефакты читаются напрямую, diff кода per-repo, контейнеру `.git` не нужен
- C1 — diff per-repo с тегом `repoSlug`
- D1 — per-repo commit/push, пропуск пустых, per-repo статусы
- E1 — project-scope из `main/`, доп. через `{slug}/`; `targetRepo` на ноде отложить (E2)
- Q-A — scaffolding в корне контейнера, карантин упрощается (Q-B отложить)
- F1 — глобальный токен в MVP (per-repo креды — F2)
- idea 4 — манифест репозиториев в промпте как способ сказать агенту, куда писать

## 9. Открытые вопросы

1. Семантика **частичного успеха** публикации (primary ok, repo-b fail): повторная
   публикация только упавших? общий статус Run?
2. Дефолт пикера доп. репозиториев: пусто, «все», или автоподбор по метаданным (idea 3).
3. Куда кладётся **общая спека** «на все репо» — run-scope (`.hgsdlc`) или primary (`main/`)?
4. Ветки доп. репо: задаются на запуске per-repo, или наследуют имя work-branch от run'а?
5. Обратная совместимость run'ов «в процессе» при деплое: детект legacy-плоского layout (G-а)
   или переклонирование (G-б)?
