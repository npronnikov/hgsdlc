# План рефакторинга PublicationService

## 1) Класс, который разбиваем
- `PublicationService` (`~1210` строк)

## 2) Классы, куда выносим функциональность
- `PublicationService` (фасад): публичные use-case методы и orchestration.
- `PublicationRequestLifecycleService`: upsert/approve/reject/retry lifecycle для request и approval.
- `PublicationJobLifecycleService`: создание job, завершение/ошибка, обновление статусов сущностей.
- `CatalogPublishExecutor`: publish pipeline для `skill/rule/flow` (подготовка, commit, push, PR).
- `CatalogFileMaterializer`: запись `SKILL.md/RULE.md/FLOW.yaml` и `metadata.yaml`.
- `CatalogYamlSerializer`: yaml-экранирование и helper форматирование.
- `CatalogGitClient`: clone/fetch/checkout/config/push + runGit wrappers.
- `ScmPullRequestClient`: HTTP-вызов PR API (GitHub/Gitea) и парсинг ответа.
- `CatalogGitSettingsProvider`: загрузка/нормализация git/scm settings.
- `RepoCoordinateParser`: выделение owner/repo из URL.

## 3) Почему выносим (SRP)
- Сейчас класс одновременно держит бизнес-правила публикации, работу с git CLI, работу с HTTP API SCM, сериализацию YAML и загрузку системных настроек.
- Это минимум 5 независимых зон изменения.
- Разделение снижает риск: изменение SCM API или git-пайплайна не затрагивает lifecycle бизнес-логики публикации.

## Таблица переноса методов
| Название метода | Назначение метода | В какой класс уезжает | Почему переносим | Требуется ли переписать/доработать метод | Риски |
|---|---|---|---|---|---|
| `upsertSkillRequest`, `upsertRuleRequest`, `upsertFlowRequest` | Создание/обновление request на публикацию | `PublicationRequestLifecycleService` | Это единая request lifecycle ответственность | Да, обобщить по entityType | Ошибка в canonicalName/entityId mapping |
| `approveSkillPublication`, `approveRulePublication`, `approveFlowPublication` | Approve + запуск publish job | `PublicationRequestLifecycleService` + `PublicationJobLifecycleService` | Бизнес-правила approve отдельно от job execution | Да, выделить общий шаблон approve | Неправильная self-approval проверка |
| `rejectSkillPublication`, `rejectRulePublication`, `rejectFlowPublication` | Reject + фиксация причин | `PublicationRequestLifecycleService` | Чистая lifecycle ответственность | Да, обобщить per-entity update | Потеря причины reject |
| `retrySkillPublication`, `retryRulePublication`, `retryFlowPublication` | Retry failed/approved request | `PublicationRequestLifecycleService` | Единая retry policy | Нет, extract | Неверный guard по статусам |
| `listRequests`, `listJobs`, `jobsByRequest` | Query методы | `PublicationService` (фасад) | Boundary слой | Нет | Минимальный |
| `runPublishJob`, `runPublishRuleJob`, `runPublishFlowJob` | Создание job + статусные переходы + error handling | `PublicationJobLifecycleService` | Отдельный lifecycle jobs | Да, параметризовать по типу сущности | Нарушение транзакционной атомарности |
| `publish`, `publishRule`, `publishFlow` | Git publish pipeline по типу сущности | `CatalogPublishExecutor` | Инфраструктурный pipeline | Да, заменить копипасту на strategy | Различие sourceDir/commit message |
| `writeSkillFiles`, `writeRuleFiles`, `writeFlowFiles` | Материализация файлов и metadata | `CatalogFileMaterializer` | Это file materialization домен | Нет, extract | Изменение формата metadata.yaml |
| `toYamlString`, `toYamlInstant`, `toYamlLowerName`, `toYamlInlineList` | YAML serialization helpers | `CatalogYamlSerializer` | SRP: сериализация отдельно | Нет | escaping edge-cases |
| `createPullRequest` | HTTP-вызов SCM API | `ScmPullRequestClient` | Внешний I/O к SCM | Да, вынести provider-specific headers и retry policy | Ошибка авторизации/headers |
| `parseRepoCoordinates` | Парсинг owner/repo | `RepoCoordinateParser` | Изолируем URL parsing | Нет | Неверная обработка ssh URL |
| `loadCatalogGitSettings` | Чтение настроек git/scm/workspace | `CatalogGitSettingsProvider` | Отдельная конфигурационная ответственность | Да, унифицировать с `SettingsService` normalizer | Отличия дефолтов со старыми значениями |
| `valueOrDefault` | Получение setting с fallback | `CatalogGitSettingsProvider` | Технический helper settings слоя | Нет | Минимальный |
| `isTeamScope` | Определение DB-only публикации | `PublicationScopePolicy` | Простая policy логика | Нет | Низкий |
| `resolvePublishRepoPath`, `resolveRuntimeMirrorPath`, `resolveCatalogRepoPath` | Резолвинг пути локального mirror repo | `CatalogGitClient` | Path responsibility git клиента | Нет | Несовпадение hash suffix |
| `syncMirror`, `checkoutOrCreateBranch`, `configureGitIdentity`, `pushBranch` | Git lifecycle operations | `CatalogGitClient` | Инфраструктура git | Да, типизировать ошибки | Потеря совместимости с текущими git командами |
| `isHttpRepoUrl`, `encodeBasicAuth` | HTTP push helper | `CatalogGitClient` | Часть git push policy | Нет | Неверная auth header схема |
| `normalizeScmProvider`, `normalizeScmApiBaseUrl` | SCM normalization | `CatalogGitSettingsProvider` | Конфиг нормализация должна быть в одном месте | Да, синхронизировать с SettingsService | Divergence поведения github/gitea |
| `runGit`, `runGitWithOutput` | Выполнение git команд | `CatalogGitClient` | Инфраструктурный слой | Да, унифицировать timeout и stderr policy | Изменение текста ошибок |
| `truncate` | Utility helper | `PublicationTextUtils` | Не бизнес-логика | Нет | Минимальный |
| `requireApprover` | Проверка ролей на approve/reject/retry | `PublicationAuthorizationPolicy` | Авторизационная policy отдельно | Нет | Изменение роли/доступа |

## Критерии безопасного рефакторинга
- Поведение request/job lifecycle эквивалентно: статусы и timestamp переходы полностью совпадают.
- Формат `metadata.yaml` для skill/rule/flow байтово-совместим либо покрыт snapshot-тестами.
- Git pipeline сохраняет команды и их порядок (clone/fetch, checkout, add, commit, push, PR).
- SCM-клиент покрыт тестами для GitHub и Gitea: headers, endpoint path, обработка non-2xx.
- Ретрай/ошибки: `Publish failed: ...` формируется одинаково для клиента.
- Транзакционность lifecycle операций не теряется при выделении сервисов.
- Полный регресс: `cd backend && ./gradlew test`.
- Интеграционная проверка: publish для `skill`, `rule`, `flow` в режимах `team` и non-team.
- Фасад `PublicationService` после рефакторинга не больше `250-350` строк.
