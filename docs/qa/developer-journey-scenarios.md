# Сценарии клиентских путей HG SDLC

Статус: сценарная спецификация для Playwright E2E и повторяемого ручного прохода агентом. Дата изучения: 14.11.2026. Часть сценариев уже автоматизирована (см. таблицу покрытия ниже); остальные шаги описывают **ожидаемые проверки**, а не утверждение, что они пройдены.

## Что проверено на живом стенде

- Локальная платформа: frontend `http://localhost:5173`, backend `:8080`; runtime настроен на `qwen`, каталог — на `https://gitverse.ru/sber/hgsdlc-catalog.git`, ветка `main`, SCM provider `GitVerse`.
- `admin` видит создание Flow, Skill, Subagent, глобальные Git/MCP settings, пользователей и публикацию. Формы нового Skill содержат `SKILL.md`, coding agent, имя, ID, описание, код команды, scope, platform, tags и тип; форма Subagent содержит definition, coding agent, имя, ID, описание, код команды, scope и tags.
- `dev` вошёл, видит опубликованный каталог без кнопок создания и без редактирования полей Flow; видит только проект своей команды `Browser QA 2026-11-11`, может создать проект своей команды, запускать Run и менять проектные MCP. Глобальные настройки открываются только для чтения, кнопка глобального MCP отключена. Его точную сохранённую командную роль следует дополнительно проверять по `/api/auth/me`; наблюдаемые права соответствуют инженерной командной роли.
- Под `admin` создан Run `8d493c8a-4b6a-43e7-b5e2-1a6ae7204c3d` по `qa-gates-20261114@0.1` в проекте `Browser QA 2026-11-11`: `seed → input → rework → seed/attempt-2 → input → approval → rework → seed/attempt-3 → input → approval → Completed`. Редактирование обязательного `qa/gate-note.txt` было необходимо для Submit; оба rework сохранили историю попыток.
- Выбор `ticket-over-mcp@1.0` под `dev` показал обязательное `env.ticket_number` и блокировку запуска `ai-write-ticket → demo-ticket`: в проекте нет эффективного MCP-сервера.
- Команда «Обновить каталог из удалённого репозитория» на этом стенде вернула `Catalog sync failed ... fatal: not a git repository` для `/private/tmp/workspace/.catalog-repo/df17059a`. Не запускать «полное восстановление» ради обхода ошибки: оно удаляет локальные team-элементы. Успешный импорт проверять на изолированном стенде с исправным зеркалом.
- Предыдущий ручной проход в [manual-runtime-check-2026-11-14.md](manual-runtime-check-2026-11-14.md) подтвердил Debug continuation, Jenkins polling/rework и schedules; тогда `env` в **command** instruction не появлялась в форме запуска. Текущий [envVariables.ts](../../frontend/src/shared/lib/envVariables.ts) уже обрабатывает `command`; новый E2E проверяет исправленный путь через UI и фактическую подстановку в файл.

## Как исполнять набор

### Два режима

1. **Связный агентский проход.** Идти по фазам ниже, сохраняя ID созданных объектов и Run. Это проверяет путь человека от каталога до диагностики. Если проход создаёт или меняет глобальные настройки, каталог и проекты, запускать его на отдельном стенде. Для чтения GitHub подходит уже используемый платформой `https://github.com/npronnikov/Logos`, ветка `logos`; публикацию в чужой/общий репозиторий не выполнять.
2. **Автоматический E2E.** Запускать через [run-local.sh](../../e2e/scripts/run-local.sh): он создаёт отдельный backend с профилем `e2e`, новую H2 БД в памяти процесса и отдельный frontend на портах стенда. Каждый сценарий подготавливает свои данные через API, затем проверяет действие в UI и итог через API. Использовать локальный bare Git из [make-fixture-repo.sh](../../e2e/scripts/make-fixture-repo.sh), уникальный суффикс ID и stub-agent. Не связывать Playwright-тесты порядком запуска. Реальные Qwen, GitHub push/PR и внешний Jenkins вынести в отдельный интеграционный стенд.

### Изоляция стенда и источника каталога для E2E

Текущий `run-local.sh` изолирует процесс, H2 БД, порты, `workspace_root` и Playwright-файлы по `--instance`. База берётся из [application-e2e.yml](../../backend/src/main/resources/application-e2e.yml) (`jdbc:h2:mem:hgsdlc_e2e`); одинаковое имя H2 в разных JVM не означает общую БД. В профиле засеян только `admin/admin`; остальных пользователей и роли тест создаёт в своей БД. Рабочие учётки `admin` и `dev` на существующем стенде нужны только для ручного исследования. Текущий [CI](../../.gitverse/workflows/ci.yml) запускает такой же `e2e`-backend с H2 и Vite отдельными шагами, а не вызывает `run-local.sh`. Скрипт отказывает при занятых портах; `--skip-backend` требует явного opt-in и не подходит для сценарных E2E. Внешнее переопределение H2 через `SPRING_DATASOURCE_*` не поддерживается данным сценарием.

`E2eStubCodingAgentSeed` задаёт отдельный `workspace_root` **при старте backend**, до Playwright: из `HGSDLC_E2E_WORKSPACE_ROOT` либо из нового временного каталога. `run-local.sh` создаёт уникальный каталог `e2e/.run/inst-N/workspace.XXXXXX`, передаёт его backend и удаляет при остановке; [global-setup.ts](../../e2e/global-setup.ts) проверяет путь через `GET /api/settings/runtime` до тестов. Это отделяет Run workspace и `.catalog-repo` от `/tmp/workspace` рабочего стенда.

Каталогическая ссылка задаётся явно в том тесте, который синхронизирует каталог. Профиль `e2e` теперь оставляет URL пустым, поэтому общий seed из [application.yml](../../backend/src/main/resources/application.yml) не используется. [catalog-local-snapshot.spec.ts](../../e2e/tests/catalog-local-snapshot.spec.ts) создаёт локальный Git с Flow/Skill/Subagent, фиксирует commit SHA, задаёт `file://localhost<absolute-path>`/`main` через `PUT /api/settings/catalog` до первого `pull_remote`, проверяет повторный импорт без дублей и запускает импортированный Flow со ссылками на импортированные версии Skill/Subagent. Существующий [make-fixture-repo.sh](../../e2e/scripts/make-fixture-repo.sh) создаёт **проектный** Git-репозиторий, не каталог.

Отдельный необязательный интеграционный прогон может синхронизировать настоящий текущий каталог `https://gitverse.ru/sber/hgsdlc-catalog.git`, ветка `main`, **только на таком же изолированном стенде** и только на чтение из GitVerse. Его результат зависит от сети и изменений удалённого репозитория, поэтому он не заменяет фиксированную CI fixture. Тесты, меняющие глобальные catalog/runtime settings, запускать последовательно или на своих `--instance`, чтобы параллельные Playwright workers не перезаписывали настройки друг друга. Перед любым действием на запись проверять, что base URL относится к поднятому E2E стенду, профиль `e2e`, `workspace_root` указывает на каталог запуска, а URL каталога равен ожидаемой fixture.

**Решение для основного клиентского пути:** источником служат файлы текущего репозитория, закреплённые в тестовых fixtures по имени версии и содержимому. Из [docs/aidlc](../aidlc/) взять пример Skill/Flow, из [e2e/fixtures/flows](../../e2e/fixtures/flows/) — исполняемые заготовки; на чистом стенде создать **новые** Skill, Subagent и Flow с `scope=team`, `team_code` созданной тестовой команды и уникальными ID. Для stub-agent профиля `e2e` привести `coding_agent` к `claude` и явно проверить адаптированные ссылки; Qwen-оригиналы запускать только в отдельном интеграционном прогоне с реальным агентом. Изменения исходников fixtures должны быть явным изменением тестовых данных в PR. J01 остаётся отдельной проверкой удалённого импорта: её каталог берётся из локального Git snapshot с зафиксированным commit SHA. Внешний GitVerse `main` не является неизменной версией.

### Токен для внешнего SCM

Для штатного CI с `file://localhost...` токен не нужен. Большинство сценариев запускаются с `publish_mode=local` и не делают push. **Отдельный будущий сценарий** сможет проверить настоящий push без внешнего сервиса: создать локальный bare Git remote, запустить Run в `branch`/`direct_push`, затем прочитать ref, commit SHA и содержимое файла **из bare remote**, а не только из workspace/ответа API. Один bare Git не предоставляет API Pull Request: оставить **один отдельный низкоприоритетный PR-сценарий** с тестовым SCM API (ещё требуется E2E fixture) или выделенным внешним репозиторием. Backend unit-тесты уже используют локальный HTTP mock для SCM API; полноценного E2E PR-эмулятора сейчас нет.

Для отдельного внешнего прогона clone/push/PR подготовить **выделенный тестовый репозиторий** GitHub или GitVerse и сервисную учётку с доступом к нему. Токен должен позволять читать репозиторий, создавать/обновлять тестовые ветки и создавать PR, если проверяется PR mode. У HTTPS-проектов [ScmGitAuthService](../../backend/src/main/java/ru/hgd/sdlc/application/settings/ScmGitAuthService.java) требует **и username, и API token даже при clone публичного репозитория**. Указывать их в SCM provider стенда через `POST /api/settings/scm-providers`; не помещать токен в Git URL, Flow, fixture, лог или репозиторий.

Контракт будущего интеграционного job: `E2E_SCM_REPO_URL`, `E2E_SCM_PROVIDER`, `E2E_SCM_API_BASE_URL`, `E2E_SCM_USERNAME` — конфигурация job; `E2E_SCM_TOKEN` — защищённый CI secret. Эти переменные **пока не поддерживаются текущим `run-local.sh`**: fixture должна читать их и создавать provider только в тестовой H2 БД. В хранилище секретов фиксировать владельца сервисной учётки и срок действия токена, заранее обновлять его; значение и дата истечения не коммитятся. Перед внешними тестами выполнить аутентифицированный `ls-remote` и пробный push в уникальную ветку `qa/preflight-<J>` с последующим удалением. При 401/403/отказе push завершать прогон сообщением `SCM_CREDENTIAL_UNAVAILABLE` с именем provider и репозитория, без секрета, помечая тест как проблему окружения. После ротации secret заново создать provider на новом эфемерном стенде и повторить прогон. Действия с настоящим GitHub/GitVerse не запускать на общем пользовательском репозитории.

### Общие тестовые данные

| Объект | Данные | Правило |
|---|---|---|
| Суффикс | `J=<UTC timestamp>-<6 hex>` | Каждый E2E создаёт свои `qa-j-<J>` сущности. |
| Команды | `journey-a-<J>`, `journey-b-<J>` | Два scope для проверки изоляции. |
| Пользователи | `qa-admin-<J>`, `qa-config-<J>`, `qa-po-a-<J>`, `qa-dev-a-<J>`, `qa-qa-a-<J>`, `qa-sa-a-<J>`, `qa-dev-b-<J>` | В E2E создать через API с соответствующими global/team roles; пароли хранить только в fixture runtime. `dev` из живого стенда использовать для ручного smoke. |
| Проект A | `journey-a-<J>`, alias `main`, branch `main` | В E2E — свой bare Git; вручную можно создать проект на Logos (`logos`) в своей команде. |
| Проект B | `journey-b-<J>` | Чужая команда, только для RBAC. |
| GitHub-проект | `journey-github-<J>`, `https://github.com/npronnikov/Logos`, branch `logos` | Отдельный сетевой путь clone/read с GitHub provider и токеном; для push нужен выделенный тестовый repo. |
| Jenkins | `journey-jenkins-<J>`, `e2e/gate-job`, polling 5 s | Локальный [эмулятор](../../tools/jenkins-emulator/README.md) или динамический [FakeJenkins](../../e2e/fixtures/fake-jenkins.ts); секрет `fake-token` только в эфемерной БД. |
| MCP | `demo-ticket`, `get_ticket(DEMO-101)` | Локальный [MCP server](../../tools/mcp-server/README.md) на порту теста; результат `docs/ticket-result.txt`. |
| Flow | `journey-...-<J>@0.1` | Новые ID; опубликованную версию не изменять на месте. |
| Файлы | `qa/journey-note.txt`, `qa/answers.form.json`, `docs/ticket-result.txt` | Предсказуемое содержимое и пути. |
| Режим запуска | `publish_mode=local`, `gate_mode=require_all_gates` | Базовый E2E не должен push во внешний Git. Debug сам использует local. |

**Фикстуры для превращения в тесты:** [smoke.yaml](../../e2e/fixtures/flows/smoke.yaml) — command/input/approval/terminal; [gate-rework.yaml](../../e2e/fixtures/flows/gate-rework.yaml) — AI и rework; [external-gate.yaml](../../e2e/fixtures/flows/external-gate.yaml) — Jenkins; [multi-review.yaml](../../e2e/fixtures/flows/multi-review.yaml) — роли; [ticket-over-mcp/FLOW.yaml](../aidlc/flows/ticket-over-mcp/1.0/FLOW.yaml) — `env` и MCP; [external-gate/FLOW.yaml](../aidlc/flows/external-gate/1.0/FLOW.yaml) — production-like polling. При копировании менять `id`, `canonical_name`, пути тестовых файлов и scope, не ломая YAML-контракт.

### Матрица акторов

| Актор | Должен делать | Должен получить отказ |
|---|---|---|
| `ADMIN` | Пользователи/команды, глобальный MCP, SCM, каталог, Debug, все проекты и Run | — |
| `FLOW_CONFIGURATOR` | Каталог, Debug, публикация, platform settings, проекты/Run | Пользователи, глобальный MCP |
| `PRODUCT_OWNER` команды A | Свои проекты, Product Pipeline, gate как assignee/reviewer по роли | Catalog edit, Run Console operations, Project Settings, проект B |
| `TEAM_MEMBER` / `DEV` команды A | Run Launch/Console, schedules, свои Project Settings, input/approval при совпадении роли | Catalog edit, Flow Debug, глобальные settings edit, Product Pipeline, проект B |
| `QA`, `SA` команды A | Просмотр своего Run, комментарии и голосование в своих reviewer-слотах | Решение за другую роль или повторное голосование |
| `DEV` команды B | Собственные проекты и Run | Проект A, его gate, Run и настройки |

У `DEV`, `QA`, `SA` инженерные возможности команды, но в `assignee`, `reviewers` и `allowed_roles` требуется **точное** совпадение роли. Проверять UI и прямой API: скрытая кнопка сама по себе не доказывает запрет. Матрица основана на [AuthorizationService.java](../../backend/src/main/java/ru/hgd/sdlc/application/authz/AuthorizationService.java) и [ролях](../user-guide/team-setup/roles-and-permissions.md).

## Фаза 0. Пустой стенд → готовый проект

Эта фаза выполняется **перед J00** в связном проходе. В независимых Playwright-тестах нужный префикс готовить через API fixture, сохраняя те же проверки. Все записи ниже относятся только к новому E2E backend/БД. `J` — суффикс из таблицы данных.

### B00. Поднять нулевую систему и войти первым администратором

1. Запустить [run-local.sh](../../e2e/scripts/run-local.sh) без `--skip-backend`, с новой H2 и отдельным `workspace_root`; проверить, что `/api/flows`, `/api/projects` пусты, а Liquibase создал Default Team (`00000000-0000-0000-0000-000000000001`). В профиле `e2e` [application-e2e.yml](../../backend/src/main/resources/application-e2e.yml) уже создаёт `admin/admin`; войти им через UI, сверить `/api/auth/me` и `ADMIN`. На общем стенде этот шаг не исполнять.
2. Отдельным тестом **реального первого запуска** переопределить `auth.initialization.mode=bootstrap`, задать уникальный `INITIAL_ADMIN_USERNAME=qa-bootstrap-<J>` и `INITIAL_ADMIN_PASSWORD_FILE` во временном каталоге стенда; пароль не писать в repo/лог. Войти этим пользователем, проверить `ADMIN`. Это отдельная ветка от обычного `e2e` seed, который сейчас используется всеми тестами. Проверку повторного старта с той же БД выполнять в отдельной fixture с сохраняемой тестовой БД: H2 `mem` текущего runner при остановке backend исчезает.

**Оракул:** одна запись ADMIN, Default Team существует, пользовательских команд/проектов/элементов каталога/Run нет, профиль и `workspace_root` проверены до записей. Для ветки bootstrap состояние `auth_bootstrap_state=CREATED`; для seed-ветки достаточно входа и `/api/auth/me`.

### B01. Проверить Default Team, создать новую команду и участников

1. Под ADMIN открыть Teams. Убедиться, что Default Team **уже создана миграцией** и имеет `default_team=true`; повторно её не создавать. Создать команду `Journey A <J>` через UI (`POST /api/admin/teams`), сохранить её `team_id`; отдельно создать `Journey B <J>` для проверки изоляции.
2. Через Users создать `qa-dev-a-<J>` с ролью `DEV` в A и `qa-dev-b-<J>` с `DEV` в B, затем `FLOW_CONFIGURATOR`, `PRODUCT_OWNER`, `QA` и `SA` по матрице J00. Войти каждым, сверить team scope и доступные пункты UI/API.

**Оракул:** `/api/teams` и `/api/admin/teams` содержат ровно одну default-команду плюс A/B; роли и `team_id` из `/api/auth/me` совпадают с заданными; B не видит проекты, Run и настройки A. Каталог сейчас читается всеми аутентифицированными пользователями независимо от команды.

### B02. Добавить SCM provider и GitHub-проект

1. Под ADMIN в обычном CI создать provider `journey-local-<J>` с API base `http://localhost` по приёму [World.ensureScmProvider()](../../e2e/fixtures/api-world.ts); он нужен для `file://localhost` fixture. В отдельном сетевом прогоне создать `journey-github-<J>` с типом `github`, API base `https://api.github.com`, сервисным username и токеном интеграционного прогона; сохранить `scm_provider_id`. Проверить, что API возвращает признак наличия token, но не его значение.
2. На отдельном интеграционном стенде создать в команде A проект `journey-github-<J>` с URL `https://github.com/npronnikov/Logos`, alias `main`, branch `logos`, ссылкой на GitHub provider; запустить короткий Flow в `local` mode и проверить реальный clone/`base_head_sha`. В обычном CI создать исполняемый проект A с собственным bare Git URL и локальным provider; проверить checkout без сети. Push вынести в J18 после включения этой проверки.
3. Проверить ошибку при подмене URL на хост, не соответствующий provider. Под `qa-dev-a-<J>` проект A доступен, под `qa-dev-b-<J>` скрыт. Для внешнего push/PR позже создать **второй** проект на выделенном тестовом GitHub/GitVerse репозитории с отдельным токеном из секции выше; Logos не использовать как цель записи.

**Оракул:** `GET /api/settings/scm-providers`, `GET /api/projects/{id}`, сохранённые `team_id`/provider/repo/branch и SHA Run. Без `E2E_SCM_TOKEN` сетевой пункт явно пропускается как неготовое окружение; локальный CI-пункт остаётся обязательным.

### B03. Подключить Jenkins external gate к исполняемому проекту

1. Запустить [эмулятор Jenkins](../../tools/jenkins-emulator/README.md) для полного прохода, включая «Проверить подключение». Для проверки выбора адаптера/dispatch в E2E можно использовать [FakeJenkins](../../e2e/fixtures/fake-jenkins.ts) на динамическом порту. В Project Settings → External Gates создать активный `jenkins` adapter: `connection.baseUrl=<URL эмулятора>`, `connection.username=svc-e2e`, `job.path=e2e/gate-job`, `completion_mode=polling`, interval 5 s, timeout 300 s, отдельный временный secret.
2. Привязать Flow из [external-gate.yaml](../../e2e/fixtures/flows/external-gate.yaml) к проекту с **тестовым Git remote, допускающим push**; проверить выбор adapter в Launch и позже failure → rework → success в J20. Не привязывать этот путь к read-only Logos: external gate публикует рабочую ветку в remote.

**Оракул:** adapter `ACTIVE`, connection check успешен, secret не возвращается API; запросы и два build видны в эмуляторе, Run идёт по правильным переходам.

### B04. Подключить MCP с инструментами проекта

1. Запустить [tools/mcp-server/mcp-http.sh](../../tools/mcp-server/mcp-http.sh) на свободном локальном порту, проверить `tools/list`: `validate_flow`, `get_ticket`. Под `qa-dev-a-<J>` в Project Settings → MCP servers создать включённый `demo-ticket` с `REMOTE_ENDPOINT` URL `http://127.0.0.1:<port>/mcp`, взяв структуру из [project-config.json](../../tools/mcp-server/project-config.json).
2. Проверить render preview и прямой вызов `get_ticket(DEMO-101)` → ожидаемые `output_path=docs/ticket-result.txt` и `content`. Создать одноимённый global MCP под ADMIN как отдельный RBAC/precedence вариант J17; проверить, что команда B не может изменять сервер проекта A.

**Оракул:** конфигурация проекта и список эффективных серверов, `tools/list`/`tools/call`, MCP preflight Flow; для реального вызова из AI-ноды нужен отдельный прогон с Qwen, поскольку `e2e` использует stub-agent.

### B05. Создать team-каталог из версий в репозитории

1. Под `FLOW_CONFIGURATOR` прочитать исходные версии [generate-visual-form/1.0/SKILL.md](../aidlc/skills/generate-visual-form/1.0/SKILL.md), [ticket-over-mcp/1.0/FLOW.yaml](../aidlc/flows/ticket-over-mcp/1.0/FLOW.yaml) и [gate-rework.yaml](../../e2e/fixtures/flows/gate-rework.yaml). Создать **новые** Skill, Subagent и Flow с ID `journey-...-<J>`, версией `0.1`, `scope=team`, `team_code` команды A; взять текст из этих файлов и адаптировать agent/refs под выбранный runtime. Создание проверить в UI, содержимое/версии через API. Для отсутствующего в репозитории Subagent использовать definition из J03.
2. Опубликовать компоненты, собрать Flow с точными `skill_refs`, `subagent_refs`, `mcp_refs` и gate. Проверить, что `team_code` сохранён и компоненты доступны для чтения пользователю B, но B не может их редактировать как `DEV`; B по-прежнему не имеет доступа к проекту/Run A. Дальше исполнить J06–J20 на подготовленном проекте.
3. Отдельно выполнить J01 с каталогом из локального Git snapshot: сохранить URL, branch и commit SHA fixture, импортировать и проверить версии. Проверку настоящего GitVerse URL/ветки проводить отдельным сетевым прогоном, не делать её зависимостью основных сценариев.

**Оракул:** team scope, version/content refs, доступ по ролям, run snapshot; замена исходного файла в fixture должна менять проверяемый хеш/ожидаемый контент намеренно. В текущем коде `scope=team` означает inline-хранение содержимого, **не ограничение чтения по команде**: см. [CatalogContentResolver](../../backend/src/main/java/ru/hgd/sdlc/application/execution/CatalogContentResolver.java) и [AuthorizationService](../../backend/src/main/java/ru/hgd/sdlc/application/authz/AuthorizationService.java).

### J00. Войти под всеми ролями и проверить границы доступа

**Дано:** созданные изолированные команды A/B и пользователи из таблицы; отдельный проект и Run в каждой команде.

1. Войти последовательно под каждым пользователем, записать ответ `GET /api/auth/me`: `global_role`, `team_role`, `team_id` и `permissions`. После выхода проверить, что прежний токен не открывает Run. В ручном проходе отдельно использовать имеющиеся `admin` и `dev` с паролями, переданными пользователем для локального стенда; не сохранять пароли в отчёте или repo.
2. Для каждой роли проверить наличие/отсутствие навигации из матрицы, затем прямые GET/POST к тем же ресурсам. `ADMIN` видит A+B; командный пользователь видит только своё. `FLOW_CONFIGURATOR` не создаёт пользователей и глобальный MCP; `PRODUCT_OWNER` входит в Product Pipeline, но не управляет Run Console и Project Settings; `DEV` делает обратный набор инженерных действий.
3. В проверке gate различать `TEAM_MEMBER`, `DEV`, `QA`, `SA`: совпадение только по инженерным возможностям не даёт права голосовать за чужую точную роль.

**Оракул:** backend `permissions`, область списков, HTTP 403/404 для чужого scope и отсутствие побочного изменения. Для текущего `dev` точную роль фиксировать по `/api/auth/me`, а не выводить только из внешнего вида меню.

## Фаза I. Каталог и строительные блоки

### J01. Удалённый каталог: импорт, поиск, версия, повторная синхронизация

**Акторы:** `ADMIN` или `FLOW_CONFIGURATOR` для настройки; `dev` для чтения. **Дано:** в отдельном интеграционном прогоне Qwen runtime, GitVerse provider и явно заданные URL/ветка текущего каталога; в CI — отдельный тестовый catalog Git с `flows/`, `skills/`, `subagents/`, зафиксированный при bootstrap стенда.

1. Администратор открывает Settings → Catalog, сверяет SCM provider, URL, branch и checksum; запускает «Обновить каталог из удалённого репозитория», затем открывает Flow/Skills/Subagents и фильтр `qwen`.
2. На чистом стенде ожидаются импортированные `published` версии, сохранённые `canonical_name`, `coding_agent`, `scope`, `team_code`, файлы Skill и definition Subagent; второй import без изменений не дублирует версии.
3. `dev` ищет `ticket-over-mcp`, `generate-visual-form`, `openspec-full-cycle`, открывает граф/YAML и версии, но не может сохранить изменения; draft чужой команды не становится доступным для запуска.
4. Отдельно подставить каталог ветки другого агента (`claude` при `qwen`) и проверить отсутствие совместимых вариантов или явную ошибку совместимости.

**Оракул:** число и состав `/api/flows/query`, `/api/skills/query`, `/api/subagents/query`; UI совпадает с API. Сначала подтвердить через Settings точные URL/ветку fixture и отдельный `workspace_root`. Для нынешнего стенда ожидается зафиксированная ошибка зеркала, это дефект/блокер успешного пути, а не успешный import. Руководство [test-catalog.md](../user-guide/tutorials/test-catalog.md) приводит другой пример URL/ветки; в интеграционном прогоне использовать явно выбранную фактическую конфигурацию.

### J02. Создать собственный Skill и опубликовать

**Актор:** `ADMIN`/`FLOW_CONFIGURATOR`. **Данные:** `skill_id=journey-review-<J>`, `coding_agent=qwen` (в CI `claude`), `scope=team`, `team_code` команды A, `platform_code=BACK`, `skill_kind=review`; `SKILL.md` с краткой инструкцией «проверь qa/journey-note.txt; в отчёте укажи найденные строки и решение»; дополнительный `references/checklist.md` с двумя пунктами.

1. Catalog → Skills → Новый навык: заполнить метаданные, создать два файла, сохранить draft. Повторно открыть и проверить байтовое содержимое файлов и версию `0.1`.
2. Проверить, что `dev` видит опубликованный Skill, но не имеет Save/Publish; до публикации draft не выбирается как `skill_refs` обычного Run.
3. Опубликовать team-версию, проверить `published`, поиск по ID, полный список файлов и контент через API. Создать следующую draft-версию, изменить checklist; исходная опубликованная версия и уже созданный Run должны остаться прежними.

**Оракул:** `GET /api/skills/{id}/versions`, `.../files` и карточка каталога. Вариант ошибки: отсутствует корневой `SKILL.md` или Skill другого `coding_agent` → валидатор/запуск не принимает ссылку.

### J03. Создать собственный Subagent и опубликовать

**Актор:** `ADMIN`/`FLOW_CONFIGURATOR`. **Данные:** `subagent_id=journey-qa-<J>`, Qwen definition с frontmatter `name`, `description`, `model: inherit` и инструкцией «проверь файл, тесты и верни краткий отчёт с вердиктом»; `scope=team`, команда A.

1. Catalog → Subagents → Новый субагент: заполнить метаданные/definition, сохранить draft, открыть preview, опубликовать.
2. В новом Flow выбрать точную ссылку `journey-qa-<J>@0.1`; проверить, что runtime snapshot закрепляет её. Создать `@0.2`; старый Run не должен перейти на неё.
3. Под `dev` проверить read-only карточку. В негативном варианте сослаться на несуществующую или несовместимую с агентом версию.

**Оракул:** версии и definition через `/api/subagents/...`; ошибки `SUBAGENT_NOT_FOUND`/`CODING_AGENT_MISMATCH` по контракту. Для Codex definition делать TOML, а не копировать Qwen frontmatter.

### J04. Повторно использовать импортированные Skill/Subagent

**Актор:** автор Flow. **Данные:** из текущего Qwen каталога `generate-visual-form@1.0` + `visual-form@1.1`, либо `bmad-intent-plan@1.0` и соответствующие BMAD Subagents. В CI импортировать эквивалентные fixture-версии.

1. Выбрать уже опубликованные компоненты, прочитать их version, agent и scope. Добавить ссылки к AI-ноде нового Flow.
2. Сохранить/валидировать Flow; проверить, что ошибки нет. Заменить одну ссылку на draft/другой agent и получить точную ошибку.
3. После публикации более новой версии Skill повторить старый Run: он продолжает использовать зафиксированную версию.

**Оракул:** `skill_refs` и `subagent_refs` в сохранённом YAML и run snapshot, а не только подписи в UI.

## Фаза II. Проект и собственный Flow

### J05. Создать Git-проект и подготовить контекст

**Акторы:** `ADMIN`, затем `dev` команды A. **Данные:** основной CI-проект `journey-a-<J>` на локальном bare Git с provider `http://localhost`, alias `main`, branch `main`; отдельный сетевой проект B02 на GitHub Logos (`logos`) с GitHub provider и сервисным токеном.

1. Создать проект через UI, убедиться, что `name`, provider, repo URL, alias, branch, team сохранены. Отдельно проверить ошибку для URL, не соответствующего SCM provider, и ветки, которой нет.
2. `dev` команды A видит проект и Settings; `dev` команды B не видит и получает 403/404 на прямой API-доступ. `PRODUCT_OWNER` может создать проект только в своей команде и не управляет его Settings.
3. Добавить Project Rules с одной проверяемой инструкцией (`qa/journey-note.txt` не удалять); создать Launch Profile с конкретным Flow, branch и mode. Сверить, что запуск по профилю воспроизводит параметры.

**Оракул:** `GET /api/projects`, project detail, launch parameters нового Run, `base_head_sha`; clone проверять после запуска, для локального bare Git дополнительно читать ref/commit из remote. Исходный Logos уже используется живыми проектами, но для повторяемого E2E локальный repo надёжнее.

### J06. Создать Flow с command, human_input, approval и terminal

**Актор:** автор каталога. **Данные:** новый `id=journey-gates-<J>`, версия `0.1`, команда A, `start_node_id=seed`, `failure_node_id=failed`; взять проверенный каркас из [smoke.yaml](../../e2e/fixtures/flows/smoke.yaml). `seed` записывает `qa/journey-note.txt` со строкой `draft <J>` и объявляет run-scoped `produced_artifact`; `input` получает `artifact_ref` `by_ref`, `modifiable:true`, `required:true`, `node_id:seed`; `approval` показывает diff; `done` и `failed` — terminal.

1. Через «Новый сценарий» заполнить ID/title/agent/scope/team и собрать граф в UI или вставить YAML. Связи: `seed.on_success → input`, `input.on_submit → approval`, `input.on_rework → seed`, `approval.on_approve → done`, `approval.on_rework → seed`.
2. Сохранить draft и повторно открыть: поля YAML, граф и inspector должны описывать одни и те же ноды/переходы. Статическая проверка должна пройти.
3. Негативно удалить `node_id` у `artifact_ref`, изменить transition на несуществующий ID, сделать цикл AI/command без лимита; валидатор должен показать адресную ошибку и не публиковать такую редакцию.

**Оракул:** `POST /api/flows/validate`, сохранённый `flow_yaml`, количество нод и рёбер в UI. Это самостоятельный authoring-сценарий: существующий E2E smoke проверяет runtime, но почти не проверяет сам редактор.

### J07. Собрать AI Flow из собственного и готового каталога

**Данные:** новый `journey-ai-<J>@0.1`; `ai-plan` с `skill_refs: [journey-review-<J>@0.1]`, `subagent_refs: [journey-qa-<J>@0.1]`; `ai-implement` с `instruction`, явно включающей `${run.feature_request}`; затем `command-test → approval → done`. Другой вариант — `openspec-full-cycle@1.0` или BMAD как исходный шаблон, скопированный в **новый ID**, с заменой ссылок на собственные версии.

1. Скопировать граф/YAML опубликованного Flow либо построить новый, указать `forked_from=<source>@<version>` при создании производного. Использовать точные versioned refs; установить `routing_type=static` или два явных `on_*` для dynamic route.
2. Проверить preview инструкции, Skill/Subagent references и ожидаемые project/run artifacts. Для real-agent интеграции дать простую задачу: «создай `qa/journey-note.txt` с `journey <J>` и запусти одну проверку».
3. Проверить путь с custom Skill/Subagent, затем путь с импортированными; при подмене agent/несуществующей версии запуск должен быть отклонён до исполнения AI-ноды.

**Оракул:** снимок зависимостей Run, node log, step summary, файл и audit. В CI stub-agent проверяет только wiring; следование реальным инструкциям требует отдельного Qwen-прогона.

### J08. Версионирование и публикация Flow

**Актор:** автор, затем проверяющий публикацию. **Данные:** `journey-gates-<J>@0.1` draft и следующая `@0.2`.

1. Запустить Debug для draft и проверить успех; опубликовать `@0.1` через доступный для scope путь (direct team или approval/PR для organization). Убедиться, что обычный Run Launch предлагает published, а не draft.
2. Из published начать новую draft-версию, изменить instruction, сохранить; прежнюю версию открыть read-only. Создать Run на `@0.1`, опубликовать `@0.2`, затем проверить, что его snapshot/история остались `@0.1`.
3. Для organization проверить pending → approve/reject/withdraw/retry publication, включая причину отказа; после отказа исправить и отправить снова.

**Оракул:** `/api/flows/{id}/versions`, publication queue, конкретная версия в Run. Не считать публикацию Flow в catalog равной публикации кода Run в SCM.

## Фаза III. Запуск, ввод, ревью и отладка

### J09. Параметры запуска и `env`

**Акторы:** `dev` команды A и `ADMIN`. **Данные:** `feature_request="Создай qa/journey-note.txt для <J>"`; AI instruction `${env.ticket_number}`, значение `DEMO-101`; необязательный `${env.ENVIRONMENT!'test'}`; model из preflight; `publish_mode=local`.

1. Выбрать проект, репозиторий/ветку, published Flow, model, gate mode; убедиться, что форма показывает обязательный `env.ticket_number`. Пустое значение блокирует запуск, `DEMO-101` попадает в launch params и отрендеренную AI instruction.
2. Отдельно создать Flow, где `${env.QA_VALUE}` стоит **только в command instruction**. Форма должна предложить поле, а Run завершиться успешно с подставленным значением. Этот маршрут покрывает `developer-env-launch`.
3. Проверить `env_fields` как label/hint: метаданные меняют подпись, но не подставляют значение. Повторить Run через «Repeat» и сверить сохранённые параметры.

**Оракул:** `GET /api/runs/{id}/launch-params`, содержимое файла/лога command-ноды, значение без утечки секретов. [envVariables.ts](../../frontend/src/shared/lib/envVariables.ts) собирает обязательные переменные из AI и command инструкций.

### J10. Flow Debug: остановка, правка, checkpoint continuation

**Актор:** `ADMIN`/`FLOW_CONFIGURATOR`. **Данные:** draft из J06 или [gate-rework.yaml](../../e2e/fixtures/flows/gate-rework.yaml), отдельный тестовый проект, local publish mode.

1. Из Flow открыть Debug, запустить draft; проверить список запусков, timeline, узлы, log и audit. Для длинной command-ноды (детерминированный `sleep 30`) остановить Run до публикации.
2. Выбрать точную попытку AI/command с checkpoint, изменить **только** разрешённую `instruction`/`skill_refs`/`subagent_refs`, сохранить draft, выполнить «Продолжить с выбранной ноды».
3. Проверить новый номер attempt, восстановленные файлы, новый node log и итог. Поменять структуру графа/`env`/MCP и удостовериться, что continuation отклонён как несовместимый; `COMPLETED` Run также не продолжать.

**Оракул:** `/api/runs/{id}/nodes`, `/debug-continuation/options`, audit. Debug Run не должен выполнять обычную удалённую публикацию; external gate при наличии может иметь внешнее действие.

### J11. Human Input: обязательный файл и human-form

**Актор:** разрешённый `TEAM_MEMBER`/`DEV` или `PRODUCT_OWNER` согласно `allowed_roles`. **Данные:** J06 `qa/journey-note.txt`, отдельно [visual-form@1.1](../aidlc/flows/visual-form/1.1/FLOW.yaml) или smoke questionnaire: `summary="Journey <J>"`, `risk=low`, `areas=[backend]`.

1. Дождаться `WAITING_GATE`, открыть gate из inbox/Run, проверить инструкцию и редактируемый артефакт. Submit без обязательной правки/ответов должен оставить gate открытым и показать валидацию.
2. Изменить текст/поля, переключить Form ↔ JSON, отправить. Новый artifact version содержит введённые значения; Run переходит к следующей ноде.
3. Отдельный Run: запросить rework на input с инструкцией `Пересоздай note для <J>`, проверить новую попытку `seed`, новое gate execution и сохранённую старую историю. Чужой team/неразрешённая роль не может submit/rework через API.

**Оракул:** `current_gate`, `/api/runs/{id}/artifacts` и content версии, audit `gate_rework_requested`, номера попыток. Живой Run подтвердил этот маршрут.

### J12. Run Console: граф, логи, diff, артефакты, ссылки

**Актор:** `dev` своей команды. **Данные:** Run J06/J07 с уникальным `qa/journey-note.txt`.

1. Открыть Run из списка, фильтровать по проекту/статусу/автору, перейти к конкретной ноде и попытке, посмотреть graph, code, node log, audit, changes/diff, artifact content и launch params.
2. Сравнить UI с `/api/runs/{id}`, `/nodes`, `/tree`, `/changes`, `/diff`, `/artifacts`, `/audit`; после rework выбрать старую и новую попытку и убедиться, что контент относится к выбранной версии.
3. Проверить внутренние ссылки Run → Flow/Project/gate/artifact и внешнюю SCM/PR ссылку, когда она действительно создана: они открывают именно соответствующий объект/ветку. Для multi-repo путь и alias должны вести к правильному файлу.

**Оракул:** ID Run/node/artifact/репозитория и content hash, а не только статусный badge.

### J13. Human Approval: diff, комментарии, rework keep/discard, approve

**Акторы:** assignee и `ADMIN`. **Данные:** две changed files `qa/Alpha.txt` с тремя строками и `qa/Beta.md`; инструкция rework по строкам Alpha и всему Beta.

1. Открыть gate, проверить Source/Diff и артефакты, добавить inline-комментарий на диапазон Alpha и комментарий на весь Beta. Отправить rework с выбранными комментариями и `keep_changes=true`, `session_policy=new_session`.
2. Проверить audit с полной инструкцией, переход к целевой AI/command-ноде, attempt +1 и повторное approval. Вторая попытка должна реально обработать замечания, если это real-agent или детерминированная command-фикстура.
3. В отдельном Run проверить `keep_changes=false`: workspace восстанавливается к checkpoint; старые изменения остаются только в истории. Повторное решение после rework — Approve с комментарием → `COMPLETED`.

**Оракул:** audit, номера попыток, содержимое и diff до/после, итоговый `COMPLETED`. Rework instruction не попадает в AI сам собой: Flow должен читать `${(step["approval"].rework_instruction)!""}`.

### J14. Множественное ролевое ревью

**Акторы:** `DEV` assignee, `QA` и `SA` reviewers, `ADMIN`, чужой `DEV`. **Данные:** [multi-review.yaml](../../e2e/fixtures/flows/multi-review.yaml), две changed files, `gate_mode=require_all_gates`.

1. DEV отправляет первоначальное Approve на ревью. QA и SA видят собственные слоты; до обоих вердиктов Run ждёт. Комментарии доступны, но голос QA не закрывает слот SA.
2. Оба Approve → автоматическое закрытие; во втором Run QA=Rework, SA=Approve → финальное решение возвращается DEV, который выбирает Rework и видит собранные замечания.
3. Проверить точную роль: другой DEV/TEAM_MEMBER и пользователь команды B не занимают слот; второй пользователь QA после первого голоса не переголосовывает; после закрытия gate история read-only. `ADMIN` может операторски завершить решение assignee, но не получает reviewer-слот просто по глобальной роли.

**Оракул:** `/api/runs/{id}/gates`, review slots, audit, HTTP 403/409 на отрицательных шагах.

### J15. Takeover и вопросы агенту

**Актор:** разрешённый assignee. **Данные:** gate с `allowed_actions: [approve, rework, takeover]`, проверяемый файл `qa/journey-note.txt`.

1. На approval задать агенту уникальный вопрос `Почему изменён файл <J>?`, проверить новый ответ в UI и истории; старый одинаковый ответ не засчитывать.
2. Запустить Takeover → `HUMAN_TAKEOVER`, открыть файл через Code, поправить строку, завершить takeover, затем Approve. Если сценарий допускает завершение без новых коммитов, проверять специальное разрешение явно.
3. У другого пользователя/неподходящего статуса действие должно быть недоступно; итоговый diff и audit должны отражать человеческую правку.

**Оракул:** Run status, hash файла, audit `human_takeover_completed`, контент истории чата.

### J16. Dynamic routing, ошибки, retry и восстановление

**Данные:** отдельный Flow с `ai-assess` и `on_small_change/on_large_change`, command с контролируемым первым отказом, `retry_policy.attempts=1`, terminal failed. В E2E использовать stub, возвращающий заранее заданный route.

1. Прогнать два route и сверить выбранный handler с step summary. Неизвестный route должен дать `NODE_SUMMARY_VALIDATION_FAILED`/ошибку маршрутизации.
2. Первый временный отказ ноды → автоматическая вторая попытка; после окончательного сбоя проверить `FAILED`, код ошибки, node log и audit. Ручной Retry выполняет checkpoint именно failed-попытки.
3. Cancel на gate → `CANCELLED`; Repeat создаёт новый Run с сохранёнными launch params. Для `PUBLISH_FAILED` Retry publish повторяет публикацию, а не исполнение Flow.

**Оракул:** статусы, attempt count, отсутствие дублированных побочных действий, событие cancel/retry. Не смешивать retry ошибки с бизнес-rework gate.

## Фаза IV. Внешние инструменты и автоматизация

### J17. MCP: проектная настройка и реальный вызов инструмента

**Акторы:** `ADMIN` для global MCP, `dev` для MCP своего проекта. **Данные:** `demo-ticket`, HTTP `http://127.0.0.1:3333/mcp`, [project-config.json](../../tools/mcp-server/project-config.json), `ticket-over-mcp@1.0`, `env.ticket_number=DEMO-101`; сервис из [tools/mcp-server](../../tools/mcp-server/README.md).

1. До создания сервера выбрать Flow: preflight показывает `ai-write-ticket → demo-ticket`, Launch заблокирован (`MCP_REF_NOT_FOUND`). Создать включённый сервер проекта, проверить render preview, затем успешный preflight.
2. В CI со stub-agent проверить прямой `tools/call get_ticket`, MCP preflight и передачу настроенного server reference в Run; stub не обязан создать файл по тексту задачи. В отдельном прогоне с реальным Qwen запустить с `DEMO-101`, дождаться `docs/ticket-result.txt`, сравнить содержимое **с ответом `get_ticket`**, затем Approve. Повторить с `DEMO-102` и другим текстом.
3. Выключить сервер проекта при существующем одноимённом global: проектный disabled перекрывает global, preflight `MCP_REF_DISABLED`. Неизвестный тикет даёт ошибку инструмента без выдуманного файла. Пользователь команды B не меняет сервер проекта A; `dev` не создаёт global MCP.

**Оракул:** preflight `/api/runs/mcp-preflight`, контент файла, node log, отказ API. На текущем живом проекте сервер отсутствует, успешный путь пока не выполнялся.

### J18. External Git: clone, публикация Branch/PR/direct push (отложено)

**Акторы:** инженер своей команды и оператор SCM. **Данные:** локальный bare Git remote для обязательного CI, выделенный внешний тестовый GitHub/GitVerse repo для сетевого прогона; ветка `main`, уникальная `work_branch=qa/journey-<J>`, Flow с project mutation `qa/journey-note.txt`.

1. После включения push-сценария запустить в `branch` на локальный bare remote: проверить clone исходного SHA, commit, `refs/heads/qa/journey-<J>`, SHA и содержимое `qa/journey-note.txt` непосредственно командой Git по bare remote. Проверить совпадение с Run publication state. Этот шаг доказывает реальный push без внешнего репозитория и токена.
2. `direct_push` выполнять только в отдельную disposable-ветку bare remote: проверить новый SHA именно там. Остальные сценарии Run, gate и rework использовать `local`/`branch` согласно своей цели, без создания PR.
3. **Отдельный низкоприоритетный сценарий PR:** в выделенном внешнем GitHub/GitVerse repo с токеном сервисной учётки запустить `pr` и проверить PR через API провайдера, source/target branch, title/body и статус публикации. Альтернатива без внешнего репозитория — сначала добавить E2E mock SCM API или локальный Git forge; текущий bare remote сам PR не создаёт.
4. Негативный внешний вариант: просроченный/отозванный токен определить preflight до Run; отдельно имитировать потерю write-доступа после checkout → `PUBLISH_FAILED`, восстановить credential и Retry publish без повторного исполнения нод.
5. В `local` не ожидать remote branch/PR. После `FAILED` в отдельном интеграционном кейсе проверить «Сохранить в failure/<runId>» и повтор push при частичном сбое.

**Оракул:** Git refs/commit SHA и контент удалённого **тестового** repo + publication state Run; не полагаться только на текст toast. Реальный `Logos` годится для clone и изучения UI, но не для этих push-проверок.

### J19. Multi-repo, alias и изменения

**Данные:** два локальных bare repo `backend`/`frontend`, разные файлы `qa/back.txt`/`qa/front.txt`, `multirepository:true`, aliases `back`, `front`.

1. Создать Project с двумя URL, запустить Flow с обоими alias и отдельными branch overrides; проверить оба `base_head_sha` и содержимое checkout.
2. Действие Flow меняет файл в каждом repo. В Run Changes/Code открыть оба, сверить alias, workspace path и content/hash. Rework/Debug continuation восстанавливает checkpoint обоих repo.
3. Удалить/не выбрать обязательный alias при запуске → адресная ошибка до старта. Изменение состава репозиториев проекта не должно ретроспективно менять уже созданный Run.

**Оракул:** run repositories, `/changes`, `/file`, Git SHA и итог публикации каждого repo.

### J20. Jenkins/GitLab external gate, polling и callback

**Данные:** [external-gate@1.0](../aidlc/flows/external-gate/1.0/FLOW.yaml), проектный Jenkins adapter, [эмулятор](../../tools/jenkins-emulator/README.md) на `127.0.0.1:8089`: build 1=`FAILURE`, build 2=`SUCCESS`; `env.KEY=qa-gate-<J>` для параметров.

1. Создать/активировать адаптер, проверить соединение; при нескольких активных адаптерах выбрать нужный в Run Launch. Без выбора/обязательного env запуск блокируется до обращения к Jenkins.
2. Run: `create-file → verify-file → create-file → verify-file → terminal`; проверить `WAITING_EXTERNAL_GATE`, два build, `on_rework` после первого и `COMPLETED` после второго, сохранённые HTTP exchanges с маскировкой секретов.
3. Отдельный callback-путь запускать только с `HGSDLC_EXTERNAL_GATE_CALLBACK_BASE_URL`; повтор event ID должен быть идемпотентен, неверный token отклонён. Timeout ведёт по `on_timeout` и даёт `FAILED` согласно Flow.

**Оракул:** `/api/runs/{id}/external-gates`, exchanges, attempt count, audit, состояние эмулятора. Polling/rework уже наблюдался в прежнем ручном проходе; callback на нынешнем backend блокируется отсутствующим base URL.

### J21. Schedule и Launch Profile

**Актор:** `dev` своей команды. **Данные:** опубликованный короткий command Flow, cron `*/30 * * * * *`, timezone `Europe/Moscow`, overlap `SKIP`, `publish_mode=local` в E2E.

1. Сохранить именованный Launch Profile, выбрать его в Run Launch и сравнить project/Flow/repositories/env/mode. Создать schedule из тех же параметров; `trigger now` создаёт один Run.
2. Проверить автоматическое срабатывание в интервале, затем pause и отсутствие новых Run, resume и изменение cron. Для external gate расписание должно закреплять выбранный adapter ID даже после добавления второго адаптера.
3. Чужая команда не видит/не меняет schedule; `PRODUCT_OWNER` не получает операции Run Console. Не оставлять частый cron активным после ручного прохода.

**Оракул:** `/api/run-schedules`, `next_fire`, число и launch params созданных Run. На живом стенде такой schedule уже проверялся и был поставлен на pause.

### J22. API key, исходящий webhook и внешние ссылки

**Актор:** `ADMIN` для ключа, инженер проекта для webhook. **Данные:** отдельный ключ только для проекта A, локальный [webhook-receiver](../../tools/webhook-receiver/README.md), события запуска/завершения/external gate.

1. Создать scoped API key и вызвать `POST /api/external/v1/runs/launch` для проекта A; получить Run ID. Тот же ключ для B → 403, revoked key → отказ. Секрет ключа не писать в Flow/log/артефакт.
2. Настроить исходящий webhook проекта на локальный receiver; создать Run, проверить событие, payload/run ID и статус доставки. Повтор доставки не должен превращаться в новый Run.
3. Открыть ссылки из события/Run (если UI их показывает), проверить переход к правильному Run и проекту. Для исходящего HTTPS URL использовать только контролируемый endpoint.

**Оракул:** API response, webhook delivery records, записи receiver, отсутствие секретов в журнале.

### J23. Отчётность и эксплуатация

**Акторы:** `ADMIN`, `FLOW_CONFIGURATOR`, `dev` своей команды. **Данные:** completed/failed/cancelled Runs сценариев выше.

1. Analytics: фильтровать по команде, проекту, участнику и времени; сверить числа с `/api/runs` и ожидаемой областью видимости. `dev` команды A не видит метрики/Run команды B.
2. Overview/Run Console: проверить счётчики active/waiting/failed/completed, обновление после решения gate; Audit/Log открывают выбранную попытку.
3. Опционально для операторов: Benchmark по двум завершённым Run на одном source case, затем verdict/export. Это экспериментальная возможность, доступная по `/benchmark`; её не включать в обязательный smoke, пока нет стабильного real-agent/stub evidence.

**Оракул:** численные значения и API, роль и scope; не считать старые Runs пригодными для benchmark, если очищен workspace.

### J24. Продуктовый путь владельца продукта

**Акторы:** `dev`/`TEAM_MEMBER` подготавливает Launch Profile; `PRODUCT_OWNER` своей команды использует «Идея → Разработка». **Данные:** отдельный короткий опубликованный Flow `journey-po-<J>@0.1`, проект A, профиль `PO smoke <J>` с alias `main`, branch `main`, `publish_mode=local`, `gate_mode=require_po_gates_only`; запрос «Сформулируй требования к функции <J>».

1. Инженер сохраняет профиль и разрешает его владельцу продукта. Под `PRODUCT_OWNER` выбрать проект/профиль; перед запуском проверить read-only подтверждение project, Flow, repo, target branch, publish mode и gate mode. Владелец не должен произвольно менять технические параметры профиля.
2. Запустить Run через Product Pipeline, наблюдать этапы/прогресс, ответить на gate только если он назначен роли `PRODUCT_OWNER`. Gate с `assignee=DEV` при `require_po_gates_only` не должен требовать решения PO.
3. Сравнить Run и launch params с профилем. Под `dev` проверить отсутствие Product Pipeline, но доступ к инженерному Run Console; под PO проверить отсутствие Run Console operations. Пользователь команды B не выбирает проект/профиль A.

**Оракул:** `GET /api/runs/{id}/launch-params`, фактический gate status, permissions. UI подтверждения описан в [ProductPipelinePage.tsx](../../frontend/src/domains/project/pipeline/ui/ProductPipelinePage.tsx).

### J25. Локальный CLI как отдельный установочный маршрут

**Актор:** оператор изолированного окружения. **Данные:** временный user home, отдельный порт, тестовый distribution server и фиксированная опубликованная JAR. **Не запускать против уже работающего общего стенда.**

1. `hgsdlc doctor` показывает Java 21, Git, runtime agent и недостающие зависимости; `hgsdlc version` и `hgsdlc run --version <known>` различают версию CLI и приложения.
2. Запустить приложение на отдельном порту, дождаться health, войти `admin`, выполнить короткий Flow J06, проверить `hgsdlc logs`, затем `hgsdlc stop` и отсутствие слушающего процесса.
3. Проверить ошибки неверной версии/повреждённой JAR и что CLI не подменяет запрошенную версию. Настройки БД и encryption key хранить только в защищённом тестовом конфиге.

**Оракул:** exit codes CLI, health endpoint, UI Run и отсутствие лишнего Java-процесса. Команды и ограничения описаны в [cli/README.md](../../cli/README.md); это отдельный медленный smoke, а не каждый PR E2E.

## Что уже покрыто и что добавить первым

Автоматические сценарии без Git push: [developer-team-journey.spec.ts](../../e2e/tests/developer-team-journey.spec.ts) покрывает B00/B01/B02(локальный SCM)/B05/J00/J07/J12 по связной цепи DEV; [developer-integrations-journey.spec.ts](../../e2e/tests/developer-integrations-journey.spec.ts) покрывает B03/B04 с Jenkins emulator и прямым MCP `get_ticket`; [catalog-local-snapshot.spec.ts](../../e2e/tests/catalog-local-snapshot.spec.ts) покрывает локальный вариант J01; [developer-env-launch.spec.ts](../../e2e/tests/developer-env-launch.spec.ts) покрывает J09 с вводом `env` через UI и подстановкой в command. UI-создание и публикацию Skill/Subagent/Flow проверяют `skill-create`, `catalog-lifecycle`, `flow-authoring-ui`; путь PO — `product-owner-profile-journey`; доставку webhook и фильтры Analytics — `run-webhook-analytics`. Пауза и возобновление добавлены в `external-gate-schedule`. Отдельный [github-multirepo.spec.ts](../../e2e/live-tests/github-multirepo.spec.ts) проверяет read-only fetch двух публичных GitHub репозиториев по pinned SHA и один multi-repo Run, но не входит в сетенезависимый CI. Реальный bootstrap первого ADMIN, Qwen, push и PR этими Playwright-сценариями не проверяются.

| Группа | Имеющиеся E2E | Приоритет нового сценария |
|---|---|---|
| Проект/Git/multi-repo | `admin-project-from-key`, `multi-repo-checkout`, `multi-repo-changes-view`, `developer-team-journey`; optional `github-multirepo` | J18 push в локальный bare remote и один PR-кейс позже |
| Каталог | `catalog-lifecycle`, `skill-create`, `flow-authoring-ui`, `catalog-search`, `catalog-local-snapshot` | Полное редактирование всех версий и reuse импортированных refs |
| Debug/runtime | `flow-debug-*`, `flow-happy-journey`, `ai-stub-agent`, `run-*`, `developer-env-launch` | J09 Repeat с сохранением env, J10 реальные ограничения continuation, J12 история попыток |
| Gates/roles | `gate-*`, `gate-multireview`, `assistant-chat` | J11 input rework, J13 keep/discard с содержимым файлов, J14 полный UI/API RBAC |
| MCP/external | `mcp-server`, `external-gate-*`, `external-api-key-launch`, `developer-integrations-journey`, `run-webhook-analytics` | J17 полная цепь Flow → вызов MCP агентом → файл, J20 дополнительные callback ошибки |
| Автоматизация | `external-gate-schedule`, `product-owner-profile-journey` | J21 retry ошибок расписания и редактирование Launch Profile через UI |
| Product Pipeline / CLI | `product-owner-profile-journey`; CLI собственные тесты | J25 отдельный установочный smoke |

Analytics намеренно строит завершённый период **до начала текущих суток UTC** (`TeamAnalyticsService.period`), поэтому новый Run на свежем E2E стенде сразу в метриках/списке завершённых Run не виден. E2E проверяет доступные фильтры команды/проекта в UI; расчёт метрик и исторические Run покрывают backend-тесты. Для сквозной проверки нового Run в Analytics нужен управляемый clock или пересмотр окна продукта. Исследовательский E2E обнаружил, что HTTP webhook доставлялся, но история `GET /runs/{id}/outbound-records` оставалась пустой: сохранение вызывалось после commit без новой транзакции. Запись доставки переведена в отдельную транзакцию, а сценарий теперь сверяет HTTP 200 в истории.

**Рекомендуемый порядок реализации:** B00–B05 (чистый стенд, роли, SCM, проект, Jenkins, MCP, team-каталог), J00–J08 (RBAC и authoring), J09–J15 (основной путь инженера), J17/J20 (интеграции), затем остальные. В каждом тесте сохранять `run_id`, `node_execution_id`, `gate_id`, `artifact_version_id`; ожидать состояние через API polling, UI проверять по стабильным `data-testid`. Учитывать [e2e/README.md](../../e2e/README.md): тесты независимы, данные готовятся через API, assertions опираются на backend state.

## Готовое задание для регулярного прохода кодинг-агентом

> Проверь HG SDLC по `docs/qa/developer-journey-scenarios.md` на **новом изолированном E2E стенде**. Начни с B00–B05: проверь seed ADMIN и Default Team, создай команду A/B, пользователей, SCM provider, проект на локальном bare Git, Jenkins emulator, MCP server и team-каталог из файлов репозитория. Перед записью проверь H2, URL стенда, отдельный `workspace_root` и явную ссылку на тестовый каталог. На каждом запуске создай уникальный суффикс J. Затем пройди J00–J15 как связный клиентский путь без Git push; J18 и PR пока отложи. J01 с текущим GitVerse и сетевые J17–J22/GitHub выполняй отдельно при наличии выделенного стенда и нужного token; при 401/403 сообщи о недоступном credential без вывода секрета. J24 выполни под Product Owner. Для обычных проверок используй local publish mode. После каждого действия сверяй UI с API и содержимым файла/артефакта, фиксируй ID и attempt. Если шаг заблокирован, запиши точную ошибку и продолжай независимые сценарии. Не запускай полное восстановление каталога на общем стенде и не меняй общие настройки ради теста. В конце дай таблицу `ID сценария | роль | данные/Run ID | результат | фактическое поведение | ошибка/ссылка на код`, отдельно перечисли дефекты и непроверенные из-за окружения пункты. Скриншоты не создавай.

Для каждого результата применять четыре статуса: **PASS** (действие и содержимое подтверждены), **FAIL** (наблюдаемое поведение противоречит ожидаемому), **BLOCKED** (нет требуемого сервиса/доступа/исправного зеркала), **NOT RUN** (не дошли до шага). `PASS` нельзя ставить по одному toast или наличию кнопки: нужен итоговый backend state и, для файлов, проверка содержимого. Разделять найденный дефект продукта и ошибку тестовых данных. В отчёте не выводить пароли, токены, cookie, секретные env-значения и содержимое пользовательских файлов вне тестового проекта.

## Что добавить в инструкции кодинг-агентов при реализации E2E

Порядок запуска, диагностика падений и формат отчёта внесены в корневые [AGENTS.md](../../AGENTS.md) и [CLAUDE.md](../../CLAUDE.md). Ниже — подробный контракт для дальнейшего расширения набора.

Предлагаемый контракт для обоих агентов при запросе «прогони E2E»:

1. Поднять отдельный стенд командой `e2e/scripts/run-local.sh` с новой H2 БД, изолированным `workspace_root` и явным тестовым каталогом; выполнить весь запрошенный набор или путь после `--`. Не направлять Playwright на существующий рабочий backend и не использовать `--skip-backend` для этой проверки.
2. При падении сохранить текстовый результат: имя теста/шага, команду, URL/номер тестового стенда, роль, входные fixture ID, ожидаемое и фактическое состояние, HTTP status/body без секретов, релевантные `backend.log`/Playwright error, Run/gate/attempt ID и Git ref/SHA для push. Повторить только упавший тест, если это помогает отделить воспроизводимый сбой от гонки; не считать зелёный повтор доказательством отсутствия проблемы.
3. Сравнить ожидание с продуктовым контрактом: текущий код, `docs/spec`, `openspec` change, принятое требование и история изменения теста. Классифицировать причину как **регрессия продукта**, **намеренно изменённый контракт — нужен пересмотр теста**, **ошибка теста/fixture**, **ошибка окружения или просроченный SCM token**, **нестабильность/гонка** либо **причина не установлена**. Изменять тест только когда есть подтверждение изменения контракта или ошибки самого теста; не ослаблять assertion ради зелёного прогона. При регрессии исправлять продукт или оформлять дефект с воспроизведением.
4. В ответе пользователю дать таблицу `тест | статус | причина | доказательства | действие`. Для каждого FAIL/BLOCKED указать, почему это именно выбранный класс, что было проверено и что осталось неопределённым. Сообщить о внесённых исправлениях и результатах повторной проверки. Не создавать скриншоты/видео и не выводить секреты.

Для будущих сценариев сохранять те же правила; внешний GitHub/GitVerse и PR остаются отдельным этапом.
