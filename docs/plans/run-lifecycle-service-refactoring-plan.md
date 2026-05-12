# План рефакторинга RunLifecycleService

## 1) Класс, который разбиваем
- `RunLifecycleService` (`~1082` строк)

## 2) Классы, куда выносим функциональность
- `RunLifecycleService` (фасад): публичные операции жизненного цикла run.
- `RunCreationService`: создание run и первичная валидация команд запуска.
- `RunRetryService`: retry/give-up правила для failed run.
- `RunRecoveryService`: восстановление активных run после рестарта.
- `RunWorkspacePreparationService`: подготовка workspace, materialize runtime artifacts.
- `RunGitWorkspaceService`: clone/checkout/work branch/metadata ignore.
- `RunPublishPolicyService`: publish mode, pr strategy, work branch правила.
- `RunPathResolver`: run/project scope пути.
- `RunJsonCodec`: `toJson`, parse flow/context manifest.

## 3) Почему выносим (SRP)
- Класс смешивает lifecycle use-cases, git bootstrap, файловую подготовку workspace, recovery scheduler и валидацию команд.
- Это несколько независимых ответственностей с разными рисками.
- Выделение сервисов делает код модульным: изменение git-подготовки не затрагивает retry/recovery бизнес-логику.

## Таблица переноса методов
| Название метода | Назначение метода | В какой класс уезжает | Почему переносим | Требуется ли переписать/доработать метод | Риски |
|---|---|---|---|---|---|
| `createRun` | Создание run и стартовых статусов | `RunCreationService` | Это отдельный use-case запуска | Да, вынести policy/resolver зависимости | Ошибка в initial publish statuses |
| `startRun` | Перевод CREATED->RUNNING и старт тика | `RunLifecycleService` (фасад) | Корневой lifecycle orchestration | Да, делегировать workspace/recovery части | Потеря idempotency |
| `resumeRun` | Возобновление run или publish | `RunLifecycleService` (фасад) | Фасадный lifecycle use-case | Нет | Неправильное ветвление по статусам |
| `cancelRun` | Отмена run | `RunLifecycleService` (фасад) | Делегирует в tx слой, не перегружен логикой | Нет | Минимальный |
| `retryRun` | Retry для FAILED run | `RunRetryService` | Отдельный бизнес-сценарий | Нет, extract | Изменение критериев retry |
| `giveUpRun` | Переход через `on_failure` после validation fail | `RunRetryService` | Отдельная policy логика | Нет, extract | Неверная валидация target node |
| `recoverActiveRuns` | Recovery активных run после рестарта | `RunRecoveryService` | Технический сценарий восстановления | Нет, extract | Двойной dispatch publish/tick |
| `runTickSafely` | Безопасный запуск `processRunStep` | `RunRecoveryService` | Локальный helper recovery/start | Нет | Маскирование исключений |
| `ensureWorkspacePrepared` | Подготовка workspace и audit | `RunWorkspacePreparationService` | Отдельная ответственность окружения | Да, разрезать на шаги | Высокий: слом checkout path |
| `materializeAgentSettingsJson` | Запись `.qwen/.claude/.gigacode/settings.json` | `RunWorkspacePreparationService` | Часть workspace bootstrap | Нет, extract | Неверный путь agent config |
| `runGitCheckout` | Clone репозитория в workspace | `RunGitWorkspaceService` | Git bootstrap отдельный домен | Да, унифицировать ошибки | Высокий: CHECKOUT_FAILED regressions |
| `prepareWorkBranch` | Проверка/пересоздание work branch | `RunGitWorkspaceService` | Git branch lifecycle | Нет, extract | Потеря логики branch delete/create |
| `runGitOrThrow` | Обертка git cmd + error mapping | `RunGitWorkspaceService` | Инфраструктурный helper | Нет | Изменение payload audit |
| `readGitHead` | Чтение HEAD для аудита | `RunGitWorkspaceService` | Git helper | Нет | Низкий |
| `executeGitCommand` | Унифицированный запуск git процесса | `RunGitWorkspaceService` | Инфраструктурная ответственность | Нет | Таймауты/логи stdout stderr |
| `validateCreateRunCommand` | Валидация command DTO | `RunCreationValidator` | Отдельный validation слой | Нет | Изменение текста ошибок |
| `resolveAiSessionMode` | Парсинг ai_session_mode | `RunCreationService` | Часть create-run policy | Нет | Некорректная маппинг enum |
| `resolveSkipGates` | Политика auto-skip gates | `RunAccessPolicyService` | Авторизационная/рольная policy | Нет | Неправильная роль PO |
| `resolvePublishMode` | Парсинг publish_mode | `RunPublishPolicyService` | Publish policy слой | Нет | Изменение допустимых значений |
| `resolvePrCommitStrategy` | Парсинг pr_commit_strategy | `RunPublishPolicyService` | Publish policy слой | Нет | Расхождение с API контрактом |
| `validatePublishModeAvailability` | Проверка доступности PR mode | `RunPublishPolicyService` | Policy зависит от settings | Нет | Ложные блокировки PR mode |
| `resolveWorkBranch` | Определение work branch | `RunPublishPolicyService` | Чистая branch policy | Нет | Коллизии branch имени |
| `resolveRunCodingAgent` | Вычисление coding agent для run | `RunCreationService`/`RunWorkspacePreparationService` | Логика выбора runtime/flow coding agent | Нет | Неправильный fallback |
| `parseFlowSnapshot` | Десериализация flow snapshot | `RunJsonCodec` | JSON ответственность | Нет | Ошибки parsing flow |
| `parseContextManifestEntries` | Десериализация manifest | `RunJsonCodec` | JSON ответственность | Нет | Потеря контекстных файлов |
| `toJson` | JSON serialize helper | `RunJsonCodec` | JSON ответственность | Нет | Низкий |
| `resolveRunWorkspaceRoot`, `resolveProjectScopeRoot`, `resolveRunScopeRoot` | Path resolver | `RunPathResolver` | Единая path-policy ответственность | Нет | Неправильный корень workspace |
| `writeContextManifest` | Запись context-manifest | `RunWorkspacePreparationService` | Часть workspace bootstrap | Нет | Некорректный manifest формат |
| `writeFile`, `createDirectories`, `deleteDirectoryContents` | File I/O helpers | `RunWorkspacePreparationService` / shared IO | Техническая инфраструктура | Нет | Неполная очистка каталога |
| `ensureRuntimeMetadataIgnored` | Поддержка `.git/info/exclude` | `RunGitWorkspaceService` | Git metadata management | Нет | Потеря ignore-паттернов |
| `normalizeBranch`, `normalize`, `trimToNull`, `truncate`, `mapOf`, `redactRepoUrl` | Утилиты | `RunLifecycleTextUtils`/`AuditPayloadUtils` | Устранение дублирования | Нет | Минимальный |

## Критерии безопасного рефакторинга
- Поведение `createRun/startRun/resumeRun/cancelRun/retryRun/giveUpRun/recoverActiveRuns` не меняется по API и статусам.
- Все audit события (`checkout_started`, `checkout_finished`, `workspace_prepared`, `run_recovered`) сохраняют payload keys.
- Git bootstrap тесты покрывают сценарии: новый checkout, существующий work branch, ошибка clone, ошибка checkout.
- Recovery тесты подтверждают idempotent поведение при повторном вызове.
- Проверка path safety: workspace root всегда absolute, run scope не выходит за пределы.
- Проверка publish policy: `publish_mode=pr` блокируется только при отсутствии `scm_api_base_url`/`scm_api_token`.
- Полный регресс: `cd backend && ./gradlew test`.
- Смоук: запуск run до gate и до publish после рефакторинга проходит без ручных правок данных.
- Итог: фасадный класс не больше `250-350` строк.
