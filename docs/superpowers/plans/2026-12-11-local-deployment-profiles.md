# План локальных профилей запуска worker execution v2

## Краткое резюме

Подготовить три варианта запуска. Поставка `standalone` для хоста состоит из одного Boot JAR со встроенной SPA. При разработке на хосте работают `:bootRun`, Vite и CLI агента. В штатных Docker Compose и Kubernetes работают один экземпляр PostgreSQL, один frontend, две реплики API и два worker. Qwen Code входит в стандартный образ worker. Выбранные версии Codex, Claude Code, GigaCode и OpenCode добавляются отдельной сборкой worker. [Сборка и приёмка базовых вариантов](../../archive/plans/2026-12-10-backend-api-worker-modules.md#варианты-поставки)

## Что есть в ветке

| Режим | Текущая опора | Что требуется для запуска v2 |
|---|---|---|
| Хост | `bootRun`, Vite, `standalone.dev.env.example`, опциональный PostgreSQL из `compose.dev.yaml` | Подключить PostgreSQL, стабильный workspace и рабочий CLI агента. Корневой JAR и `:bootRun` поднимают v2 в роли `standalone`. [Локальная установка](../../user-guide/getting-started/local-installation.md) |
| Docker Compose | Готовые Dockerfile targets `api-runtime` и `worker-runtime`, Nginx и PostgreSQL dev-сервис | Добавить один split Compose-файл с инициализацией БД, workspace, настройками worker и штатной остановкой. [Dockerfile backend](../../../deploy/backend.Dockerfile) · [Nginx](../../../deploy/nginx.conf) |
| Kubernetes | Split-манифесты с одной репликой каждой роли, внутренний Service `backend`, StatefulSet worker и общий workspace PVC | Задать в штатном `deploy/k8s` две реплики каждой backend-роли и согласовать это с отдельным bootstrap. Топология с общим томом на одном узле уже проверялась в D5. [Манифесты](../../../deploy/k8s/kustomization.yaml) · [D5](2026-12-08-worker-execution-v2.md#d5-две-api-реплики-и-два-worker-с-общим-pvc) |

## Архитектурные решения

- API и worker собираются в отдельные JAR и образы одной ревизии. Compose и Kubernetes используют одну проверенную пару образов. Роль `standalone` связывает обе части в одной JVM.
- У каждого стенда отдельная PostgreSQL, постоянный workspace и ключ шифрования хранилища секретов. Обычный старт применяет runtime Liquibase. В новом контейнерном стенде один API подготавливает схему и первого администратора, затем поднимается штатный набор 2×2. [Подготовка схемы](../../../deploy/k8s/README.md#переход-на-схему-v2)
- Qwen хранит сессии в уже принятом каталоге `QWEN_RUNTIME_DIR`, вне каталогов отдельных Run. Для других агентов выделить служебные подкаталоги по стабильному `worker_id` и агенту. На хосте это каталог на диске, в Compose именованный том, в Kubernetes существующий workspace PVC. API и frontend работают без этого маунта. Настройки провайдера и исходные ключи поступают в worker отдельно. Данные CLI могут сами содержать credentials, в частности у OpenCode. [Пути и авторизация агентов](../../user-guide/getting-started/coding-agents.md#файлы-сессий-агента)
- Для повторной загрузки нативной сессии сохранять её ID, абсолютный cwd и каталог состояния на томе того же worker. Очистка конкретного Run не должна обходить служебный каталог сессий. Возможность `session/load` проверяется отдельно от сохранности файлов. Сейчас Assistant может создать новую ACP-сессию и передать ей историю чата из приложения. [Загрузка сессии Run](../../../backend/src/main/java/ru/hgd/sdlc/adapters/plugin/agent/acp/AcpRuntimeAdapter.java#L147-L153) · [Создание сессии Assistant](../../../backend/src/main/java/ru/hgd/sdlc/adapters/plugin/assistant/AssistantAcpSessionStore.java#L407-L413)

## Шаги реализации

### 1. Локальный standalone v2

- В `deploy/standalone.dev.env.example` указать абсолютный workspace root и UUID его тома. Для `standalone` `application.yml` задаёт ID `worker_solo`, локальный endpoint и профиль исполнения `default`. Для существующего воркера сохранить заданный `HGSDLC_WORKER_ID`. Обычный запуск применяет и проверяет схему v2. [Переход на v2 по умолчанию](../../archive/plans/2026-12-11-worker-execution-v2-default.md)
- Документировать или автоматизировать подготовку пустого локального workspace с `.hgsdlc-volume-id`. При повторном запуске читать и сверять ранее созданный UUID. БД пользователь подключает по `DB_URL`. `deploy/compose.dev.yaml` остаётся командой запуска только БД. Для локального Docker-порта PostgreSQL использовать loopback.
- Из `backend/` собрать поставку командой `./gradlew :bootJar` и проверить хостовый запуск этого JAR со SPA. Для разработки использовать `./gradlew :bootRun` и Vite. На macOS `standalone` использует существующий нативный адаптер групп процессов. Для Linux собрать supervisor из `native/process-supervisor` и указать его путь. Описать локальный `QWEN_RUNTIME_DIR` до создания первой сессии. [Выбор адаптера](../../../backend/src/main/java/ru/hgd/sdlc/bootstrap/WorkerProcessConfiguration.java#L108-L123)
- Проверка. Существующая PostgreSQL и PostgreSQL из Docker проверяются на разных тестовых БД. После перезапуска `standalone` остаётся тот же worker ID и workspace. Frontend запускает тестовый AI-Run через Qwen.

### 2. Сборка worker и пути сессий

- Для стандартного `worker-runtime` использовать Qwen Code 0.20.1, указанный в основном плане и действующей инструкции Kubernetes. Использовать эту версию для основной хостовой проверки. Проверить профиль провайдера, чтение настроек и `session/load` перед выпуском. [Dockerfile](../../../deploy/backend.Dockerfile#L50-L68) · [Сборка Kubernetes](../../../deploy/k8s/README.md#образы) · [Совместимость ACP](../../spec/execution/acp_runtime.md#ai-completion-acp-v1)
- В `deploy/backend.Dockerfile` и `deploy/backend-entrypoint.sh` предусмотреть сборку `worker-runtime` для выбранного агента. Текущий entrypoint при любом выбранном runtime требует `qwen` и `settings.json`. Для дополнительных сборок проверять наличие выбранного CLI и его конфигурации, сохранив текущие требования стандартного Qwen-образа. GigaCode включать из явно выбранного дистрибутива. Пакеты и CLI устанавливать на этапе сборки. Указать в настройках runtime команду уже установленного адаптера.
- В `AcpProcessLauncher` при заданном постоянном каталоге направлять состояние в пути выбранного агента до запуска процесса. Qwen использует `QWEN_RUNTIME_DIR`, Claude Code использует `CLAUDE_CONFIG_DIR`, OpenCode использует `XDG_DATA_HOME`. Для поставки GigaCode сначала установить нативный путь пробой с чистым профилем. Для Codex сохранить изоляцию по Run или Assistant-контексту и назначать `CODEX_HOME` на постоянном томе. Учитывать существующий `.codex-home` при загрузке старых сессий. [Настройка окружения ACP](../../../backend/src/main/java/ru/hgd/sdlc/adapters/plugin/agent/acp/AcpProcessLauncher.java#L110-L162)
- В Kubernetes сохранить прежний `.qwen-runtime/<pod-name>` на рабочем томе. Для новых установок Compose и `standalone` задать служебные каталоги вне workspace отдельных Run. Стабильное имя owner используется при каждом старте. В каталоге OpenCode хранить SQLite целиком, каталог Codex изолировать по контексту запуска.
- Проверка. Расширить существующий `AcpProcessLauncherTest` на пути и обратную совместимость. Для каждого агента проверить `initialize`, preflight модели, фактическое создание истории на томе и загрузку прежнего ACP ID на поддерживаемом пути. Проверить, что очистка Run и замена соседнего worker не удаляют и не изменяют эту историю. Claude Code, GigaCode и OpenCode требуют реального прогона выбранных поставок. [Журнал проверок ACP](../../../openspec/changes/fix-acp-subagent-completion/verification.md)

### 3. Раздельный запуск в Docker Compose

- Использовать `deploy/compose.split.yaml` из основного плана с `postgres`, frontend, двумя репликами сервиса `backend` и двумя worker. У `worker-1` и `worker-2` свои устойчивые ID и адреса `http://worker-1:8080` и `http://worker-2:8080`. Для дополнительной проверки масштабирования `worker-3` подключается через отдельный Compose profile с тем же контрактом. Общие определения worker переиспользовать через YAML anchor. [Топология и сборка Compose](../../archive/plans/2026-12-10-backend-api-worker-modules.md#конфигурация-compose-и-kubernetes)
- После healthcheck PostgreSQL на чистой БД запустить первый API через bootstrap. После первого входа запустить штатные роли. Подготовить workspace один раз до допуска воркеров. Frontend публикует HTTP на loopback. У PostgreSQL и workspace отдельные именованные тома, каталоги сессий доступны на запись воркерам. Сверить время штатного drain с таймаутом Java runtime и временем завершения Linux supervisor.
- При внезапном выходе worker сохранять действующую проверку предыдущих писателей. Для автоматического допуска после такой аварии потребуется доверенный источник сведений от Docker Engine. Базовая приёмка Compose использует штатный drain и повторный запуск с тем же томом. Доказательство выхода проверяется отдельно. [Проверка допуска](../../../backend/src/main/java/ru/hgd/sdlc/bootstrap/WorkerRuntimeLifecycle.java#L77-L107) · [Доказательства Kubernetes](../../../deploy/worker-recovery/README.md)
- Проверка. После bootstrap с пустыми локальными томами штатный `docker compose up` приводит к работающему frontend, двум API и двум `READY` worker. Добавление третьего создаёт ещё одну строку в реестре и оставляет старые назначения на их владельцах. После штатной замены worker его ID, workspace и файлы сессий сохраняются. Повторный `up` на той же БД сохраняет уже созданные Run. [Порядок старта Compose](https://docs.docker.com/compose/how-tos/startup-order/)

### 4. Локальный Kubernetes 2×2

- Проверить штатный `deploy/k8s` в отдельном локальном namespace с `replicas: 2` для `hgsdlc-api` и `hgsdlc-worker`. Использовать frontend, PostgreSQL, Service `backend`, стабильные DNS worker и текущую конфигурацию PVC. В bootstrap начать с одного API и нуля worker. После первого входа применить полный набор. [Текущий bootstrap](../../../deploy/k8s-bootstrap/kustomization.yaml) · [Адрес экземпляра worker](../../../deploy/k8s-split/roles/worker.yaml#L119-L137)
- Сохранить размещение двух worker на одном узле Docker Desktop для общего RWO PVC. Проверить права на служебный каталог сессий UID 10001, независимость директорий владельцев и сохранность после замены Pod. Образ альтернативного агента и Secret подключаются к worker из overlay.
- Проверка. `kubectl kustomize` показывает два API, два worker, frontend и PostgreSQL. Проверить readiness и два отдельных зарегистрированных owner, открыть frontend через port-forward, запустить AI-Run и проверить маршрутизацию и файлы сессий после штатной замены одного worker. Оба API продолжают работать через Service `backend`. [Приёмка D5](2026-12-08-worker-execution-v2.md#d5-две-api-реплики-и-два-worker-с-общим-pvc)

## Зависимости и риски

Хостовый профиль и подготовку образа worker можно делать параллельно. Compose и Kubernetes могут разрабатываться независимо на разных БД и томах после согласования конфигурации worker, подготовки схемы и путей сессий. Первую приёмку каждого режима провести с Qwen, затем отдельно проверить остальные сборки.

| Риск | Что проверяем |
|---|---|
| Смена worker ID, UUID тома или абсолютного cwd делает старую сессию недоступной | При restart и recreate сравнить стабильные ID, прежний путь тома и ACP `sessionId`. |
| У проверенного OpenCode 1.18.3 есть `session/load`, а требуемый capability для AI-нод отсутствует. Возможности GigaCode зависят от дистрибутива | Зафиксировать версию, результат `initialize` и пробу платформенного ACP completion. [Контракт ACP](../../spec/execution/acp_runtime.md#ai-completion-acp-v1) |
| Каталог состояния оказывается внутри удаляемого Run или два worker получают один и тот же путь к сессиям | Проверить реальные пути из ACP-процесса и регрессию очистки. У Codex проверить возобновление со старым `.codex-home`. |

## Критерии готовности

- [ ] Каждый из трёх профилей запускается по своей инструкции с Qwen и открывает frontend.
- [ ] В штатных Compose и Kubernetes два API и два worker. Профиль масштабирования Compose добавляет третий worker.
- [ ] Для Codex, Claude Code, GigaCode и OpenCode инструкция позволяет подготовить поставку и авторизацию. Матрица отмечает реально проверенные сочетания CLI, адаптера и модели.
- [ ] Сессии физически записываются на постоянный том. После штатной замены владельца прежний ID загружается в сценарии, поддерживающем `session/load`.
- [ ] Существующие стандартный запуск и авторизация Qwen проходят регрессию. Изменения launcher и схемы запуска проверены профильными backend-тестами.
