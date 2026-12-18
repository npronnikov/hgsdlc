---
version: "1.0"
status: implemented
last_updated: 2026-11-12
---

# Дизайн: явные параметры Jenkins и GitLab

Реализация [спецификации](spec.md): существующий контекст `run`/`env`,
разрешение значения параметра и формирование body/header/query только
при запуске Jenkins job или GitLab pipeline. Объект run не меняется;
добавлены отдельные repositories и gate.

Действующий порядок приёма callback и выполнения запросов описан в [дизайне внешнего гейта](../external_gate/design.md#приём-callback-и-исполнение-гейта).

## Исходная основа до расширения

| Компонент | Текущее поведение |
|---|---|
| `JenkinsGateConfig` | Хранит `Map<String, String>` параметров job |
| `JenkinsExternalGateProvider` | Читает `job.parameters`, преобразует значения через `String.valueOf`, добавляет `HGSDLC_*` и form-encoding |
| `StepContextResolver` | Собирает `step`, `env` и пять полей `run`; репозиториев в модели нет |
| `InstructionTemplateRenderer` | Использует FreeMarker 2.3.34 с запретом `?api` и создания классов |
| `ExternalGateBindingService` | Закрепляет YAML адаптера в неизменяемом binding при создании Run |
| `ExternalGateDispatchWorker` | Собирает ограниченный run context и вызывает provider; исключение при сборке trigger сейчас не классифицируется как ошибка параметров |
| `AiInstructionEnvVarScanner` и frontend `envVariables.ts` | Ищут env в AI-инструкциях, не учитывают параметры адаптеров |
| `ExternalGateRedactor` | Маскирует известные headers и отдельные формы секретов; этого недостаточно для произвольных новых form/query-параметров |
| `ExternalGatesSection` | Редактирует YAML соединения и отдельные completion/secret-поля |

Ссылки на основную реализацию:

- [Jenkins provider](../../../../backend/modules/integrations/src/main/java/ru/hgd/sdlc/adapters/externalgate/jenkins/JenkinsExternalGateProvider.java).
- [Контекст шаблона](../../../../backend/modules/orchestration/src/main/java/ru/hgd/sdlc/application/execution/service/StepContextResolver.java).
- [Dispatch worker](../../../../backend/modules/orchestration/execution/src/main/java/ru/hgd/sdlc/application/externalgate/service/OwnedExternalGateWorker.java).
- [Форма адаптера](../../../../frontend/src/domains/project/settings/ui/ExternalGatesSection.tsx).

## Модель контекста

Использовать существующую модель `StepContextResolver`, не расширяя её.
Для адаптера вызвать `resolve(run, null)` и передать в renderer только
`run` и `env` из результата, дополнив отдельными `repositories` и `gate`. При `flowModel = null` resolver не загружает
историю шагов; `step` в контекст параметров адаптера не передаётся.
JPA-сущности и сервисы не становятся доступными внутри шаблона.

```text
run
  id, flow, target_branch, feature_request, created_by
env: Map<String, JSON value>
repositories: List<{repo_url: string, work_branch: string}>
gate: {id: string, callback_url: string}
```

`env` читается из `RunEntity.environmentJson` по существующим правилам.
Для проверки перед созданием Run использовать те же планируемые поля Run
и env, а также выбранные URL репозиториев и вычисленные рабочие ветки;
для отправки — сохранённый Run и `run_repositories` в порядке выбора.
До создания попытки проверка использует UUID нулевого значения для gate.id
и URL той же структуры; при dispatch — фактический execution ID и callback URL.
Это не тестовый Run: run/env/repositories содержат фактические входные данные.

Общий builder для всех потребителей не вводится. Контексты AI/command,
публикации, подтверждения гейта, takeover и failure snapshot сохраняют
существующую структуру. Локальное добавление `work_branch` в шаблонах
публикации не переносится в контекст параметров Jenkins.

## Конфигурация и совместимость

Добавить типизированную модель нового поля:

```java
record RequestParameter(String name, String value, Location in) {
    enum Location { BODY, HEADER, QUERY }
}
```

Конфигурация содержит исходный `value`; resolver создаёт новый неизменяемый
список с подготовленными строками для транспортного кодирования. JSON-коллекция
в результате хранится как компактная JSON-строка, без URL encoding.

Jenkins provider разрешает корневую секцию `request`, строго валидирует
`request.parameters` и сохраняет legacy `job.parameters` отдельно. GitLab
принимает тот же контракт, body-параметры становятся переменными pipeline,
legacy `project.variables` остаются буквальными. Frontend JSON Schema обновляется тем же
контрактом. Существующий REST CRUD продолжает передавать `configYaml`.

Параметры редактируются только в YAML. Отдельная форма, промежуточная
модель строк и сериализация между представлениями не нужны. Frontend
передаёт исходный `configYaml`, не переносит legacy `job.parameters`
в `request.parameters` и не меняет буквальный смысл значений.

Коллизии проверяются после объединения обоих источников. Автоматического
перезаписывания значения из одной секции другой нет.

## Разрешение значения с сохранением типа

Нельзя сериализовать список/объект в `${env.OPTIONS}` простым вызовом
`renderTemplate(...): String`: обычная строковая интерполяция FreeMarker
не превращает sequence/hash в JSON.

Новый `ExternalGateParameterValueResolver` выполняет следующие действия:

1. Компилирует значение и проверяет разрешённый синтаксис.
2. Если AST содержит ровно одну интерполяцию без окружающего текста,
   вычисляет выражение в изолированном FreeMarker Environment и получает
   исходный `TemplateModel`.
3. Разворачивает только разрешённые scalar/sequence/hash в JSON-совместимые
   Java-значения. Неподдерживаемый объект или отсутствующее значение — ошибка.
4. Строки сохраняет; числа и boolean переводит в машинный формат;
   list/map сериализует общим JSON-сериализатором.
5. Для обычного или составного текста выполняет один проход строкового
   рендера. Встроенные list/map в таком тексте отклоняются, а не сериализуются
   через `toString()`.

Выделение единственного выражения основано на грамматике/AST FreeMarker,
а не регулярном выражении между первой `${` и последней `}`. Учитываются
вложенные выражения, кавычки, литералы с `}` и несколько интерполяций.
Нативное значение можно получить через внутреннюю capture-директиву в
изолированном Environment; она не является публичной функцией шаблона и не
принимает пользовательский код для повторного исполнения.

Adapter-валидатор допускает необходимые операции чтения: поля/индексы,
литералы, скалярные операции, `!`/`??`, `?filter`, `?first`, `?size`, `?join`,
`?map`, `?c` над разрешённой моделью. Lambda в filter/map ограничена
выражениями чтения и сравнения. Директивы, макросы, диапазоны неограниченной
длины, template loading, `?eval`, `?interpret`, `?new` и `?api` запрещены.
Проверка не должна полагаться на поиск строк: используется разбор синтаксиса.
Существующий полный язык инструкций Flow этим ограничением не сужается.

Для строкового рендера параметров заданы детерминированные number/boolean
форматы, Locale.ROOT и UTC. Изолированная конфигурация использует
SimpleObjectWrapper, запрещает API/создание классов и логирование шаблонных
ошибок. Она не меняет `InstructionTemplateRenderer` и форматирование инструкций.
Результат не подаётся в renderer повторно. Доступ к времени, диапазонам и
исполняемым директивам исключён allowlist-проверкой AST. Два зависящих от
FreeMarker 2.3.34 reflection-accessor изолированы в `ParameterTemplateInspector`;
при обновлении библиотеки обязательны тесты разрешённого и запрещённого синтаксиса.

Для JSON использовать стандартную сериализацию без pretty-print. Не вызывать
`?json_string` на списке: этот builtin экранирует строку, а не сериализует
произвольную структуру. Для header включить ASCII escaping JSON; для body/query
использовать UTF-8. Тип нативного значения сохраняется до выбора сериализатора.

Ограничения [`json_string`](https://freemarker.apache.org/docs/ref_builtins_string.html#ref_builtin_json_string)
объясняют, почему сериализация коллекций находится в Java-слое, а пользователь
указывает обычный плейсхолдер, например `${env.OPTIONS}`, если это значение
env уже содержит список или объект. Новые переменные для этого не создаются.

## Проверка запуска и подсказки переменных

Расширить существующий preflight адаптеров metadata-полями для каждой
`AdapterOption`: `referenced_env_keys: string[]` и
`parameter_locations: ["body", "header", "query"]` для Jenkins и GitLab. Для
провайдера без новой возможности `parameter_locations` — пустой список.
Передавать только имена зависимостей, без значений и полного configYaml.
После выбора конкретного адаптера frontend объединяет его env-подсказки
с существующими env Flow. Вкладки run launch, Flow Debug и schedule используют
общую функцию объединения, без копирования старого AI-only scanner.

Статическое извлечение literal-ссылок `env.KEY`/`env["KEY"]` нужно только для
подсказок. Fallback и вычисляемые ключи корректно проверяются серверным
вычислением, а не набором regex-required переменных.

В настройках адаптера под YAML разместить одну закрытую по умолчанию
секцию «Пример YAML и доступные переменные»: пример `request.parameters`
с body/header/query и значением по умолчанию, затем статическую справку
переменных по образцу `TemplateEditor` в
[ProjectSettingsPage](../../../../frontend/src/domains/project/settings/ui/ProjectSettingsPage.tsx).
Переиспользовать оформление раскрываемого блока `<details>`, группы и код
плейсхолдеров. Содержимое справки ограничить существующим контекстом адаптера:
`run.id`, `run.flow`, `run.target_branch`, `run.feature_request`,
`run.created_by`, `${env.NAME}` / `${env["KEY"]}`, `${repositories}`,
`${gate.id}` и `${gate.callback_url}`. `step` недоступен; gate здесь содержит
только ID и callback URL попытки внешнего гейта, не модель human gate.

Пользователь вводит имя параметра и значение вручную. Справка не является
picker или каталогом для выбора; дополнительный endpoint каталога переменных
для неё не нужен. Произвольные env-ключи вводятся в выражении; их
доступность проверяет backend по фактическому контексту Run.

Перед созданием Run уже вычисляются ID, Flow, целевая ветка, запрос
пользователя, автор и env. Построить существующий контекст из этих фактических
планируемых значений и выполнить тот же resolver для выбранных адаптеров.
Не создавать тестовый Run и не обращаться к Jenkins. Проверка проходит до
побочных действий подготовки workspace; финальная проверка выбранной версии
адаптера и атомарный commit Run/bindings выполняются под существующими блокировками.
Если адаптер успел измениться, проверяется именно YAML, попадающий в binding.

Обновить общую точку создания Run, чтобы это действовало для UI, внешнего API,
профилей и cron. При каждом фактическом старте расписания выполняется полная
проверка. Профиль не хранит
копию разрешённого набора: он содержит входные значения запуска.

## Подготовка запроса и dispatch

```text
binding.configYaml + Run context
  → разбор legacy и request.parameters
  → typed resolution новых value
  → проверка имён, типов, размеров и коллизий
  → legacy body + resolved body/query/headers (без неявных HGSDLC_*)
  → актуальная авторизация и crumb
  → повторная проверка конфликта с фактическим crumb header
  → beginDispatch / POST / существующая обработка ответа
```

Новый application-service разрешает значения; Jenkins provider получает
готовые строки и отвечает только за протокол. Расширить `TriggerContext`
разрешёнными пользовательскими параметрами с пустым набором по умолчанию
для существующих провайдеров.

Form body строится через существующий encoder после разрешения значений;
query — отдельным URI/query builder с одним UTF-8 encoding. Не конкатенировать
отрендеренные значения напрямую в URL. Header names сравнивать
регистронезависимо. Header-value не пропускать через URL encoder.

Jenkins сохраняет стандартный
[`buildWithParameters`](https://www.jenkins.io/doc/book/using/remote-access-api/#submitting-jobs).
Коллекция — JSON внутри одного form/query/header значения, не изменение
Content-Type всего запроса. Дубли body/query отклоняются заранее, чтобы
не зависеть от порядка обработки параметров внешним сервером.

В `ExternalGateDispatchWorker` ошибки подготовки обрабатывать до POST через
`technicalFailure`. Сейчас сборка trigger находится вне блока обработки
доставки: нельзя оставлять исключение resolver в пути бесконечного повторного
сканирования pending execution. Ошибка конфигурации не является
`DELIVERY_UNKNOWN`; этот статус остаётся для потенциально отправленного POST.

## Восстановление без миграций

Схема БД и существующие данные не меняются. Используются уже сохранённый
`RunExternalGateBindingEntity.configYaml` и входные поля Run. Для flow,
target_branch, feature_request, created_by и environment_json установлен
JPA `updatable = false`: это ограничение UPDATE, не изменение структуры БД.

Resolver допускает только детерминированные операции над JSON-моделью.
Повторный dispatch после рестарта или безопасного retry получает тот же набор
из binding и Run; live-конфигурация адаптера не подменяет binding. Отдельного
шифрованного снимка, нового codec и записи результатов рендера в БД нет.
Авторизация, crumb и системные gate-поля вычисляются обычным путём.

Существующие правила claim/beginDispatch/DELIVERY_UNKNOWN не меняются.
Waiting/terminal записи не отправляются повторно; новый execution после
rework использует те же пользовательские входы своего Run.

## Ошибки и журнал

| Код причины | Условие |
|---|---|
| `REQUEST_PARAMETER_INVALID` | Неверная схема, имя, placement или тип YAML |
| `REQUEST_PARAMETER_CONFLICT` | Коллизия body/query либо header |
| `REQUEST_PARAMETER_RESERVED` | Системное имя или управляемый заголовок |
| `TEMPLATE_SYNTAX_ERROR` | Ошибка FreeMarker или запрещённая конструкция |
| `TEMPLATE_VAR_UNRESOLVED` | Нет env или поля Run |
| `TEMPLATE_CONTEXT_UNAVAILABLE` | Невозможно получить контекст существующего Run |
| `PARAMETER_VALUE_TYPE_INVALID` | Коллекция внутри составного текста или неподдерживаемый тип |
| `REQUEST_PARAMETER_LIMIT_EXCEEDED` | Превышение размера конфигурации/запроса |

REST сохранения/запуска сохраняет HTTP 400 и `error.code = validation_error`.
Причины передаются в существующем `details.errors` с кодом, node/adapter,
именем и `in`; без значений. У runtime execution используются те же коды
причин, техническое завершение и существующий failure route.

`ExternalGateRedactor` должен работать с разобранными form/query/headers и
metadata новых параметров. Для каждого нового параметра значение заменяется
маркером до записи журнала. Legacy/system поля сохраняют существующий
контракт журнала. Нельзя менять объект реального запроса маскированной копией.

`JdkExternalHttpTransport` использует безопасное представление URL без query
значений и userinfo. Исходные исключения не прикрепляются как cause, поскольку
они могут содержать URL или значение заголовка. Ошибки FreeMarker содержат
только код и расположение параметра, без исходного шаблона и результата рендера.

## Frontend

Изменения затрагивают `ExternalGatesSection`, `adapterYamlSchemas`,
`externalGatesApi`, общие env helpers и формы run launch/debug/schedule.

- Единственный редактор параметров — YAML с существующей JSON Schema.
- Под YAML для Jenkins — одна закрытая по умолчанию раскрываемая секция
  «Пример YAML и доступные переменные»: пример `request.parameters` с `name`, `value`, `in`
  для body/header/query и fallback `${env["KEY"]!"text value"}`.
- В той же секции под примером — справка переменных: существующие
  поля run и обращение к env по имени.
- Подстановку и сериализацию значения выполняет backend.
- YAML сохраняет исходный текст выражений; отдельной формы и её состояния нет.
- Подписи и пояснения добавляются одновременно в ru/en локали.

## Проверки реализации

| Уровень | Существенные проверки |
|---|---|
| Context unit | Точное совпадение с существующими run/env; отсутствие новых полей и step в модели адаптера; контекст планируемого и сохранённого Run |
| Resolver unit | Native string/boolean/number/list/map из существующего контекста; empty collections; fallback; отсутствующие поля run/env; сложные кавычки/скобки; literal JSON; запрет повторного рендера; ограничения языка |
| Provider unit | Декодированное значение body/query; кодирование ровно один раз; header-case; body/query conflict; системные имена; динамический crumb; размеры |
| Dispatch/DB | Повторное вычисление новым сервисом из сохранённых Run/binding; изменение live-адаптера не меняет запрос; ошибка resolver до POST; failure route; существующие recovery/claim/retry guards |
| Launch integration | Один контракт UI/API/профилей/cron; имена env из выбранного адаптера; optional fallback; отсутствие Run при ошибке; защита от изменения адаптера перед binding |
| Redaction | Form, query, headers, URL transport exception, вложенные причины и сообщения renderer; реальные отправленные значения при этом не изменены |
| Frontend | Добавление/удаление; произвольное имя; ручной ввод текста и плейсхолдеров; справка существующих run/env под значением как в шаблонах коммитов; body/header/query; legacy roundtrip; invalid YAML; отсутствие picker, тестового контекста и source/JSON переключателей |
| E2E fake Jenkins | Запись headers/query/body; текст и подстановки существующих run/env; JSON-значение из env одним параметром; missing env без trigger; polling/callback и безопасный retry |

Команды при реализации: полный `cd backend && ./gradlew test`,
`cd frontend && npm test`, `cd frontend && npm run typecheck`, production build
и целевой Jenkins E2E. Проверки DB следуют текущему подходу проекта с H2.
После реализации обновить пользовательские руководства External Gates и
Runtime Variables, снимки UI и статусы связанных спецификаций.

## Порядок внедрения

1. Подключение существующих run/env к адаптеру без расширения контекста.
2. Строгая схема и resolver нативных значений; совместимость legacy.
3. Валидация запуска, preflight metadata и frontend env hints.
4. Детерминированное восстановление из существующих данных, dispatch, transport encoding и redaction.
5. Таблица параметров, справка переменных под значением и roundtrip YAML.
6. Полные проверки и документация. Включение новой возможности только после
   готовности всех путей запуска; частичный rollout с одним лишь UI не допускается.

## Callback и переход на явные параметры

В CALLBACK сохранение адаптера, проверка запуска и dispatch требуют параметр
с единственным выражением `${gate.callback_url}` (допускается bracket-синтаксис).
Проверка опирается на разобранное FreeMarker-выражение: буквальная строка,
содержащая имя переменной, не считается callback-параметром.
Frontend добавляет явную строку при выборе режима и сохраняет уже настроенное
имя/место. Невалидный YAML не затирается. В POLLING callback_url пустой.

Авторизация, Content-Type и crumb остаются в провайдере. Новый код не добавляет
run ID, ветки, gate ID или callback URL вне YAML. Старые адаптеры требуют явного
обновления параметров; bindings активных Run не переписываются. Завершить такие
Run следует до обновления. Старый callback-binding без URL завершится технической
ошибкой до отправки, а не будет ждать недостижимый callback.

В журнале GitLab новые body-параметры маскируются внутри массива variables,
заголовки/query — тем же механизмом, что у Jenkins. Эмуляторы в tools печатают
body/headers/query, форматируют JSON репозиториев и маскируют секретные поля.
