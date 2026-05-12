# План рефакторинга GateDecisionService

## 1) Класс, который разбиваем
- `GateDecisionService` (`~1023` строк)

## 2) Классы, куда выносим функциональность
- `GateDecisionService` (фасад): входные use-case методы.
- `GateInputSubmissionService`: сценарий submit для `human_input`.
- `GateApprovalService`: сценарий approve для `human_approval`.
- `GateReworkService`: сценарий request rework + session/checkpoint policy.
- `HumanInputArtifactService`: editable artifacts, валидация, запись, checksum.
- `GateTransitionService`: apply transition и проверки target.
- `GateWorkspaceRollbackService`: `git reset --hard`/`git clean -fd` на checkpoint.
- `GateStepSummaryFactory`: формирование summary payload (`submit/approve/rework`).
- `GateRolePolicyService`: allowed roles / authorization.
- `ExecutionPathResolver` (shared): path-policy для run/project/node scope.

## 3) Почему выносим (SRP)
- Сейчас в одном классе смешаны: бизнес-переходы gate, валидация артефактов, git rollback, path policy, role policy и step-summary формирование.
- Это разные причины изменений, особенно risky часть `git reset` и validation.
- Разделение изолирует домены и упрощает безопасную доработку gate-процесса.

## Таблица переноса методов
| Название метода | Назначение метода | В какой класс уезжает | Почему переносим | Требуется ли переписать/доработать метод | Риски |
|---|---|---|---|---|---|
| `submitInput` | Полный сценарий submit human_input | `GateInputSubmissionService` | Отдельный use-case | Да, выделить подшаги в сервисы | Высокий: потеря валидаций required artifacts |
| `approveGate` | Полный сценарий approve human_approval | `GateApprovalService` | Отдельный use-case | Нет, extract | Некорректный reviewedArtifactVersionIds |
| `requestRework` | Полный сценарий rework | `GateReworkService` | Сложная policy логика | Да, вынести session/checkpoint policy | Высокий: неверный keep/discard режим |
| `validateHumanInputOutputs` | Проверка required + modified artifacts | `HumanInputArtifactService` | Артефактная validation ответственность | Нет, extract | Ложные validation ошибки |
| `resolveHumanInputEditableArtifacts` | Поиск modifiable artifact_ref | `HumanInputArtifactService` | Домен human_input artifacts | Нет, extract | Неверный список editable файлов |
| `isProducedArtifactDeclared` | Проверка produced declaration | `HumanInputArtifactService` / shared validator | Дублируется в RunStepService | Да, объединить в shared | Разъезд правил между сервисами |
| `isFileEmptyOrBlank` | Проверка пустого файла | `HumanInputArtifactService` | Utility артефактной валидации | Нет | Неверное поведение на больших файлах |
| `validateSubmittedArtifact` | Валидация входного DTO artifact | `GateInputSubmissionValidator` | Validation отделяется от orchestration | Нет | Текст ошибок API |
| `recordArtifactVersion` | Запись artifact version | `HumanInputArtifactService` (делегат в tx service) | Артефактная запись рядом с submit flow | Нет | Дублирование event-аудита |
| `rollbackWorkspaceToCheckpoint` | git reset/clean до checkpoint | `GateWorkspaceRollbackService` | Отдельный rollback домен | Нет, extract | Высокий: потеря данных workspace |
| `isCheckpointEnabledForReworkTarget` | Проверка допустимости discard | `GateReworkPolicyService` | Чистая policy логика | Нет | Ошибка проверки nodeKind/checkpoint flag |
| `parseSessionPolicy` | Парсинг session policy | `GateReworkPolicyService` | Rework policy helper | Нет | Неверный enum mapping |
| `ensureResumeSessionExists` | Проверка существования AI session | `GateReworkPolicyService` | Rework policy helper | Нет | Ложный отказ resume |
| `applyTransition` | Переход run на target node | `GateTransitionService` | Отдельная transition responsibility | Нет | Неправильный target validation |
| `buildGateSubmitStepSummary`, `buildGateApproveStepSummary`, `buildGateReworkStepSummary` | Формирование step-summary payload | `GateStepSummaryFactory` | Отдельная read-model ответственность | Нет | Несовместимость summary формата |
| `enforceGateRole`, `resolveAllowedRoles` | RBAC для gate действий | `GateRolePolicyService` | Авторизационная policy должна быть изолирована | Нет | Неправильные разрешения ролей |
| `parseFlowSnapshot`, `requireNode` | Чтение flow и поиск узла | `GateFlowSnapshotService` | Логика работы с flow-model | Нет | Ошибки parsing flow snapshot |
| `getGateEntity`, `getRunEntity` | Репозиторный lookup | `GateDecisionService` (фасад) или `GateLookupService` | Boundary/reuse helper | Нет | Минимальный |
| `resolveRunWorkspaceRoot`, `resolveProjectScopeRoot`, `resolveRunScopeRoot`, `resolveNodeExecutionRoot`, `resolvePath`, `resolveProducedArtifactPath`, `resolveArtifactRefPath`, `resolveArtifactRefGlobMatch`, `isGlobPattern` | Path-policy и scope handling | `ExecutionPathResolver` (shared) | Общая ответственность path-policy | Да, заменить локальные вызовы | Высокий: path traversal и scope drift |
| `decodeBase64` | Декодирование контента | `HumanInputArtifactService` | Часть submit artifact pipeline | Нет | Минимальный |
| `fileChecksumOrNull`, `fileSize`, `writeFile`, `createDirectories` | File I/O helpers | `ExecutionWorkspaceFileService` | Общие инфраструктурные операции | Нет | Изменение IOException mapping |
| `toArtifactScope`, `defaultScope`, `normalizeNodeKind`, `artifactKeyForPath`, `artifactCompositeKey` | Artifact key/scope normalization | `ArtifactScopePolicyService` | Единая policy логика | Нет | Несовпадение artifact ключей |
| `toJson`, `mapOf`, `normalize`, `trimToNull`, `truncate` | Utility | shared `Json/Payload/Text` utils | Техническая ответственность | Нет | Минимальный |

## Критерии безопасного рефакторинга
- Поведение `submitInput/approveGate/requestRework` по статусам gate и run полностью эквивалентно.
- Валидационные сообщения для `expected_gate_version`, `content_base64`, `session_policy` и role checks не меняются неожиданно.
- Инварианты artifact versioning сохраняются: version_no инкремент, checksum/path/scope корректны.
- Rollback на checkpoint покрыт интеграционным тестом: reset + clean + audit events.
- Transition события и step-summary payload сохраняют контракт (`route`, `decision`, `actions`).
- Path-policy тесты обязательны: запрет абсолютных путей и выхода из root.
- Полный регресс: `cd backend && ./gradlew test`.
- Дополнительно: сценарии `human_input` с required artifact, failed validation и повторным submit должны остаться стабильными.
- Итог: фасадный класс `GateDecisionService` не больше `250-350` строк.
