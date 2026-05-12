# План рефакторинга SettingsService

## 1) Класс, который разбиваем
- `SettingsService` (`~1017` строк)

## 2) Классы, куда выносим функциональность
- `SettingsFacade` (может остаться как `SettingsService`): только публичные use-case методы и делегирование.
- `RuntimeSettingsReader`: чтение runtime-настроек.
- `RuntimeSettingsWriter`: запись runtime-настроек.
- `CatalogSettingsReader`: чтение catalog/scm/git-настроек.
- `CatalogSettingsWriter`: запись catalog/scm/git-настроек.
- `AgentSettingsService`: команды/дефолты/ключи для coding-agent.
- `PublishModePolicyService`: выбор доступных publish mode.
- `SettingsNormalizationService`: все normalize/validate методы.
- `LegacyTokenMigrationService`: миграция `catalog.git.password_or_pat -> catalog.scm.api_token`.
- `ClasspathTemplateLoader`: загрузка template resources (agent settings json).

## 3) Почему выносим (SRP)
- В текущем виде класс одновременно: читает/пишет настройки, валидирует и нормализует значения, мигрирует legacy key, грузит classpath ресурсы, формирует composite DTO.
- Это 5-6 независимых причин для изменения в одном классе.
- После разделения изменения в `scm`, `agent defaults`, `validation`, `migration` и `query composition` изолируются.

## Таблица переноса методов
| Название метода | Назначение метода | В какой класс уезжает | Почему переносим | Требуется ли переписать/доработать метод | Риски |
|---|---|---|---|---|---|
| `getRuntimeSettings(GetRuntimeSettingsQuery)` | Query-адаптер | `SettingsService` (фасад) | Это boundary метода use-case | Нет | Минимальный |
| `getRuntimeAgentCommand` | Сбор команды агента | `AgentSettingsService` | Агент-специфичная логика | Да, отделить от общего runtime DTO | Несовпадение команды при дефолтах |
| `listAvailablePublishModes(ListPublishModesQuery)` | Query-адаптер | `SettingsService` (фасад) | Boundary слой | Нет | Минимальный |
| `updateRuntimeSettings(UpdateRuntimeSettingsCommand)` | Command-адаптер | `SettingsService` (фасад) | Boundary слой | Нет | Минимальный |
| `updateCatalogSettings(UpdateCatalogSettingsCommand)` | Command-адаптер | `SettingsService` (фасад) | Boundary слой | Нет | Минимальный |
| `getWorkspaceRoot`, `getRuntimeCodingAgent`, `getAiTimeoutSeconds`, `isAllowParallelRuns`, `getPromptLanguage` | Чтение runtime keys | `RuntimeSettingsReader` | Единая ответственность чтения runtime | Нет, extract | Изменение fallback defaults |
| `getRuntimeAgentLaunchCommand`, `getRuntimeAgentInitCommand`, `isRuntimeAgentAutoInitWhenNoRule`, `getRuntimeAgentSettingsJson*` | Чтение agent-specific keys | `AgentSettingsService` | Отдельный агентный домен | Нет | Разный normalize coding_agent |
| `getCatalogRepoUrl`, `getCatalogDefaultBranch`, `isCatalogVerifyChecksum` | Чтение catalog keys | `CatalogSettingsReader` | Каталожные настройки должны быть изолированы | Нет | Неверные дефолты branch/checksum |
| `listAvailablePublishModes(String)` | Политика доступности режимов | `PublishModePolicyService` | Это policy, а не хранение настроек | Да, убрать зависимость от фасада | Рекурсия при вызове `getRuntimeSettings()` |
| `updateWorkspaceRoot`, `updateRuntimeCodingAgent`, `updateAiTimeoutSeconds`, `updateAllowParallelRuns`, `updatePromptLanguage` | Запись runtime keys | `RuntimeSettingsWriter` | Единая ответственность записи runtime | Нет | Потеря `updatedBy/updatedAt` |
| `updateRuntimeAgentLaunchCommand`, `updateRuntimeAgentInitCommand`, `updateRuntimeAgentAutoInitWhenNoRule`, `updateRuntimeAgentSettingsJson*` | Запись agent keys | `AgentSettingsService` + `RuntimeSettingsWriter` | Агентный конфиг отдельный поддомен | Да, выделить ключи и валидацию | Ошибка в key-prefix |
| `getRuntimeSettings()` | Композитная сборка DTO | `RuntimeSettingsAggregator` | Это read-model aggregation | Да, вынести миграцию и нормализацию в зависимости | Нарушение совместимости DTO |
| `updateRuntimeSettings(...)` | Транзакционный orchestration runtime-update | `RuntimeSettingsApplicationService` | Это use-case orchestration | Да, делегировать writer/agent services | Частично записанные данные |
| `updateCatalogSettings(...)` | Транзакционный orchestration catalog-update | `CatalogSettingsApplicationService` | Это use-case orchestration | Да, делегировать writer/normalizer/migrator | Нарушение инварианта scm token |
| `upsert` | Универсальная запись ключа | `SettingsWriteRepositoryAdapter` (application service helper) | Технический persistence helper | Нет | Дублирование логики audit fields |
| `latestOf` | Поиск последнего updated setting | `SettingsAggregationSupport` | Utility для сборки DTO | Нет | Минимальный |
| `resolveSettingValue` | Безопасный fallback при чтении | `SettingsAggregationSupport` | Utility для читателей | Нет | Минимальный |
| `normalizeBranch`, `normalizePublishMode`, `normalizeScmProvider`, `normalizeScmApiBaseUrl`, `normalizeWorkspaceRoot`, `normalizePromptLanguage`, `normalizeCodingAgent`, `validateAiTimeoutSeconds` | Валидация/нормализация значений | `SettingsNormalizationService` | Единая ответственность validation layer | Нет | Изменение текста ошибок API |
| `normalizeLocalGitUsername`, `normalizeLocalGitEmail` | Дефолты local git | `SettingsNormalizationService` | Чистая normalization логика | Нет | Неверные дефолты |
| `normalizeAgentLaunchCommand`, `normalizeAgentInitCommand`, `normalizeAgentSettingsJson` | Нормализация agent config | `AgentSettingsService` | Логика относится к агенту | Нет | Поведение при пустых строках |
| `agentLaunchCommandKey`, `agentInitCommandKey`, `agentAutoInitWhenNoRuleKey`, `agentSettingsJson*Key` | Формирование ключей | `AgentSettingsService` | Ключи агента должны жить рядом с agent methods | Нет | Ошибка ключа сломает обратную совместимость |
| `agentSettingsJsonTemplateResourcePath`, `defaultAgentLaunchCommand`, `defaultAgentInitCommand` | Агентные шаблоны и дефолты | `AgentSettingsService` + `ClasspathTemplateLoader` | Специализированный поддомен агента | Нет | Неверный дефолт для конкретного agent |
| `loadClasspathResource` | Загрузка ресурсов шаблона | `ClasspathTemplateLoader` | IO-инфраструктура отдельно от бизнес-логики | Нет | IOException -> ValidationException поведение |
| `migrateLegacyGitPasswordToScmToken` | Legacy data migration | `LegacyTokenMigrationService` | Отдельная ответственность миграции | Да, сделать идемпотентным и тестируемым | Двойная миграция/гонки |
| `trimToEmpty` | Utility helper | `SettingsTextUtils` | Повторяющаяся служебная функция | Нет | Минимальный |
| `isPrPublishModeAvailable` | Вычисление доступности PR mode | `PublishModePolicyService` | Это policy слой | Да, исключить циклический вызов фасада | Риск рекурсии/лишних DB запросов |

## Критерии безопасного рефакторинга
- DTO `RuntimeSettings`, `PublishModeOption`, `AgentCommandResult` остаются совместимыми по полям и semantics.
- Контракты REST на чтение/запись настроек не меняются (включая текст validation errors, где это критично для клиента).
- Legacy migration выполняется идемпотентно и не перетирает `scm_api_token`, если он уже задан.
- Unit-тесты на normalization покрывают все допустимые и невалидные значения (`publish_mode`, `scm_provider`, `scm_api_base_url`, `prompt_language`).
- Проверка транзакционной целостности: `updateRuntimeSettings` и `updateCatalogSettings` не оставляют частичных изменений.
- Производительность: `getRuntimeSettings()` после рефакторинга не увеличивает количество чтений из `SettingsRepository`.
- Полный регресс: `cd backend && ./gradlew test`.
- По итогу фасадный класс не больше `250-350` строк; отдельные сервисы не больше `200-300` строк.
