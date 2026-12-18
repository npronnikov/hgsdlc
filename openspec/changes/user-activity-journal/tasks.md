# Tasks

## 1. Хранение и запись журнала

- [x] 1.1 Добавить changelog `149-user-activity-events.sql`: таблица `user_activity_events`, sequence для `seq`, индексы под фильтры страницы; проверить `UserActivityMigrationPostgresTest` на настоящем Postgres (порядок и уникальность `seq`, наличие индексов) и `ContextLoadsTest` с `ddl-auto: validate` на H2.
- [x] 1.2 Добавить `UserActivityEventEntity`, перечисления `UserActivityType`, `ActivityCategory`, `ActivityResult`, порт `UserActivityRepository` и адаптер на `JpaSpecificationExecutor`; проверить `UserActivityQueryServiceTest` (фильтры, курсор, область) и сквозной `UserActivityJournalIntegrationTest`.
- [x] 1.3 Добавить `UserActivityRecorder` с маршрутами записи, `UserActivityWriter` (очередь, отдельная транзакция) и `ActivityDetailsSanitizer`; проверить `UserActivityRecorderTest` (после коммита, отдельная транзакция, исключение только у joined-маршрута) и `ActivityDetailsSanitizerTest`.
- [x] 1.4 IP за обратным прокси: `audit.user-activity.trusted-proxies` (переменная `AUDIT_USER_ACTIVITY_TRUSTED_PROXIES`, в compose — стандартные сети Docker), для доверенного прокси — крайний правый адрес X-Forwarded-For; проверить `ClientAddressResolverTest`, `IpLiteralsTest`, `AuditUserActivityPropertiesBindingTest`, `UserActivityTrustedProxyIntegrationTest` и `deploy/tests/auth-initialization-deploy-test.sh`.

## 2. Настройки с рантайм-переключателями

- [x] 2.1 Добавить блок `audit.user-activity` в `application.yml` и `AuditUserActivityProperties`; проверить биндинг kebab-ключей и дефолты всех девяти типов в `UserActivitySettingsServiceTest`.
- [x] 2.2 Добавить резолвер «значение из БД или дефолт», кэш на 30 секунд и сброс по событию; проверить немедленное применение переключения в `disabledCategoryStopsRecordingUntilReEnabled` и сохранение значения в `system_settings` в `settingsToggleAppliesImmediatelyAndIsAudited`.
- [x] 2.3 Добавить `GET/PATCH /api/settings/user-activity` только для администратора и событие `ADMIN_AUDIT_TOGGLED` с old → new; проверить `settingsAreManagedByAdminOnly`.

## 3. Роль аудитора и область видимости

- [x] 3.1 Добавить `GlobalRole.AUDITOR`, парную запись `Role.AUDITOR`, право `user_activity_view`, исключить аудитора из `catalog_view` и вариантов назначения гейтов; проверить `auditorSeesWholeJournalAndNothingElse`, `auditorCannotActInGates`, `auditorCannotStartReview`.
- [x] 3.2 Добавить `AuditorScopeFilter` (403 вне журнала и входа); проверить запрет `/api/projects`, `/api/overview`, `/api/settings/**`, `/api/admin/users` и успех журнала, сводки и выгрузки.
- [x] 3.3 Закрыть журнал на сервере для всех, кроме администратора и аудитора: список, сводка и выгрузка отвечают 403; проверить `regularUserIsNotAllowedToTheJournal` и `settingsAreManagedByAdminsOnly`.
- [x] 3.4 Не монтировать `AssistantOverlay` для аудитора: его API закрыт фильтром, а фоновая подписка переподключается по 403 бесконечно; проверить `appMisc.test.tsx > assistant overlay` и утверждения e2e-сценария.

## 4. Точки захвата

- [x] 4.1 `UserActivityHttpInterceptor` с таблицей маршрутов: изменения, настройки администратора с разницей `system_settings`, просмотр секретов, обращения к ассистенту; проверить `UserActivityRoutesTest` и `UserActivityHttpInterceptorTest`.
- [x] 4.2 Вход, неудачный вход, выход и истёкшая сессия в `AuthService`; неудачный вход — в отдельной транзакции, без пароля; проверить `successfulAndFailedLoginsAreRecordedWithFullClientAddress`, `logoutIsRecorded`.
- [x] 4.3 Использование API-ключа в `ApiKeyAuthFilter` (не чаще одного события на ключ за окно) и создание ключа в `ApiKeyService`; проверить `apiKeyUseIsRecordedOncePerCoalesceWindow`, `apiKeyCreationIsRecordedAsSecretViewWithoutTheKeyValue`.
- [x] 4.4 Управление учётными записями в `UserManagementService`: создание, изменение, смена пароля, удаление и отдельное событие смены роли с old → new; проверить `userManagementIsRecordedWithRoleTransition`.
- [x] 4.4a Принудительное завершение входов (блокировка, смена пароля, удаление учётной записи) — одно событие `auth.session.terminated` на операцию (тип `SESSION_EXPIRED`, не `LOGOUT`) с логином учётной записи, причиной и числом прерванных входов; счётчики на событиях учётной записи остаются; проверить `forcedTerminationOfSessionsLeavesOneEventPerOperation`, `operationThatTerminatedNoSessionsLeavesNoTerminationEvent`.
- [x] 4.2a Истечение сессии записывается в момент истечения: системная задача `session-expiry-sweep` пишет `SESSION_EXPIRED` для сессий с истёкшим сроком, даже если с токеном больше не пришли; запрос и проверка не пишут событие дважды (отметка `sessions.expired_reported_at`); проверить `expiryOfASessionNobodyReturnsToIsJournaledByTheSweep`, `requestWithAnExpiredTokenJournalsTheExpiryFirstAndTheSweepDoesNotRepeatIt`, `AuthServiceSessionExpiryTest`.
  - Сделано: задача зарегистрирована в `SystemJobConfiguration` (интервал и задержка — `audit.user-activity.session-expiry-sweep-interval-ms`, `-initial-delay-ms`, по умолчанию минута), одна проверка — до 500 сессий; в деталях `expired_at` и `reported_by`. Сессии, истёкшие до обновления, отмечаются записанными в changeset.
- [x] 4.5 Запуск по расписанию в `RunScheduleService`: событие относится к автору расписания, пишется после коммита; проверяется существующими `RunScheduleServiceTest` и `RunScheduleDispatchJobTest`.

## 5. REST журнала

- [x] 5.1 `GET /api/user-activity` с фильтрами и курсорной пагинацией, `GET /api/user-activity/summary`; проверить `cursorPaginationWalksNewestFirstWithoutDuplicates`, `listFiltersByTimeWindowTextSearchAndEntity`, отклонение неизвестных типов, результата, курсора и даты.
- [x] 5.2 `GET /api/user-activity/export` в CSV и событие `EXPORT`; проверить `exportWritesCsvAndRecordsExportEvent` (BOM, заголовок, отсутствие пароля).

## 6. Очистка по сроку хранения

- [x] 6.1 `UserActivityCleanupJob`: срок на каждый тип, удаление порциями, сбой одного типа не останавливает остальные; проверить `UserActivityCleanupJobTest`.

## 7. Frontend

- [x] 7.1 Право `user_activity_view`, предикаты `isAuditor` и `canViewUserActivity`, `LandingRedirect`; проверить `rbac.test.tsx`, `landing.test.tsx`.
- [x] 7.2 Домен `activity`: модель (подписи, описания событий, пресеты, сборка запроса, разбор old → new), API, хук `useUserActivity`; проверить `activityModel.test.ts`, `userActivityApi.test.ts`, `useUserActivity.test.tsx`.
- [x] 7.3 Страница `/user-activity`: все фильтры и обновление — в панели шапки, как на остальных экранах; строка инструментов таблицы — быстрые фильтры слева, сброс фильтров и экспорт CSV справа; сводка, карточка события, предупреждения о выключенных типах и потерях, пустые состояния; проверить `UserActivityPage.test.tsx`, `dayRangeFilters` в `activityModel.test.ts`, утверждения раскладки в `user-activity-auditor.spec.ts` и замеры ширины шапки в браузере (1920, 1728, 1536, 1440).
- [x] 7.4 Пункт меню «Журнал действий», режим аудитора в `AppShell`, маршрут, `routeMeta`; проверить `appShell.test.tsx`.
- [x] 7.5 Секция «Настройки хранения аудита» в настройках (переключатель и срок на каждый тип; описание на странице — что это хранение событий действий пользователей; раздел стоит перед «Мониторингом», который всегда последний) — раздел отрисовывается по доступному разделу, а не по запрошенному адресу, и виден только администратору; проверить `UserActivitySettingsSection.test.tsx`, `SettingsPage.userActivity.test.tsx`.
- [x] 7.6 Локали ru/en и реестр `data-testid`; проверить `locales.parity.test.ts` и `testids.drift.test.ts`.
- [x] 7.7 Пункт меню и маршрут `/user-activity` — только при праве `user_activity_view`; переключателя «Все / Мои» и отдельного поля «Пользователь» нет — свои события находят общим поиском; проверить `appShell.test.tsx`, `appMisc.test.tsx > user activity journal route`, `useUserActivity.test.tsx`.

## 8. Проверка

- [x] 8.1 `./gradlew test -PskipFrontend=true` — полный набор бэкенда.
- [x] 8.2 `./gradlew postgresMigrationTest` с Docker.
- [x] 8.3 `npm run typecheck`, `npm run lint`, `npx vitest run` во frontend.
- [x] 8.4 E2E-сценарий «аудитор видит только журнал» (`tests/user-activity-auditor.spec.ts`) через `testing/e2e/scripts/run-local.sh -b 18190 -f 14193`: порт стенда по умолчанию `18080` занят развёрнутым контейнером платформы.
