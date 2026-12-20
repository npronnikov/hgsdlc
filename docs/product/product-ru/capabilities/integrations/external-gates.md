---
key: capabilities/integrations/external-gates
title: Jenkins и GitLab CI как внешние гейты
group: Интеграции
order: 27
status: implemented
last_updated: 2026-11-14
id: INT-003
domain: integrations
---

# Jenkins и GitLab CI как внешние гейты

Проверяйте изменения Run во внешней Jenkins job или GitLab CI pipeline и продолжайте Flow в зависимости от результата. Узел `external_gate` запускает проверку, ждёт её завершения и направляет Run по `on_success`, `on_rework` или `on_timeout`.

## Подготовить подключение

Участник команды проекта (кроме `PRODUCT_OWNER`), `ADMIN` или `FLOW_CONFIGURATOR` создаёт адаптер в **настройках проекта → External Gates**. Укажите провайдера, имя, YAML подключения, отдельный секрет и таймаут. Для Jenkins нужны `connection.baseUrl`, `connection.username`, `job.path` и API token пользователя. Для GitLab CI — `connection.baseUrl`, `project.id`, `project.ref` и access token. Проверьте подключение; для запуска адаптер должен быть `ACTIVE`. Для запуска backend обязателен `HGSDLC_SECRET_STORE_ENCRYPTION_KEY`; секреты адаптеров сохраняются в общем зашифрованном Secret Store интеграций. При обновлении ранее созданные ссылки External Gate остаются действительными с прежним ключом.

```yaml
# Jenkins
connection:
  baseUrl: https://jenkins.example.internal
  username: svc-hgsdlc
job:
  path: folder/job-name
```

```yaml
# GitLab CI
connection:
  baseUrl: https://gitlab.example.internal
project:
  id: group/project
  ref: main
```

Секрет вводится в отдельном поле, не в YAML. Параметры Run платформа больше
не передаёт автоматически: имена, включая `HGSDLC_*`, и значения задаются
явно в `request.parameters`. Для режима `CALLBACK`, например:

```yaml
request:
  parameters:
    - name: HGSDLC_RUN_ID
      value: '${run.id}'
      in: body
    - name: REPOSITORIES
      value: '${repositories}'
      in: body
    - name: HGSDLC_CALLBACK_URL
      value: '${gate.callback_url}'
      in: body
```

Параметры можно отправлять в `body`, `header` или `query`. Доступны выражения
из `run`, `env`, `repositories` и `gate`. Старые `job.parameters` и
`project.variables` сохраняют буквальные значения: `${...}` в них не
вычисляется. Для `POLLING` параметр callback URL не нужен.

## Настроить Flow и запуск

```yaml
- id: ci_check
  title: Проверить изменение
  type: external_gate
  adapter:
    type: gitlab # или jenkins
  on_success:
    transition: done
  on_rework:
    transition: implement
    max_loop_count: 2
    keep_changes: true
    session_policy: new_session
  on_timeout:
    transition: failed
```

Укажите действительные ID узлов своего Flow. В ноде задаётся тип провайдера, а не ID конкретного адаптера или его секрет. При одном активном адаптере нужного типа проект выбирает его автоматически; при нескольких выбор нужен в форме запуска. Расписание закрепляет адаптеры при сохранении и проверяет привязки при каждом запуске.

Перед запуском внешней проверки HG SDLC публикует рабочую ветку Run.
Передайте job/pipeline нужные ссылки на ветки через `request.parameters`;
`${repositories}` содержит `repo_url` и `work_branch` для каждого репозитория.
Job/pipeline должен проверить указанную ветку. `project.ref` GitLab выбирает
ref запуска pipeline, а не заменяет checkout ветки Run.

## Получить результат и устранить сбой

| Режим | Поведение |
| --- | --- |
| `POLLING` | Платформа опрашивает Jenkins queue/build или GitLab pipeline до результата либо таймаута. Укажите интервал опроса. |
| `CALLBACK` | Job/pipeline отправляет JSON с `status: success` или `failure` на URL, явно переданный через `${gate.callback_url}`. Требуются сохранённый во внешней системе callback token адаптера, заголовки `Authorization: Bearer hgdcb_…` и уникальный `X-HGSDLC-Event-Id`. |

Для `CALLBACK` задайте доступный внешней системе `HGSDLC_EXTERNAL_GATE_CALLBACK_BASE_URL`. Callback token показывается один раз; при потере ротируйте его и обновите секрет job/pipeline. Успех ведёт по `on_success`, бизнес-отказ — по `on_rework`, таймаут — по `on_timeout` и завершает Run как `FAILED`. Технические ошибки идут к failure-узлу. При неизвестной доставке триггера сначала проверьте Jenkins/GitLab, затем выполните ручной Retry dispatch.

Перед обновлением действующих адаптеров добавьте все ожидаемые параметры
в YAML и завершите активные Run. Их снимки настроек не переписываются;
старый callback-снимок без явного URL будет отклонён до отправки запроса.

В Run → External Gates доступны попытки и журнал HTTP-обменов с замаскированными секретами. При ошибке проверьте права токена, адрес сервера, job/project и доступность callback URL.

## Подробнее

- [Пошаговое руководство с контрактом callback](../../../../user-guide/team-setup/external-gates.md)
- [External API и webhooks](webhooks-external-api.md)
- [Спецификация внешнего гейта](../../../../spec/execution/external_gate/spec.md)
