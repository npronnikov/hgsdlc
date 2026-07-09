# Дизайн: project-level шаблоны publication без task_ref в Run

Дата: 2026-07-09

## Контекст

Документ опирается на содержимое ветки `origin/development`, а не на текущую feature-ветку.

На `origin/development` уже есть необходимые базовые механизмы:

- `node_executions.step_summary_json` хранит структурированный итог выполнения ноды.
- `StepSummaryService` извлекает и валидирует `step_summary`.
- `StepContextResolver` уже умеет собирать модель `step + run + env` из сохранённых `step_summary_json`.
- `InstructionTemplateRenderer` уже даёт безопасный FreeMarker-рендеринг для инструкций.
- `RunPublishService` пока использует жёстко заданные шаблоны commit/PR и рендерит их через простой `.replace(...)`.

Это означает, что система уже умеет:

1. сохранять структурированные факты, найденные нодами;
2. собирать эти факты в удобную модель;
3. безопасно рендерить шаблоны.

Следовательно, добавление специальных полей вроде `runs.task_ref` не является архитектурной необходимостью.

## Проблема

Текущий подход со специальным полем в `Run` под частный кейс публикации приводит к неправильной эволюции модели:

- доменная модель `Run` начинает хранить Jira-specific или publication-specific детали;
- под каждый новый кейс будут появляться новые поля вроде `task_ref`, `ticket_number`, `release_label`;
- одна и та же информация будет дублироваться: сначала в `step_summary_json`, потом в отдельном поле `Run`;
- backend начинает знать о частных семантиках, которые должны оставаться на уровне пользовательских инструкций и шаблонов.

Цель — дать проекту возможность управлять форматом publication commit/PR, не вводя новые специальные поля в `Run` и не зашивая в backend знание о Jira, тикетах или иных частных атрибутах.

## Цели

- Поддержать project-level настройку шаблонов для publication commit и PR.
- Использовать уже существующий `step_summary_json` как единственный универсальный канал передачи структурированных данных от нод.
- Разрешить ссылаться в publication templates на данные из `run`, `env` и `step`.
- Не менять checkpoint/handoff/snapshot commits.
- Не вводить специальные поля `Run` под частные publication-атрибуты.

## Не цели

- Нет run-level override на первом этапе.
- Нет настройки шаблонов для checkpoint commit, handoff commit или human-gate snapshot commit.
- Нет автоматического поиска Jira-ключа или другой "магии" по stdout/git diff/feature request.
- Нет попытки построить отдельную универсальную metadata-систему для всех возможных стадий рантайма.

## Предлагаемое решение

### 1. Project-level publication templates

На уровне проекта вводятся три настраиваемых шаблона:

- `publish_commit_message_template`
- `publish_pr_title_template`
- `publish_pr_body_template`

Если проект ничего не задаёт, используются системные дефолтные шаблоны, аналогичные текущему поведению `origin/development`.

На первом этапе это именно **project-level default**:

- один набор шаблонов на проект;
- применяется ко всем run этого проекта;
- run не может его переопределить.

### 2. Источник данных — только publication context

Publication templates рендерятся не из полей `Run`, дополненных специальными атрибутами, а из отдельной read-model:

- `run`
- `env`
- `step`

Эта модель уже концептуально существует в `StepContextResolver`; её нужно использовать как базу для publication rendering.

Пример доступных переменных:

- `run.id`
- `run.flow`
- `run.target_branch`
- `run.feature_request`
- `run.created_by`
- `env.KEY`
- `step.ai_clarify.ticket`
- `step.analysis.issue_key`

Принципиально важно: backend не знает, что такое `ticket`, `issue_key`, `jira`, `release_label`. Это просто поля из `step_summary_json`, на которые ссылается шаблон проекта.

### 3. Явные ссылки на конкретную ноду

Подстановка значений из `step_summary` должна происходить только по явной ссылке на конкретную ноду.

Хорошо:

```ftl
JIRA: ${step.ai_clarify.ticket}
```

Плохо:

- "найди ticket где-нибудь среди step";
- "используй первый попавшийся issue_key";
- "автоматически подбери task_ref".

Это ограничение делает поведение детерминированным и убирает скрытую бизнес-логику из backend.

### 4. Reuse уже существующего шаблонизатора

Для publication templates должен использоваться тот же безопасный подход, что уже есть в `InstructionTemplateRenderer`:

- FreeMarker;
- запрещённые опасные built-in/class resolution;
- строгая ошибка при невалидном шаблоне;
- строгая ошибка при обращении к несуществующей переменной.

То есть publication commit/PR не должны рендериться через `.replace(...)`, если мы хотим поддержать доступ к `step.*`.

## Как этим пользуется проект

### Инструкция ноды

Проект может в instruction конкретной ноды явно попросить извлечь нужный факт и сохранить его в `step-summary.json`.

Пример:

```text
Если в пользовательском запросе найден номер задачи, сохрани его в step-summary.json в поле "ticket".
```

Или:

```text
Если удалось определить идентификатор change request, сохрани его в step-summary.json в поле "change_request".
```

### Project template

После этого project-level шаблон publication commit message может ссылаться на это поле:

```ftl
Runtime publish: run ${run.id}

JIRA: ${step.ai_clarify.ticket}
Flow: ${run.flow}
Target branch: ${run.target_branch}

${run.feature_request}
```

PR title:

```ftl
${step.ai_clarify.ticket}: Runtime run ${run.id}: ${run.flow}
```

PR body:

```ftl
### Initial user request
```text
${run.feature_request}
```

### Context
- Ticket: ${step.ai_clarify.ticket}
- Work branch: ${run.work_branch!''}
- Target branch: ${run.target_branch}
```

## Архитектурные свойства

### Почему это лучше, чем `runs.task_ref`

- Нет денормализации частного атрибута на уровень `Run`.
- Нет привязки доменной модели к Jira или другому внешнему трекеру.
- Нет необходимости в новой миграции БД под каждый новый publication-кейс.
- Уже существующий механизм `step_summary_json` становится единым универсальным каналом передачи структурированных фактов.
- Проект сам управляет форматом публикации, а backend предоставляет только инфраструктуру рендера.

### Почему это лучше, чем "разрешить произвольный commit message у run"

Если дать просто свободный текст commit message на run:

- теряется переиспользуемость на уровне проекта;
- придётся решать, откуда брать значения и как валидировать их наличие;
- шаблоны станут копироваться между run вручную;
- это не решает задачу согласованного project-level формата publication.

Project-level templates дают управляемость и единообразие без разрастания surface area.

## Поведение по ошибкам

Ошибки рендера publication templates должны считаться фатальными для publication.

Фатальные ошибки:

- синтаксическая ошибка в шаблоне;
- ссылка на отсутствующую переменную;
- шаблон отрендерился в недопустимый commit title / PR title, если на этот счёт есть отдельные ограничения.

Почему именно так:

- тихая деградация сделает публикацию непредсказуемой;
- оператор проекта должен сразу видеть, что project-level шаблон настроен некорректно;
- это соответствует already strict поведению существующего `InstructionTemplateRenderer`.

## Обратная совместимость

Для проектов без настроенных шаблонов поведение должно остаться текущим:

- publication commit message формируется по системному дефолту;
- PR title/body формируются по системному дефолту;
- никакие новые обязательные поля в `step_summary` не появляются.

То есть фича полностью опциональна.

## Границы первой версии

В первую версию входят:

- project-level template settings;
- rendering publication commit/PR через `run + step + env`;
- reuse `step_summary_json` как источника значений;
- строгая ошибка при невалидном шаблоне.

В первую версию не входят:

- run override;
- flow-level шаблоны;
- шаблоны для checkpoint/handoff commits;
- специальные helper-функции вроде `firstNonEmptyTicket()` или `findIssueKey()`;
- специальные поля `Run` типа `task_ref`.

## Рекомендация

Архитурно правильный путь для `origin/development`:

1. не вводить `task_ref` и аналогичные publication-specific поля в `Run`;
2. считать `step_summary_json` единственным универсальным механизмом передачи структурированных фактов от нод;
3. добавить project-level publication templates;
4. рендерить publication commit/PR через FreeMarker из модели `run + step + env`;
5. требовать явных ссылок на конкретную ноду и конкретное поле.

Это решение остаётся общим, не заточено под Jira и не загрязняет доменную модель частными интеграционными потребностями.
