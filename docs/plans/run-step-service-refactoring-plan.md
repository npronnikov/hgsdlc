# План рефакторинга RunStepService

## 1) Класс, который разбиваем
- `RunStepService` (`~2580` строк)

## 2) Классы, куда выносим функциональность
- `RunStepOrchestrator` (оставляем в `RunStepService` как фасад): только цикл тика, выбор текущего узла, делегирование в специализированные сервисы.
- `AiNodeExecutionService`: запуск AI-узла, выбор/резюмирование AI-сессии, обработка step-summary AI.
- `CommandNodeExecutionService`: запуск command-узла и обработка результата.
- `NodeRetryPolicyService`: retry-политика для AI (`retry_policy`, подсчет последовательных ошибок).
- `GatePayloadService`: формирование payload для human-gate, git summary в payload.
- `HumanInputArtifactService`: editable artifacts для human_input, копирование/подготовка output-файлов.
- `ExecutionContextMaterializer`: сбор execution_context (`artifact_ref`, `user_request`, by_ref/by_value).
- `ArtifactValidationService`: materialize/validate produced artifacts и expected mutations.
- `RunCheckpointService`: checkpoint перед запуском узла (`git add/commit/rev-parse`, аудит).
- `StepSummaryService`: извлечение и JSON-schema валидация `step-summary.json`.
- `GitChangeReportService`: чтение git-изменений и numstat для review payload.
- `RunWorkspacePathResolver`: все path/gob/policy методы для run/project/node scope.

## 3) Почему выносим (SRP)
- Сейчас один класс одновременно оркестрирует runtime, работает с git, файловой системой, валидацией артефактов, step-summary и gate payload.
- Это нарушает SRP: изменение в любом из этих доменов требует правки одного и того же класса, повышает риск регрессий.
- После разделения каждый сервис отвечает за одну ось изменений: маршрутизация шага, AI/command исполнение, валидация артефактов, git/checkpoint, path-policy.

## Таблица переноса методов
| Название метода | Назначение метода | В какой класс уезжает | Почему переносим | Требуется ли переписать/доработать метод | Риски |
|---|---|---|---|---|---|
| `processRunStep` | Цикл runtime tick | `RunStepService` (фасад) | Это orchestration use-case, не инфраструктурная деталь | Да, заменить прямые вызовы на делегирование | Неправильный порядок делегирования сломает переходы |
| `executeCurrentNode` | Запуск одного текущего node | `RunStepService` (фасад) | Корневая orchestration-ответственность | Да, вытащить ветки по nodeKind в сервисы | Потеря текущего поведения on_failure |
| `processCurrentNode` | Внешняя точка для router | `RunStepService` (фасад) | Контракт фасада | Нет, только прокси к `executeCurrentNode` | Минимальный |
| `scheduleAutoRetryIfEligible` | Планирование автоповтора | `NodeRetryPolicyService` | Это отдельная retry-политика | Да, выделить audit payload builder | Изменение semantics retry_no/used_retries |
| `countConsecutiveRetryableFailures` | Подсчет ретраебл-ошибок | `NodeRetryPolicyService` | Локальная бизнес-логика retry | Нет, extract без изменения | Ошибка в сортировке попыток |
| `resolveAiRetryPolicy` | Чтение retry_policy из node | `NodeRetryPolicyService` | Логика парсинга policy | Нет, extract | Смена default-поведения при пустом policy |
| `executeAiNode` | Полный pipeline AI узла | `AiNodeExecutionService` | Сложный отдельный домен | Да, разбить на sub-steps внутри сервиса | Высокий: можно сломать аудит/маршрутизацию |
| `renderAiNodeInstructionTemplate` | Рендер instruction-шаблона | `AiNodeExecutionService` | Часть AI pipeline | Нет, extract | Ошибки шаблонизации изменят prompt |
| `resolveReworkContext` | Источник rework-инструкции/политики | `AiNodeExecutionService` | Бизнес-правило rework для AI | Да, отделить чтение flow и step-summary | Неверный выбор session policy |
| `selectAgentSession` | Выбор session id и режима | `AiNodeExecutionService` | Только AI session lifecycle | Нет, extract | Ошибка в resume/new приведет к потере контекста |
| `loadWorkflowProgress` | История AI шагов для prompt | `AiNodeExecutionService` | Это AI prompt context | Нет, extract | Неправильный порядок шагов |
| `executeCommandNode` | Полный pipeline command узла | `CommandNodeExecutionService` | Отдельный исполняющий домен | Да, разрезать на run/validate/transition | Слом exit-code semantics |
| `resolveCommandArgs` | Построение команды | `CommandNodeExecutionService` | Локальный helper command pipeline | Нет, extract | Ошибка shell args |
| `executeCommand` | Запуск команды + обработка exit code | `CommandNodeExecutionService` | Часть command домена | Нет, extract | Ошибка в successExitCodes |
| `runProcess` | Унифицированный запуск процесса | `NodeProcessRunner` (shared execution) | Общая инфраструктура для AI и command | Да, сделать общий сервис | Отличия timeout/stdio логов |
| `buildGatePayload` | Сбор payload для gate | `GatePayloadService` | Отдельная ответственность: подготовка UI payload | Да, оставить только DTO/serializer | Потеря полей payload в UI |
| `appendGitSummaryPayload` | Добавление git-summary в payload | `GatePayloadService` + `GitChangeReportService` | Блок смешивает payload и git I/O | Да, разделить запрос и маппинг | Неверные line counters |
| `resolveReworkDiscardAvailability` | Правила keep/discard для rework | `GatePayloadService` | Бизнес-правило gate decision UI | Нет, extract | Потеря совместимости с фронтом |
| `resolveGateContextArtifacts` | Контекстные artifact_ref для gate | `GatePayloadService` | Отдельная read-модель для review | Нет, extract | Доступ к большим файлам |
| `resolveHumanInputOutputArtifacts` | Список editable output artifacts | `GatePayloadService` | UI-модель human_input | Нет, extract | Несовпадение artifact_key/path |
| `createHumanInputOutputFiles` | Копирование editable artifacts в output | `HumanInputArtifactService` | Мутация файловой системы human_input | Да, выделить recordArtifactVersion в dependency | Потеря исходного контента |
| `resolveHumanInputEditableArtifacts` | Поиск modifiable artifact_ref | `HumanInputArtifactService` | Логика доступности human_input артефактов | Нет, extract | Неправильная фильтрация required/modifiable |
| `isProducedArtifactDeclared` | Проверка produced_artifacts | `HumanInputArtifactService` + `ArtifactValidationService` | Дублируется с GateDecisionService | Да, вынести в shared validator | Несогласованность между сервисами |
| `resolveExecutionContext` | Материализация execution_context | `ExecutionContextMaterializer` | Отдельная ответственность контекстного ввода | Да, отделить by_ref/by_value policy | Переполнение контекста по размеру |
| `materializeDeclaredArtifacts` | Создание declared artifacts | `ArtifactValidationService` | Не orchestration, а artifact handling | Нет, extract | Неожиданная перезапись файлов |
| `renderArtifactContent` | Текст артефакта по шаблону | `ArtifactValidationService` | Локальный рендеринг produced artifact | Нет, extract | Изменение формата generated markdown |
| `validateNodeOutputs` | Валидация produced/mutations | `ArtifactValidationService` | Консистентная валидация outputs | Да, разбить на sub-validator'ы | Высокий: false positive validation failure |
| `snapshotMutations` | Снимок checksum mutations | `ArtifactValidationService` | Технический helper валидатора | Нет, extract | Низкий |
| `snapshotGlobProducedArtifacts` | Снимок glob-produced до запуска | `ArtifactValidationService` | Технический helper валидатора | Нет, extract | Ошибка glob snapshot |
| `validateGlobArtifact` | Проверка glob output и versioning | `ArtifactValidationService` | Часть валидации outputs | Нет, extract | Лимиты glob и перегруз FS |
| `createCheckpointBeforeExecution` | Полный checkpoint pipeline | `RunCheckpointService` | Отдельный git/checkpoint домен | Да, изолировать шаги и audit | Высокий: потеря rollback гарантии |
| `configureCheckpointGitIdentity` | Настройка git user/email | `RunCheckpointService` | Деталь checkpoint workflow | Нет, extract | Неверные git identity settings |
| `runGitCommand` | Запуск git-команды checkpoint | `RunCheckpointService` | Инфраструктурный helper checkpoint | Нет, extract | Несогласованность stdout/stderr логов |
| `ensureGitCommandSuccess` | Проверка результата git шага | `RunCheckpointService` | Часть контроля checkpoint транзакции | Нет, extract | Изменение текста ошибок |
| `parseCheckpointSha` | Парсинг SHA после `rev-parse` | `RunCheckpointService` | Узкоспециализированная логика | Нет, extract | Неподдержка коротких sha |
| `extractStepSummary` | Единая точка чтения step-summary | `StepSummaryService` | Отдельный домен контрактов step-summary | Нет, extract | Приоритет file/stdout изменится |
| `extractStepSummaryFromFile` | Чтение summary из файла | `StepSummaryService` | Техническая деталь summary extraction | Нет, extract | IO ошибки превратятся в hard-fail |
| `extractStepSummaryFromStdout` | Парсинг summary из stdout marker | `StepSummaryService` | Отдельная стратегия extraction | Нет, extract | Ломкий parser markdown block |
| `parseStepSummary` | Валидация JSON object | `StepSummaryService` | Логика parsing/normalization | Нет, extract | Различие null vs error |
| `validateStepSummaryOrThrow` | JSON Schema валидация | `StepSummaryService` | Контрактный валидатор summary | Нет, extract | Неверная схема для nodeKind |
| `resolveStepSummarySchemaPath` | Сопоставление nodeKind -> schema | `StepSummaryService` | Локальный маппер домена summary | Нет, extract | Потеря схемы для gate узлов |
| `extractStepSummaryRoute` | Извлечение route | `StepSummaryService` | Используется AI/command/rework | Нет, extract | Неправильный fallback route |
| `extractFirstAction` | Извлечение actions[0] | `StepSummaryService` | Вспомогательный summary-helper | Нет, extract | Низкий |
| `listGitChanges` | Формирование списка git changes | `GitChangeReportService` | Отдельная read-модель git diff | Нет, extract | Разница в статусах/подсчетах |
| `readUntrackedNumstat` | numstat для untracked | `GitChangeReportService` | Часть git analytics | Нет, extract | Особенности exit code 1 |
| `expandGitPaths` | Разворот директорий в файлы | `GitChangeReportService` | Техническая логика git summary | Нет, extract | Рост latency на больших деревьях |
| `runGitQuery` | Выполнение git query для review | `GitChangeReportService` | Инфраструктурный helper | Нет, extract | Таймауты/пути логов |
| `parseGitStatusPaths` | Парсинг porcelain status | `GitChangeReportService` | Парсер формата git | Нет, extract | Edge cases rename |
| `parseGitNumstat` | Парсинг numstat | `GitChangeReportService` | Парсер формата git | Нет, extract | Binary-файлы (`-`) |
| `inferGitStatus` | Вывод статуса файла | `GitChangeReportService` | Доменная нормализация статусов | Нет, extract | Ошибка классификации статуса |
| `resolveRunWorkspaceRoot`, `resolveProjectRoot`, `resolveNodeExecutionRoot`, `resolvePath`, `resolveArtifactRefPath`, `resolveProducedArtifactPath`, `resolveArtifactRefGlobMatch`, `resolveGlobBase`, `relativizePath`, `isGlobPattern` | Path-policy и scope-резолвинг | `RunWorkspacePathResolver` | Единая ответственность path policy | Да, перевести все вызовы на resolver | Высокий: path traversal/не тот scope |
| `fileChecksumOrNull`, `fileSize`, `writeFile`, `createDirectories` | File I/O helpers | `WorkspaceFileService` (application shared) | Повторяется в нескольких god-class | Да, общий сервис для IO контрактов | Изменение exception-модели |
| `mapOf`, `normalize`, `trimToNull`, `truncate` | Утилиты | `ExecutionTextUtils` / `PayloadUtils` | Устранение дублирования | Нет, extract | Минимальный |

## Критерии безопасного рефакторинга
- Все извлеченные сервисы покрыты unit-тестами на текущие edge-cases: `retry_policy`, `step-summary`, `glob`, `rework`.
- Поведение публичных методов `RunStepService` (`processRunStep`, `processCurrentNode`, `executeAiNode`, `executeCommandNode`) остается обратнос совместимым по контракту и ошибкам.
- Полный регресс: `cd backend && ./gradlew test`.
- Смоук-цепочка: `createRun -> startRun -> ai/command -> gate -> publish` проходит без изменения API ответов.
- Инварианты аудит-логов сохранены: sequence, event type, payload keys (`transition`, `node_id`, `error_code`, `stdout_path`, `stderr_path`).
- Path-policy тесты обязательны: запрет абсолютных путей, запрет выхода из корня, корректный scope `project/run`.
- Checkpoint-rollback инвариант: при включенном `checkpoint_before_run` фиксируется SHA и доступен для rework discard.
- Node cancellation semantics не меняется: при cancel run не появляется новых `RUNNING` execution.
- Границы транзакций остаются прежними (`RuntimeStepTxService` вызывается из вне-транзакционного orchestration).
- По итогу: `RunStepService` не больше `300-450` строк и не больше `6-8` прямых зависимостей.
