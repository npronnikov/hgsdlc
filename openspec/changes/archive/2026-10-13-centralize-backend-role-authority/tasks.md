# Tasks

## 1. Переиспользование backend-модели и проверок

- [x] 1.1 Объединить legacy/global/team conversion и defaults для User, UserManagementService и SeedUserInitializer в небольшие domain helpers; проверить существующими unit tests single-role ограничения, legacy compatibility и сохранение контекстных ошибок.
- [x] 1.2 Выделить общие predicates в AuthorizationService для guards и будущей permissions projection без отдельного permission engine; проверить матрицей unit tests действующие global/team права, inactive actor и object-specific отказы.
- [x] 1.3 Переиспользовать snapshot parsing/node lookup/kind normalization и gate read/write checks в GitReviewService и gate policy consumers; проверить GateDecisionPolicyServiceTest и GitReviewServiceRoleAccessTest, включая type-only snapshots, приоритет node_kind/type/gate_kind и различие input/approval code access.
- [x] 1.4 Перевести payload checks HumanApprovalContract на инъецируемый настроенный JsonPayloads, сохранив чистые константы; проверить контрактные tests существующих payloads и запуск Spring context без отдельного ObjectMapper или dependency cycle.
- [x] 1.5 Объединить batch display-name lookup двух review assemblers через UserRepository.findAllById; проверить single batch lookup, disabled/missing profiles, fallback username каждой записи и неизменность receipts после replay.
- [x] 1.6 Заполнять approval_role definition при compilation schemas из TeamRole и удалить два ручных enum lists из ресурсов; проверить реальным JsonSchemaValidator совпадение node/flow schemas с canonical roles, отказ global roles и прежнее поведение остальных schemas.

## 2. Аддитивные серверные контракты

- [x] 2.1 Добавить GET /api/auth/role-catalog с descriptors, assignment lists, defaults, constraints и ru/en labels; проверить REST tests доступ активного actor, отказ anonymous/inactive, locale fallback, отсутствие legacy aliases и наличие DEV/QA/SA в human_input options.
- [x] 2.2 Добавить permissions в login/me через существующий auth mapper и общие authorization predicates; проверить AuthControllerTest согласованность ответов, сохранение прежних полей и отказ administrator-only MCP/users actions для FLOW_CONFIGURATOR.
- [x] 2.3 Добавить read-only POST /api/flows/validate поверх FlowYamlParser/FlowValidator; проверить controller/service tests normalized assignments, unknown/duplicate/overlap/legacy ошибки, malformed body 400, отсутствие persistence/audit/agent side effects и сохранение дополнительных publish checks.
- [x] 2.4 Добавить GET /api/runtime/gates/{gateId}/permissions для human_input, используя текущие run access и input operation policies; проверить REST/service tests AWAITING_INPUT и FAILED_VALIDATION, closed/non-current write denial, чтение без workspace, foreign/inactive отказ и соответствие flags прямым операциям.

## 3. Frontend auth, navigation и общие consumers

- [x] 3.1 Добавить непрозрачные role ids, permissions и catalog contract в auth API/AuthContext, загрузку каталога на session/locale с loading/error/retry и invalidation; проверить auth tests позднего ответа предыдущего actor, logout, locale change и сохранения открытого draft при ошибке.
- [x] 3.2 Заменить roleModel/role guards серверными capability checks с разрешением только для boolean true; удалить закрытые Role unions, локальные role lists и role-specific predicates; проверить roleModel/guards tests противоречащих roles/permissions fixtures и missing/malformed flags.
- [x] 3.3 Перевести routes, AppShell, runRoutes, SettingsPage, projects, analytics и run debug consumers на capabilities; проверить navigation/consumer tests прежних доступных маршрутов, administrator-only действий, cross-team links и client-unknown role fixture без role-based fallback.
- [x] 3.4 Перевести user forms, colors и statistics на catalog assignments/descriptors/categories/defaults; проверить user-form tests server-defined role option, grouping по metadata, неизвестный исторический id и отказ загрузки без потери draft.

## 4. Flow editor без собственной ролевой модели

- [x] 4.1 Удалить role whitelist, case normalization и role-based defaults из flowSerializer/flowValidator и закрытый ReviewRole union, сохранив ids как строки и raw invalid/legacy fields; проверить YAML/graph round-trip tests unknown values, absent assignee, legacy allowed_roles и текущих корректных assignments.
- [x] 4.2 Подключить server validation к существующему editor request lifecycle с flow/version/draft revision identity; проверить hook tests opening/import/edit, stale response после смены revision или версии, сохранения draft при 403/network error и применения normalization только к проверенной revision.
- [x] 4.3 Перевести NodeBasicFields и editor access checks на catalog/capabilities, применяя reviewer filtering только по server constraint; проверить NodeBasicFields tests всех input options, client-unknown role, default display без записи в YAML, server errors и metadata retry.

## 5. Gate и pipeline permissions

- [x] 5.1 Подключить input permissions API к useGateRun и useProductPipelineDerived, сохранив approval /review.permissions; удалить локальные assignee/allowed_roles/operator comparisons; проверить gate/pipeline tests role mismatch, observer read, FAILED_VALIDATION submit и запрета assignee actions в REVIEW_IN_PROGRESS.
- [x] 5.2 Привязать selected-gate permissions к actor, selection и request epoch, сохранив drafts и history при loading/error; проверить hook tests A → B → A, actor change, unmount и late response без переноса разрешений между контекстами.
- [x] 5.3 Проверить сохранение ранее исправленных uncertain reply retry и server review snapshot/receipt contracts после миграции consumers; прогнать GateReviewComments/useGateReviewComments, review controller и concurrency tests с exact replay и сохранением отредактированного draft.

## 6. Итоговая проверка и очистка

- [x] 6.1 Прогнать полный backend suite через cd backend && ./gradlew test; подтвердить отсутствие regressions auth/flow/gate/schema и зафиксировать counts/failures/skips в отчёте реализации.
- [x] 6.2 Прогнать frontend suite, npm run typecheck и npm run build; при известных timeout failures отдельно воспроизвести проблемные tests и повторить suite с --maxWorkers=2 --minWorkers=2, указав оба результата и ограничения в отчёте.
- [x] 6.3 Выполнить browser-проверку user form, flow import/round-trip, navigation и selected input/approval history с backend data, включая ошибки metadata; подтвердить видимые права, сохранение draft и отсутствие потери legacy fields, приложить screenshots для изменившихся UI состояний.
- [x] 6.4 Проверить targeted diff и production consumers на оставшиеся role-id lists/comparisons/defaults, повторные policy/parser/mapper реализации и лишние abstractions; подтвердить отсутствие DB/persisted contract изменений и правок пользовательского FLOW.yaml, выполнить git diff --check и openspec validate centralize-backend-role-authority --strict.

## 7. Исправления повторного adversarial review

- [x] 7.1 Отделить инициализацию flow editor от изменения permissions; проверить сохранение create/existing YAML, nodes и metadata при отказе и восстановлении catalog_edit.
- [x] 7.2 Сохранить same-actor/same-gate pipeline draft при обновлении gate version, FAILED_VALIDATION и reload permissions; проверить input correction и approval comment без переноса draft между gates/actors.
- [x] 7.3 Запретить доступ и действия портальных modal/header surfaces при denied permission без потери form store; проверить открытую team/user форму и header actions до отказа, при отказе и после восстановления.
- [x] 7.4 Защитить refreshUser от устаревших ответов внутри одной session; проверить success/error/finally и loading при пересекающихся запросах и смене session.
- [x] 7.5 Вернуть строгую нормализацию канонических approval ролей без TECH_APPROVER alias; проверить assignee/reviewers и сохранить legacy user/input compatibility.
- [x] 7.6 Переиспользовать backend policy доступа Analytics для новых DEV/QA/SA вместо старого security whitelist; проверить реальные REST запросы и отказ anonymous/inactive/API key principals.
- [x] 7.7 Объединить четыре default approval assignee в каноническом domain определении; проверить согласованность catalog, validation, snapshot и review permissions существующими контрактными tests.
- [x] 7.8 Переиспользовать один waiting-execution guard в decision mutation и review permissions; проверить WAITING_GATE, node/run identity и approval kind без изменения input поведения.
- [x] 7.9 Прогнать полные backend/frontend suites, typecheck/build, browser сценарии исправленных draft/portal состояний, независимое ревью targeted diff, git diff --check и strict OpenSpec validation; подтвердить сохранность пользовательского FLOW.yaml.
