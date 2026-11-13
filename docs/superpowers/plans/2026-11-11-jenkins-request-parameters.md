---
version: "1.0"
status: implemented
last_updated: 2026-11-11
---

# План реализации и проверок: дополнительные параметры Jenkins

Цель: пользователь задаёт произвольное имя параметра, текстовое значение
с плейсхолдерами и место передачи body/header/query. Под значением показывается
справка «Доступные переменные» как в шаблонах коммитов.

Основание: [спецификация](../../spec/execution/external_gate_request_parameters/spec.md)
и [технический дизайн](../../spec/execution/external_gate_request_parameters/design.md).
Галочки отмечаются по результатам изменений и проверок. По уточнению пользователя
миграции данных и схемы БД исключены: используем существующие Run/binding.

Используются только существующие `run.id`, `run.flow`, `run.target_branch`,
`run.feature_request`, `run.created_by` и `env`. Расширение контекста, репозитории,
picker переменных и тестовый контекст в интерфейсе в эту работу не входят.
Сериализация уже существующего list/map из env следует спецификации;
новые переменные для неё не создаются.

Порядок: контракт → разрешение значений → проверка запуска → отправка и
восстановление → интерфейс → сквозная проверка и сдача. Проверки каждого этапа
выполняются вместе с реализацией, а не откладываются на последний этап.

## 1. Контракт конфигурации и совместимость

- [x] Добавить `request.parameters: [{name, value, in}]` в `JenkinsGateConfig`
  и разбор `JenkinsExternalGateProvider`. Строго проверить типы, обязательные
  поля, неизвестные ключи и placement; отсутствие секции означает пустой набор.
- [x] Ввести неизменяемую модель параметра и общий валидатор имён, коллизий,
  защищённых полей и лимитов. Body/query имеют общее пространство имён,
  header сравнивается без учёта регистра.
- [x] Сохранить `job.parameters` отдельно и буквально, включая `${...}`.
  Коллизии между старой и новой секциями отклонять, а не разрешать приоритетом.
- [x] Обновить frontend `adapterYamlSchemas.ts` тем же контрактом. GitLab
  новую секцию отклоняет; существующие его конфигурации сохраняют поведение.

Проверки: дополнить `JenkinsExternalGateProviderTest`,
`ExternalGateProjectControllerTest`, `GitLabExternalGateProviderTest` и
`adapterYamlSchemas.test.ts`. Проверить пустую секцию, пустое строковое значение,
неверные типы, неизвестное placement, дубли, зарезервированные имена и границы
лимитов. Для старого YAML сравнивать фактическое переданное значение.

Результат этапа: новый YAML сохраняется и читается, старые значения не получают
семантику шаблонов после обновления.

## 2. Подстановка существующих run/env

- [x] Добавить `ExternalGateParameterValueResolver` в application-слой.
  Получать модель через `StepContextResolver.resolve(run, null)` и передавать
  в renderer только `run` и `env`; общий контекст не расширять.
- [x] Реализовать текст, одну интерполяцию и составной текст. Различать их
  через разбор синтаксиса FreeMarker, с ограничениями языка из дизайна.
- [x] Для единственной интерполяции сохранить тип: string без изменения,
  number/boolean в машинном формате, list/map в компактный JSON. Строковый JSON
  не кодировать повторно; коллекцию внутри составного текста отклонять.
- [x] Поддержать fallback и понятные ошибки отсутствующих значений. Данные,
  полученные из env, повторно как шаблон не исполнять. Ошибки не раскрывают значения.

Проверки: `ExternalGateRequestParametersTest` и `ExternalGateRequestParameterServiceTest` и регрессия
`StepContextResolverTest` / `InstructionTemplateRendererTest`. Проверить
`smoke`, `${run.id}`, `${env.NAME}`, `build-${run.id}`, несколько плейсхолдеров,
`${env.NAME!"default"}`, пустые значения и коллекции, boolean/number, Unicode,
кавычки и фигурные скобки. Отдельно проверить данные env с `${...}` и
FreeMarker-тегами, запрещённые конструкции, отсутствие `step` и новых полей run.

Результат этапа: детерминированное значение получено до HTTP-кодирования;
существующие инструкции и шаблоны коммитов сохраняют свою семантику.

## 3. Проверка запуска и metadata для формы

- [x] Подключить resolver к общему созданию Run: `RunLifecycleService`,
  `ExternalGateBindingService` и атомарному сохранению в `RunStateTxService`.
  Сформировать фактические планируемые run/env до подготовки workspace
  и сохранения Run. Проверять ту версию YAML, которая попадёт в binding.
- [x] При ошибке вернуть штатный HTTP 400 `validation_error` с указанием
  адаптера/параметра, без создания Run, binding и отправки Jenkins-запроса.
- [x] Проверить все входы: Run Console, Flow Debug, API, профиль и расписание.
  Каждый фактический старт расписания проходит ту же проверку.
- [x] Расширить `ExternalGatePreflightService.AdapterOption` полями
  `referenced_env_keys` и `parameter_locations`. Возвращать имена, без значений
  env и полного YAML. Существующие права доступа сохраняются.
- [x] Ссылки env использовать как подсказки. Fallback и вычисляемые ключи
  проверять вычислением на сервере; не превращать каждое упоминание env
  в обязательное поле формы.

Проверки: `ExternalGateBindingServiceTest`, `ExternalGateRunControllerTest`,
`ExternalGatePreflightAuthorizationTest`, `ExternalGateScheduleBindingServiceTest`,
`DebugContinuationExternalGateCreationTest` и новый интеграционный тест параметров
запуска. Проверить отсутствие Run и внешнего POST при ошибке, успешный fallback,
смену выбранного адаптера и конкурентное изменение конфигурации перед binding.

Результат этапа: валидация одинакова для всех способов запуска и не зависит
от того, какие проверки выполнил клиент.

## 4. Отправка и восстановление без миграций

- [x] Разрешать параметры по существующему binding и неизменяемым входам Run.
  Не добавлять колонки, снимки результатов, changelog или обработку старых данных.
- [x] Ограничить выражения детерминированными операциями над run/env;
  повторное вычисление новым сервисом даёт тот же результат после рестарта.
- [x] Передать готовые строки в `ExternalGateProviderPort.TriggerContext`.
  Jenkins provider формирует form-body, query и headers. Кодирование выполняется
  ровно один раз; остальные операции адаптера новых параметров не получают.
- [x] Завершать ошибки подготовки технической ошибкой до POST. Проверку
  конфликта с фактическим crumb-заголовком не проглатывать при получении crumb.
- [x] Сохранить существующие claim/beginDispatch/retry/recovery guards.
  `DELIVERY_UNKNOWN` не запускает job повторно автоматически. Rework того же Run
  использует тот же binding и пользовательские входы, с новым системным gate ID.
- [x] Маскировать новые значения в body/header/query журнала, а query и userinfo
  URL — в транспортных исключениях, включая вложенные причины.

Проверки: `ExternalGateDispatchWorkerTest`, `ExternalGateTriggerTransportTest`,
`ExternalGateExecutionGuardAndRecoveryTest`, `ExternalGateRedactorTest`,
`ExternalGateExchangeJournalTest`, `ExternalGateRequestParameterServiceTest`.
Сквозной тест проверяет фактически принятые HTTP-сервером значения и изменение
live-конфигурации адаптера после запуска Run.

Результат этапа: корректный запрос и восстановление из уже сохранённых данных.

## 5. Интерфейс настройки и формы запуска

- [x] В `ExternalGatesSection.tsx` добавить строки `Имя | Значение | Передавать в`,
  добавление/удаление и body по умолчанию. Имя вводится свободно, значение —
  одним текстовым полем с плейсхолдерами.
- [x] Под значением показать «Доступные переменные» по образцу `TemplateEditor`
  в `ProjectSettingsPage.tsx`: пять существующих полей run и `${env.NAME}` /
  `${env["KEY"]}`. Не добавлять picker, source/JSON-переключатели или тестовый контекст.
- [x] Обеспечить единое состояние таблицы/YAML. Сохранить происхождение legacy-строк
  внутри модели формы. Открытие/сохранение без правок сохраняет буквальный смысл;
  перенос старого literal в новое placement использует безопасное экранирование.
- [x] Обновить `externalGatesApi`, `useExternalGatePreflight`,
  `frontend/src/shared/lib/envVariables.ts` и потребителей Run Console/Debug/Schedule.
  Объединять подсказки Flow и выбранного адаптера; optional fallback не блокирует
  отправку пустого поля на клиенте. Изменения подписей и ошибок добавить в ru/en.

Проверки: `ExternalGatesSection.test.tsx`, `adapterYamlSchemas.test.ts`,
`externalGatesApi.test.ts`, `envVariables.test.ts` и тесты launch/debug/schedule.
Проверить произвольные имена, изменение/удаление строк, расположение справки,
точный список доступных переменных, все placement, сохранение и повторное открытие,
переключение YAML/форма, невалидный YAML без потери данных, legacy `${...}`,
смену адаптера и отсутствие обязательности у env с fallback.

Результат этапа: интерфейс соответствует согласованной форме и отправляет
тот же контракт, что ручное редактирование YAML.

## 6. Сквозные проверки и сдача

- [x] Доработать [fake Jenkins](../../../e2e/fixtures/fake-jenkins.ts): сохранять
  произвольные headers; разбирать URL на pathname/query и сопоставлять маршруты
  по pathname. Текущий `endsWith('/buildWithParameters')` на всём URL не работает
  при добавлении query. Обновить аналогичные assertions существующих E2E.
- [x] Добавить `e2e/tests/external-gate-request-parameters.spec.ts`. Данные создавать
  через реальный API с `World`, для проверки интерфейса использовать стабильные
  локаторы. Проверять фактический запрос на fake Jenkins и состояние Run через API.
- [x] Выполнить сценарии ниже и существующие Jenkins/callback/launch/schedule/team
  E2E. Автоматический retry тестов отключить при целевой проверке.
- [x] Проверить форму в ru/en через Playwright и визуальный просмотр снимков: ввод с клавиатуры, подсказку под значением,
  добавление/удаление, сохранение/повторное открытие, ошибку у нужного параметра.
  Сохранить снимки в `docs/images/external-gates/`.
- [x] Обновить руководства External Gates и Runtime Variables и статусы спецификаций.

Матрица сценариев; AC ссылаются на актуальную спецификацию:

| Проверка | Ожидаемый результат | Уровень / AC |
|---|---|---|
| Свободное имя, текст/плейсхолдер, справка снизу | Значения редактируются и сохраняются; справка соответствует run/env | UI, E2E / AC-01 |
| Literal, `${run.id}`, `${env.NAME}`, составной текст во всех placement | Jenkins получает ожидаемые значения | Unit, HTTP, E2E / AC-02 |
| `&`, `=`, `+`, `%`, Unicode, кавычки, перевод строки в body/query | После декодирования значение совпадает с исходным | HTTP / AC-03 |
| List/map из env; string/number/boolean; пустые значения | JSON одним параметром, скаляры в правильном формате | Resolver, HTTP / AC-04–05 |
| JSON-строка и текст `${...}` внутри env; коллекция в составном тексте | Нет двойного JSON/повторного исполнения; ошибка коллекции | Resolver / AC-06 |
| Нет env или поля run; затем то же выражение с fallback | Без fallback отказ до Run/POST, с fallback запуск проходит | Integration, E2E / AC-07 |
| UI/API/Debug/профиль/расписание, смена адаптера | Одинаковая проверка; подсказки относятся к выбранному адаптеру | Integration, UI, E2E / AC-08 |
| Дубли, HGSDLC_*, управляемые headers, crumb, CRLF, превышение лимитов | Отклонение без частичной отправки | Unit, HTTP / AC-09 |
| Polling и callback | Новые параметры только в trigger, цепочка завершается штатно | E2E / AC-10 |
| Безопасный retry, рестарт, конкурирующие workers, rework | Детерминированный результат из сохранённых Run/binding; нет автодубля неизвестной доставки | DB, dispatch / AC-11 |
| Старый YAML с `${...}`, старый binding, форма → YAML → форма | Буквальный смысл и привязанный снимок конфигурации сохранены | Unit, UI, E2E / AC-12 |
| Ошибка разрешения непосредственно перед dispatch | Техническая ошибка, ноль POST, нет бесконечного retry | Dispatch / AC-13 |
| Значения в header/body/query, транспортная ошибка, API exchange | Реальный запрос корректен, сохранённая диагностика маскируется | Unit, integration, E2E / AC-14 |
| Текущие run/env и существующие инструкции/шаблоны | Новых полей нет; прежние потребители работают | Context, regression / AC-15 |

## Команды проверки

После каждого этапа запускать затронутые тесты. Пример целевого backend-прогона
из каталога `backend` после добавления новых тестов:

```bash
./gradlew test \
  --tests 'ru.hgd.sdlc.externalgate.*' \
  --tests 'ru.hgd.sdlc.runtime.application.service.StepContextResolverTest' \
  --tests 'ru.hgd.sdlc.runtime.application.service.InstructionTemplateRendererTest' \
  --tests 'ru.hgd.sdlc.application.externalgate.service.DebugContinuationExternalGateCreationTest'
```

Для backend-прогона подготовить Java 21. Штатный `test` использует H2 и по
текущему build.gradle.kts исключает `ExternalAdapterProjectMigrationPostgresTest`.
Этот существующий opt-in тест запускается отдельной задачей `postgresMigrationTest`
с Docker; он не относится к данной работе без миграций.

Целевой frontend-прогон из каталога `frontend`:

```bash
npm test -- src/domains/project/settings src/shared/lib/envVariables.test.ts src/domains/runtime/run-launch src/domains/runtime/flow-debug src/domains/runtime/schedule
```

Итоговые проверки из корня репозитория:

```bash
(cd backend && ./gradlew test)
(cd frontend && npm test)
(cd frontend && npm run typecheck)
(cd frontend && npm run build)
(cd e2e && npm run typecheck)
e2e/scripts/run-local.sh -- tests/external-gate-request-parameters.spec.ts tests/external-gate-jenkins.spec.ts tests/external-gate-callback.spec.ts tests/external-gate-launch-ui.spec.ts tests/external-gate-schedule.spec.ts tests/external-gate-team-selection.spec.ts --retries=0
```

Для E2E использовать штатную подготовку из [e2e/README.md](../../../e2e/README.md).
Новый файл E2E появляется на этапе 6. Полный штатный CI должен пройти перед PR/merge.
После успешного прогона повторять проверки при новых изменениях, ошибках или
неразрешённых сомнениях, а не выполнять одинаковые прогоны без причины.

Готовность: выполнены AC-01–15, приложены результаты команд и UI-скриншоты,
описаны схема конфигурации и совместимость; миграции данных и схемы отсутствуют.
Все пути запуска готовы до включения новой возможности.

## Результаты реализации и проверок — 2026-11-11

- Backend: полный suite — **2946 тестов, 0 ошибок, 9 пропущено**.
  Команда: `SPRING_TEST_MOCKMVC_PRINT=none ./gradlew test --console=plain`.
  В обычном прогоне встретилась существующая гонка при печати SSE-ответа
  MockMvc (`AppLogsControllerTest.StreamingHappyPathTest`,
  `ConcurrentModificationException` внутри `PrintingResultHandler`).
  Этот тест отдельно прошёл; отключена только печать MockMvc, все проверки
  полного suite сохранены. Изменений production-кода сервера логов нет.
- После последней правки защиты имён повторён весь `ru.hgd.sdlc.externalgate.*`: **160 тестов, 0 ошибок**.
- Frontend: `npm test -- --maxWorkers=2 --minWorkers=1` — **2357 passed,
  4 skipped**, 124 файла прошли, 1 пропущен. Первый прогон при высокой
  параллельности выявил таймауты; повтор с двумя процессами прошёл полностью.
- `npm run typecheck` во frontend и e2e — успешно. `npm run build` — успешно.
- E2E: **11 сценариев без автоматических retries**: 7 существующих
  Jenkins/callback/launch/schedule/team и 4 новых — точная передача body/header/query
  и JSON, неизменяемый binding при редактировании адаптера, отсутствие Run и
  HTTP-запроса при missing env, форма на английском и русском.
  Новые сценарии проверены на отдельных H2-стендах inst-32/33 после исправления
  локатора меню настроек. Стенды остановлены после проверок.
- Скриншоты: [ru](../../images/external-gates/jenkins-request-parameters.ru.png),
  [en](../../images/external-gates/jenkins-request-parameters.en.png).
- Миграции данных и схемы БД отсутствуют. Старые конфигурации не переписываются.
