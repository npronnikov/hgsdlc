# e2e — Playwright-тесты (регрессионная проверка на каждый PR)

Браузерные e2e-тесты покрывают отдельные функции и связные клиентские пути разработчика.
Цель — надёжная регрессионная проверка, которая запускается на каждом PR и блокирует мерж при ошибках.
Принципы: независимые сценарии, подготовка данных через реальный API, локаторы по `data-testid`,
проверки по достоверному состоянию из API (см. «Три слоя» и «Принципы» ниже).

CI подключён; фактический результат зависит также от доступности flow-фикстур (см. «Запуск»).

## Три слоя

1. **Подготовка данных через API** (`fixtures/api-world.ts`) — составной идемпотентный конструктор `World`:
   `withUser / withProject / withSubagent / importFlow / launchRun / waitForGate / submitHumanInput / listArtifacts …`.
   Используются реальные эндпоинты, **без прямой записи в БД**. Порядок зависимостей
   (team → users → project → catalog → flow → run) задаётся композицией методов, **а не порядком тестов**.
2. **Page Objects** (`pages/`) — методы предметной области (`approve()`, `takeOver()`, `chooseTeam()` …) поверх
   **`data-testid`**. Вся работа с разметкой AntD сосредоточена в одном файле `lib/antd.ts`; при обновлении
   версии antd ломается только этот модуль, а не тесты.
3. **Сценарии** (`tests/`) — независимые, каждый сам строит нужную часть данных; браузер открывается
   только там, где проверяется UI; утверждения делаются по **достоверному состоянию из API**
   (`expect.poll` на `GET /api/runs/{id}` и т. п.).

## Принципы (почему так)

- **Независимость важнее связного сценария.** Каждый `test()` зелёный и запускается сам по себе — нет
  каскадных ошибок, за прогон видны все проблемы, любой сценарий можно найти через grep и запустить для PR.
  `World.importFlow()` сохраняет фикстуру с уникальными `id` и `canonical_name`, чтобы параллельные
  сценарии не создавали и не меняли один общий черновик.
- **UI только там, где он проверяется.** Подготовка данных идёт через API (быстро и детерминированно);
  мы не ведём браузер через несколько экранов ради одного гейта.
- **Стабильные локаторы.** Предпочтительны `data-testid` и доступные имена; если компонент их не даёт, ограничивать CSS-локатор конкретной панелью и проверять итог через API.
- **Методы выражают действия, а не механику.** `gateConsole.approve()` вместо `click('.ant-drawer button')`.
- **Детерминированные сценарии** — все e2e-тесты запускаются в CI на каждом триггере (без разделения на часть/всё).

## Основные сценарии

| Раздел | test | Что доказывает |
|---|---|---|
| gates | `gate-takeover` | Human Takeover: start → `human_takeover`, continue (без новых коммитов) → `completed` |
| gates | `gate-human-input` | Заполнение опросника в UI двигает ран к human_approval |
| gates | `gate-rbac-inbox` | PRODUCT_OWNER и admin видят гейт; TEAM_MEMBER той же команды без разрешённой роли — нет |
| gates | `gate-rework` | Rework (3 строки + целый файл) перезапускает ai-ноду, повторный approve → `completed`; решение зафиксировано в аудите (`gate_rework_requested`) |
| runtime | `flow-happy-journey` | smoke-flow: input(UI) → approve(UI) → completed (сквозной) |
| runtime | `run-artifacts` | Артефакт опросника сохранён, его **контент** читается (`/artifacts/{v}/content`) и отображается на Artifacts |
| runtime | `run-code-editor` | На ране читаются изменения (`/changes`), файл читается и перезаписывается (`PUT /file`) с новым content-hash |
| runtime | `run-lifecycle-cancel` | Cancel рана на гейте → `cancelled`, аудит фиксирует `run_cancelled` |
| runtime | `ai-stub-agent` | ai-нода выполняется заглушкой claude-агента (профиль `e2e`) и доходит до `terminal` |
| runtime | `external-api-key-launch` | Внешний запуск по `Authorization: ApiKey` создаёт ран на разрешённом проекте; чужой проект → 403 |
| multi-repo | `multi-repo-checkout` | Ран мульти-репо проекта клонирует все репозитории (разные алиасы + repo_url, у каждого есть base_head_sha) |
| multi-repo | `project-repositories-patch` | PATCH проекта добавляет репозиторий; `project_type` MONOREPO → MULTIREPO |
| catalog | `catalog-lifecycle` | Publication pipeline: draft и published отражены в каталоге |
| catalog | `skill-create` | FLOW_CONFIGURATOR создаёт Skill в UI, публикует и сверяет сохранённый `SKILL.md` |
| catalog | `flow-authoring-ui` | FLOW_CONFIGURATOR собирает граф Flow в UI, публикует и создаёт следующую draft-версию |
| catalog | `catalog-local-snapshot` | Локальный Git snapshot импортирует Flow/Skill/Subagent без дублей; Flow запускается со ссылками на импортированные версии |
| catalog | `catalog-search` | Серверный поиск фильтрует карточки каталога |
| admin | `admin-team-and-users` | Команда и пользователь создаются в UI |
| admin | `admin-project-from-key` | Проект из URL репозитория создаётся и пригоден для запуска |
| roles | `product-owner-profile-journey` | DEV расшаривает Launch Profile; PO запускает из Product UI; чужая команда не может запустить |
| automation | `external-gate-schedule` | Расписание удерживает выбранный Jenkins adapter; pause блокирует trigger, resume возвращает запуск |
| observability | `run-webhook-analytics` | Completed DEV Run доставляет HTTP webhook, фиксирует историю HTTP 200; команда и проект доступны в фильтрах Analytics |

## Матрица покрытия — функциональность → тест

Обратный взгляд: какая **функциональность** платформы и каким сценарием она доказывается.

| Функциональность | Проверяется в | Что именно утверждается |
|---|---|---|
| Запуск рана по flow (runtime) | `flow-happy-journey`, все `gate-*` | smoke-flow исполняется, ран доходит до гейтов |
| AI-нода: исполнение кодинг-агента | `ai-stub-agent` | ai-нода выполняется заглушкой claude-агента (профиль `e2e`) и ран доходит до `terminal` (`completed`) |
| Гейт `human_input`: опросник в UI | `gate-human-input`, `flow-happy-journey` | заполнение динамической формы → ран уходит на `human_approval` |
| Гейт `human_input`: отправка артефакта (API) | `gate-takeover`, `run-artifacts` | артефакт опросника сохраняется (`expected_gate_version` берётся из текущего гейта), ран продвигается дальше |
| Гейт `human_approval`: Approve | `flow-happy-journey` | run → `completed` |
| Гейт `human_approval`: Human Takeover | `gate-takeover` | start → `human_takeover`; continue (`allow_unchanged_takeover`) → `completed` + аудит `human_takeover_completed` |
| Гейт `human_approval`: Rework | `gate-rework` | rework перезапускает ai-ноду (attempt 2), повторный approve → `completed`; аудит `gate_rework_requested` с инструкцией |
| RBAC: role-scoped gate inbox | `gate-rbac-inbox` | PO видит гейт через API и открывает его из UI; TEAM_MEMBER без разрешённой роли его не видит; admin видит гейт по операторским правам |
| Журнал действий: граница роли AUDITOR | `user-activity-auditor` | аудитор читает весь журнал с адресами, а прочий API отвечает ему 403; администратору без роли аудитора сервер отдаёт только факт записи (`masked: true`, выгрузка с `[masked]`), а отбор по пользователю, проекту, сущности и поиск дают 403 — в интерфейсе у него объяснение, поиска нет, в колонках «Скрыто»; обычному пользователю закрыты список, сводка, выгрузка и настройки событий журнала; в UI у аудитора один пункт меню, чужой маршрут возвращает в журнал; у обычного пользователя пункта журнала нет, прямой адрес — отказ в доступе |
| Артефакты рана (аудит выполнения) | `run-artifacts` | артефакт есть в API, его **контент** читается и отображается на Artifacts |
| Работа с кодом рана | `run-code-editor` | `GET /changes` непуст (workspace_ready), `GET /file` даёт hash, `PUT /file` (на гейте, не terminal/running) меняет content-hash, повторное чтение подтверждает |
| Размер полей instruction | `instruction-resizing` | Реальные страницы Flow и gate с API-фикстурами: ручной resize семи вариантов полей, ввод без сброса высоты, сериализация/повторное открытие, защищённый draft и прокрутка на низком viewport; Monaco загружается из локальных frontend-зависимостей |
| Lifecycle: cancel | `run-lifecycle-cancel` | `POST /runs/{id}/cancel` → `cancelled` + аудит `run_cancelled` |
| Внешний запуск (API key) | `external-api-key-launch` | `POST /api/external/v1/runs/launch` с `Authorization: ApiKey` → ран на разрешённом проекте; чужой → 403 |
| Мульти-репозитории | `multi-repo-checkout`, `project-repositories-patch` | ран клонирует все выбранные репо (разные alias + repo_url + base_head_sha); PATCH проекта меняет `project_type` MONOREPO↔MULTIREPO |
| Каталог: publication pipeline | `catalog-lifecycle`, `skill-create`, `flow-authoring-ui` | UI draft → publish для Subagent/Skill/Flow; новая draft-версия Flow |
| Каталог: серверный поиск | `catalog-search` | LIKE-фильтр по `name/subagent_id/team_code` фильтрует карточки; сброс возвращает все |
| Админка: команды | `admin-team-and-users` | команда создаётся в UI и подтверждается в API |
| Админка: пользователи + роли | `admin-team-and-users` | пользователь с `team_role` создаётся и виден в UI |
| Проекты: создание из URL репозитория | `admin-project-from-key` | проект создаётся в UI и пригоден для запуска (доходит до гейта) |
| Сквозной путь оператора | `flow-happy-journey` | input(UI) → approve(UI) → `completed`, один ран |

**Что НЕ покрывается (осознанные пробелы / блокеры):**

- **AI-нода (реальный агент)** — путь исполнения покрыт заглушкой claude-агента (`ai-stub-agent`, профиль `e2e`), но реальный вызов CLI кодинг-агента, шаг-саммари и динамическая маршрутизация не проверяются.
- **YAML/граф синхронизация в Flow editor** — UI-тест собирает граф и проверяет публикацию/версию, но не охватывает полный набор нод и синхронизацию с Monaco.
- **MCP-вызов кодинг-агентом во время Flow** — E2E проверяет проектную настройку, preflight и прямой вызов `get_ticket`, а AI-нода использует заглушку и не вызывает MCP tool. Для этого нужен отдельный прогон с реальным агентом.
- **Первый production bootstrap администратора** — профиль `e2e` намеренно засевает `admin/admin`; bootstrap проверяется в `InitialAdminBootstrapIntegrationTest` на backend, отдельный браузерный стенд с production bootstrap пока не добавлен.
- **Publication-пайплайн flow (approve/reject/retry)** — `publishFlow` использует привилегированный direct-publish (без approval); стадия одобрения/отклонения/повторной публикации не покрыта отдельными сценариями.
- **Command-нода** — `developer-env-launch` выполняет отдельный command Flow и сверяет созданный файл; ошибки, retry и лимиты command-ноды этим сценарием не покрыты.

`gate-approval.spec.ts` удалён: тот же approve UI → `completed` уже проверяет `flow-happy-journey` в более полном маршруте. Браузерные тесты с управляемыми API-ответами в `assistant-gate-wait` и `instruction-resizing` оставлены для детерминированных ошибок, которые трудно воспроизвести реальным backend; сквозные пути к backend проверяются отдельно.

## CI (регрессионная проверка)

В `.gitverse/workflows/ci.yml` есть job **`e2e`** (после `backend`/`frontend`):

- **push в долгоживущие ветки / pull_request / ночной `schedule`** — запускает все e2e-тесты целиком. Это и есть регрессионный гейт на мерж.
- Поднимает H2-бэкенд + vite preview на раннере, ждёт стенд через `testing/e2e/scripts/wait-for.sh`, запускает Playwright.
- При провале загружает `e2e-playwright-report` + логи стенда (`backend.log`, `preview.log`).

Локально то же самое: `npm test`.

## AntD Select: сложности выбора опции (почему нужен модуль `lib/antd.ts`)

Выбор option в AntD Select в этом приложении нетривиален; всё это инкапсулировано в
`chooseAntSelectOption()` (используется в `AdminUsersPage.choose`, `ProjectsPage.chooseTeam`):

1. **`[role=option]` имеет `width:0`** (rc-virtual-list) — Playwright не кликает его по правилам actionability.
   Кликаем внутренний `.ant-select-item-option-content` (элемент с реальной шириной).
2. **Несколько дропдаунов «открыты» одновременно** (соседний Select ещё не закрылся — доигрывает анимацию
   выхода `ant-slide-up-leave`) → strict-mode violation. Привязываем дропдаун к **нужному** Select-у через
   `input[role=combobox].aria-controls` → `id` списка опций → `.ant-select-dropdown:has([id=…])`.
3. **Виртуализация длинных списков**: option'ы за пределами экрана отсутствуют в DOM. Команды не удаляются
   (нет DELETE-эндпоинта), поэтому список команд растёт от прогона к прогону — `chooseAntSelectOption`
   прокручивает `.rc-virtual-list-holder`, пока нужный option не попадёт в отрисованную область, затем кликает.
4. **В option отрисовывается только локализованный label** — сырого значения (id роли) в DOM нет.
   `chooseAntSelectOption` принимает и то, и другое: сначала точное совпадение по тексту, затем
   нормализованное (`'TEAM_MEMBER'` ≡ `'Team member'` — без регистра/пробелов/подчёркиваний).

## Устойчивость к накоплению данных на стенде

Долгоживущий рабочий стенд накапливает тестовые данные (команды/пользователи/проекты/run'ы/гейты).
Тесты сознательно сделаны **устойчивыми к накоплению**, а не полагаются на очистку (DELETE для
команд нет; удаление users/projects несёт риск нарушения ссылочной целостности (FK) и избыточно —
CI запускается на чистой БД):

- **Select-ы** — выбор с учётом виртуализации (см. выше).
- **Gates-inbox** объединяет гейты по команде и роли и разбивается на страницы по 15 → перед проверкой
  фильтруем поиском по `run_id` (`gates-inbox-search`), тогда нужная строка всегда в выдаче.
- **Каталог** сортирует «сначала новые» (newest-first) → недавно созданные тестовые правила всегда на первой странице.

## Проверка ответа ассистента на гейте

`tests/assistant/assistant-chat.spec.ts` проверяет UI редактора flow и полный ход
gate-ask через реальный API на профиле `e2e`. `AssistantConsole.askGate` наблюдает
POST выбранного гейта и текущего вопроса до клика, проверяет успешный ответ API,
затем новое сообщение в UI. Кратковременный индикатор «печатает» не обязан попасть
в наблюдение теста. Старое сообщение не засчитывается, даже если заглушка вернула
такой же текст. В истории проверяются текущий уникальный вопрос и его ответ.

`tests/assistant/assistant-gate-wait.spec.ts` отдельно проверяет ожидания на
контролируемой браузерной странице: быстрые и отложенные ответы, одинаковые
сообщения, посторонние запросы, ошибки HTTP/формата/транспорта и истории.
Эти проверки не заменяют сквозной сценарий с backend.

```bash
# Из корня репозитория; JAVA_HOME должен указывать на установленную Java 21.
testing/e2e/scripts/run-local.sh -- tests/assistant/assistant-gate-wait.spec.ts --retries=0
testing/e2e/scripts/run-local.sh -- tests/assistant/assistant-chat.spec.ts --repeat-each=10 --retries=0
cd testing/e2e && npm run typecheck
```

Обычный консольный отчёт содержит `[gate-ask:<этап>]`, метод и путь запроса:

| Этап | Значение |
|---|---|
| `prepare` / `click` | Поле или кнопка не готовы, либо отправка не состоялась |
| `request` | Ожидаемый POST текущего вопроса не замечен |
| `response` | Запрос отправлен, HTTP-ответ не получен в пределах бюджета |
| `transport` | Запрос завершился сетевой ошибкой |
| `response-body` | Ошибка HTTP, чтения тела, JSON-конверта или пустой ответ |
| `ui` | API ответил, но новое соответствующее сообщение не появилось |
| `history-request` / `history` | Ошибка чтения истории или отсутствие текущей пары сообщений |

Если HTTP-ответ получен, выводятся статус и диагностический фрагмент тела до
2000 символов; длинный фрагмент помечается `[truncated]`, чувствительные поля JSON
маскируются. Заголовки авторизации и cookies запроса не выводятся. Для UI-сбоя
указывается количество ответов до/после и доступная ошибка в чате. Первичную
причину можно прочитать без скачивания trace или HTML-отчёта.

Помощник ограничивает весь ход одним бюджетом и оставляет запас до общего
тайм-аута теста. Использующие его сценарии импортируют `test` из
`fixtures/assistant-test.ts`: автоматическая fixture учитывает время подготовки
страницы. Общие тайм-ауты и retries ради быстрого ответа заглушки не увеличиваются.

## Проверка прокрутки логов без backend

`ui-tests/node-log-following.spec.ts` открывает настоящий frontend и Monaco в
Chromium, подменяя только API-ответы тестовыми логами. Проверяет консоль запусков,
общий просмотрщик в отладчике, переносы строк, изменение размеров, чтение истории
и возврат к последним строкам. Monaco загружается из установленного
`frontend/node_modules`, доступ к CDN не требуется.

```bash
# Нужны установленные зависимости frontend и testing/e2e и Chromium Playwright.
cd testing/e2e
npx playwright test --config playwright.ui.config.js
```

Отдельная конфигурация поднимает Vite на `127.0.0.1:15173` и не использует
backend, global setup или сохранённую авторизацию основных e2e-тестов.

## Проверка просмотра изменений на гейте

`playwright.ui.config.js` также запускает [сценарий фильтра файлов с комментариями](ui-tests/gate-role-review.spec.ts).
Он проверяет изоляцию комментариев по репозиторию, сохранение черновика ответа при переходе из `Source` в `Diff`
и отсутствие ошибок Monaco при переключении режимов и файлов.

## Параллелизм основного набора

В `playwright.config.js` выставлены `workers: 2` и `fullyParallel: false`:
разные файлы выполняются параллельно, тесты внутри файла — последовательно.
Сценарии создают собственные данные; глобальные catalog settings меняет только
сценарий импорта. При сбое под конкуренцией сначала проверить backend log и
воспроизводимость, затем менять уровень параллелизма.

## Структура

```
testing/e2e/
  package.json / package-lock.json   playwright.config.js   global-setup.ts (вход через браузер → storageState)
  fixtures/api-world.ts              # конструктор World (порядок зависимостей — здесь)
  lib/antd.ts                        # вспомогательные функции для AntD Select (см. сложности выше)
  pages/                             # Page Objects (data-testid)
  tests/                             # независимые функциональные и клиентские сценарии
```

## Запуск

HTTP-адреса локального стенда используют явный IPv4 loopback `127.0.0.1`:
Playwright и global setup по умолчанию обращаются к `http://127.0.0.1:4173`,
Vite проксирует API на `http://127.0.0.1:8080`. Vite dev/preview слушают
`127.0.0.1`; локальный скрипт передаёт тот же хост с выбранными портами.
`E2E_BASE_URL`, `VITE_API_TARGET` и параметры портов сохраняют приоритет.
`file://localhost` в git-фикстурах и соответствующий SCM provider host остаются
обозначением локального файлового репозитория, а не HTTP-адресом стенда.

Backend использует единственный профиль `e2e` и файл
`backend/standalone/src/e2e/resources/application-e2e.yml` поверх общего `backend/app-resources/application.yml`.
Профиль `local` подключать не требуется. На свежей БД создаётся только `admin/admin`
с глобальной ролью `ADMIN`, без командной роли; пользователей сценариев создают сами тесты.
Параметры первоначального администратора `INITIAL_ADMIN_*` не нужны.

Каждый прогон создаёт файловую H2 в уникальном подкаталоге `testing/e2e/.run/inst-N`.
Профиль строит адрес `jdbc:h2:file:${HGSDLC_E2E_DB_PATH};MODE=PostgreSQL` и использует
пользователя `sa` с пустым паролем. При запуске backend в роли `standalone` Liquibase
создаёт общую схему Worker v2 и Default Team в этой H2. После миграции backend
проверяет маркеры и схему Hibernate. Раннер ждёт HTTP 200 от `/actuator/health/readiness`.

Профиль активирует существующие `StubAcpRuntimeAdapter` (AI-ноды и gate-ask),
`StubCodingAgentModelCatalogAdapter` (список моделей) и `E2eStubCodingAgentSeed`
(выбор `claude` и `workspace_root`). Раннер создаёт workspace с новым UUID тома
в файле `.hgsdlc-volume-id` и задаёт этот каталог воркеру и заглушке. `global-setup.ts`
сверяет путь до запуска тестов. При обычном завершении раннер удаляет файл H2 и workspace.
С `--keep-up` стенд и данные остаются доступны для отладки.
В профиле `e2e` URL каталога пустой: тест импорта явно задаёт локальный Git snapshot,
остальные сценарии создают team-компоненты через API. Реальный CLI агента не нужен.
Среде нужны Java 21, Node.js, Git, Bash и общий доступ backend и Playwright к локальным git-фикстурам.
Заглушка не исполняет инструкции по созданию файлов.

На macOS standalone использует встроенный адаптер процессов. На Linux используется
супервизор из `native/process-supervisor/target/release` после `cargo build --release --locked`,
из `/usr/local/bin` или по абсолютному пути `HGSDLC_PROCESS_SUPERVISOR_PATH`.
CI получает бинарник из задачи сборки Linux-супервизора и вызывает тот же раннер.
[Сборка супервизора](../../native/process-supervisor/README.md)

Smoke-сценарии используют собственную фикстуру `testing/e2e/fixtures/flows/smoke.yaml`.
Её command-нода детерминированно создаёт файлы для код-ревью и human-form опросник;
основной путь `command → human_input → human_approval → terminal` не зависит от
AI-агента или примеров flow в документации.

Простой путь — одна команда поднимает изолированный стенд (backend H2 на профиле `e2e`
+ frontend preview с прокси `/api`), ждёт готовность, запускает Playwright и останавливает стенд:

```bash
cd testing/e2e && npm install && npx playwright install --with-deps chromium
export HGSDLC_SECRET_STORE_ENCRYPTION_KEY="$(openssl rand -base64 32)"
./scripts/run-local.sh                       # все e2e-тесты (be :18080, fe :14173)
./scripts/run-local.sh -- tests/gate-rework  # один сценарий
./scripts/run-local.sh -- --workers=1       # последовательный прогон
./scripts/run-local.sh --skip-build          # переиспользовать готовый frontend/dist
./scripts/run-local.sh --help                # порты, --keep-up, параллельные --instance
```

Проверка обновления Run Console в обоих режимах использует `HGSDLC_E2E_RUN_EVENTS`.
Глобальная настройка тестов устанавливает существующий Runtime flag перед запуском сценариев.

```bash
HGSDLC_E2E_RUN_EVENTS=true ./scripts/run-local.sh -- tests/run-console-sse.spec.ts
HGSDLC_E2E_RUN_EVENTS=false ./scripts/run-local.sh -- tests/run-console-sse.spec.ts
```

Проверка публичного мульти-репозитория вынесена в отдельный необязательный набор:

```bash
testing/e2e/scripts/run-local.sh -- --config playwright.live.config.js
```

`live-tests/github-multirepo.spec.ts` только читает `multi-back` и `multi-front` с GitHub по закреплённым SHA, создаёт локальные зеркала для backend checkout и сверяет оба SHA и файлы в одном Run. Он не выполняет push и не входит в обязательный CI: доступность GitHub не должна влиять на основную регрессию. Backend checkout по прямому HTTPS URL требует SCM credential даже для публичного репозитория; поэтому этот сценарий передаёт backend локальные `file://` зеркала после read-only GitHub fetch.

Playwright оставляет HTML-отчёт (`reporter: html`, `open: never`) как удобный индекс тестов, шагов и ошибок для локального разбора и CI artifact. Исходники тестов остаются TypeScript; HTML не является тестовой логикой. Скриншоты, видео и trace в основном наборе отключены согласно правилам репозитория. После прогона `run-local.sh` печатает путь к отчёту и команду `npx playwright show-report`.

Скрипт отказывает, если нужный порт занят. `--skip-backend` требует явного
`E2E_ALLOW_EXTERNAL_BACKEND=1` и не подходит для обычного регрессионного прогона:
он может направить тесты на чужой backend. Для диагностики падения смотрите вывод
Playwright и `testing/e2e/.run/inst-N/backend.log`, где также сохраняется вывод Liquibase.

Новые клиентские сценарии:

| Тест | Путь |
|---|---|
| `developer-team-journey` | Новые команды и DEV-учётки → локальный SCM/проект → team Skill/Subagent/Flow → MCP preflight → Run под DEV → rework → approve; чужая команда не видит проект/Run. |
| `developer-integrations-journey` | DEV настраивает проектный Jenkins adapter, проверяет связь с эмулятором, подключает MCP и вызывает `get_ticket` по HTTP. |
| `catalog-local-snapshot` | Явно задаёт локальный Git-каталог с Flow/Skill/Subagent и проверяет повторный импорт без дублей. |
| `developer-env-launch` | DEV вводит обязательную `env`-переменную в форме Run Launch; проверяются сохранённые параметры и результат command-ноды. |

Все эти сценарии работают без внешнего GitHub/GitVerse и не выполняют push в них.

### Ручной запуск для демо-фикстур

Из корня репозитория подготовьте отдельный стенд. На Linux укажите абсолютный путь
`HGSDLC_PROCESS_SUPERVISOR_PATH`, если бинарник находится вне `/usr/local/bin`.
Пример запускает backend на порту 8080. Задайте `SERVER_PORT`, чтобы выбрать другой порт.

```bash
(
  set -e
  e2e_stand="$(mktemp -d)"
  trap 'rm -rf -- "$e2e_stand"' EXIT
  export HGSDLC_E2E_DB_PATH="$e2e_stand/database"
  export HGSDLC_E2E_WORKSPACE_ROOT="$e2e_stand/workspace"
  export HGSDLC_WORKER_WORKSPACE_ROOT="$HGSDLC_E2E_WORKSPACE_ROOT"
  export HGSDLC_WORKER_WORKSPACE_VOLUME_ID="$(node -p "require('node:crypto').randomUUID()")"
  export HGSDLC_SECRET_STORE_ENCRYPTION_KEY="$(openssl rand -base64 32)"
  export SERVER_PORT="${SERVER_PORT:-8080}"
  export HGSDLC_WORKER_ENDPOINT="http://127.0.0.1:$SERVER_PORT"
  export HGSDLC_EXTERNAL_GATE_CALLBACK_BASE_URL="$HGSDLC_WORKER_ENDPOINT"
  export HGSDLC_APPLICATION_ROLE=standalone SPRING_PROFILES_ACTIVE=e2e
  export SPRING_DATASOURCE_URL="jdbc:h2:file:$HGSDLC_E2E_DB_PATH;MODE=PostgreSQL"
  export SPRING_DATASOURCE_HIKARI_JDBC_URL="$SPRING_DATASOURCE_URL"
  export SPRING_LIQUIBASE_ENABLED=true SPRING_LIQUIBASE_DROP_FIRST=false
  unset SPRING_APPLICATION_JSON JAVA_TOOL_OPTIONS JDK_JAVA_OPTIONS _JAVA_OPTIONS
  unset SPRING_LIQUIBASE_URL SPRING_LIQUIBASE_USER SPRING_LIQUIBASE_PASSWORD \
    SPRING_LIQUIBASE_DRIVER_CLASS_NAME SPRING_LIQUIBASE_CHANGE_LOG SPRING_LIQUIBASE_CONTEXTS
  mkdir "$HGSDLC_E2E_WORKSPACE_ROOT"
  printf '%s\n' "$HGSDLC_WORKER_WORKSPACE_VOLUME_ID" > "$HGSDLC_E2E_WORKSPACE_ROOT/.hgsdlc-volume-id"
  cd backend
  ./gradlew :standalone:bootRunE2e
)
```

`bootRunE2e` запускает явный `E2eApplication` из отдельного source set `backend/standalone/src/e2e`. Он импортирует Standalone production root, тестовые ACP-адаптеры и seeders. Конфигурация E2E и её зависимости подключены отдельно от production JAR.

`global-setup.ts` выполняет вход через реальную страницу `/#/login` в браузере (chromium) и сохраняет
`storageState.json`. Переменные: `E2E_BASE_URL`, `E2E_USER/PASSWORD`, `E2E_STORAGE_STATE`.

## Что НЕ делаем (намеренно)

- Не записываем сущности напрямую в БД (данные — только через реальный API).
- Не связываем сценарии общей цепочкой выполнения (порядок зависимостей — в композиции `World`).
- Не тестируем Monaco-редактор RuleEditor/SkillEditor через Playwright (большой объём функциональности,
  высокий риск нестабильности); publication-pipeline покрыт end-to-end сценарием `catalog-lifecycle`
  (через API: draft → published → каталог).
