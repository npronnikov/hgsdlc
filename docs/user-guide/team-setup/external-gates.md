# Jenkins и GitLab CI: внешние гейты

Узел `external_gate` запускает Jenkins job или GitLab CI pipeline, ждёт результат проверки и продолжает Flow по `on_success`, `on_rework` или `on_timeout`. Настройки подключения принадлежат проекту; в Flow указывается только тип провайдера. [English version](external-gates.en.md).

## Перед началом

1. Убедитесь, что backend может обращаться к Jenkins/GitLab, а выбранная job или pipeline может проверить ветку Run. При входе в гейт HG SDLC публикует рабочую ветку в remote и передаёт её имя внешней системе.
2. Настройте обязательный `HGSDLC_SECRET_STORE_ENCRYPTION_KEY`, чтобы секреты адаптеров сохранялись зашифрованными в БД после перезапуска backend. Без ключа backend не запустится. Для режима `CALLBACK` задайте также `HGSDLC_EXTERNAL_GATE_CALLBACK_BASE_URL`, доступный внешней системе. См. [локальную установку](../getting-started/local-installation.md#настроить-external-gates) или [Docker Compose](../getting-started/docker-installation.md).
3. Подготовьте Jenkins username и API token либо GitLab access token с доступом к нужному проекту и запуску pipeline. Секрет вводится отдельно от YAML и повторно не показывается.

## Создать и проверить адаптер

Участник команды проекта (кроме `PRODUCT_OWNER`), `ADMIN` или `FLOW_CONFIGURATOR` открывает **настройки проекта → External Gates**, нажимает добавление адаптера и выбирает **Jenkins** или **GitLab CI**. Задайте имя, YAML подключения, секрет, режим завершения и таймаут. Для `POLLING` задайте также интервал опроса. Сохраните адаптер и запустите **Проверить подключение**; для использования при запуске он должен иметь статус `ACTIVE`.

Пример Jenkins YAML (секрет — API token пользователя `svc-hgsdlc`):

```yaml
connection:
  baseUrl: https://jenkins.example.internal
  username: svc-hgsdlc
job:
  path: folder/job-name
```

`job.path` — путь к job, а не полный URL. Дополнительные параметры job можно задать в `job.parameters`; имена `HGSDLC_*` зарезервированы платформой.

Пример GitLab CI YAML (секрет — access token):

```yaml
connection:
  baseUrl: https://gitlab.example.internal
project:
  id: group/project
  ref: main
```

`project.id` принимает числовой ID или `namespace/project`. `project.ref` выбирает ref конфигурации pipeline; проверяемую ветку Run берите из переданных переменных, а не из этого значения. Дополнительные переменные можно задать в `project.variables`, кроме зарезервированных `HGSDLC_*`.

## Добавить узел в Flow

```yaml
- id: ci_check
  title: Проверить изменения в CI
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

Замените `implement`, `done` и `failed` на ID узлов своего Flow. Все три перехода обязательны; `on_rework` ведёт к AI/command-узлу. ID адаптера, секрет и режим завершения в YAML Flow не помещаются. Запустите Flow: при одном активном адаптере нужного типа в проекте он выбирается автоматически, при нескольких выберите нужный в форме запуска. Без активного адаптера Run не создаётся. Расписание закрепляет выбор адаптеров при сохранении и повторно проверяет его перед каждым запуском.

HG SDLC передаёт `HGSDLC_RUN_ID`, `HGSDLC_RUN_BRANCH` и `HGSDLC_REPO_<ALIAS>_BRANCH`. Настройте job/pipeline на checkout переданной ветки, иначе проверка может пройти по `main` вместо изменений Run.
В Jenkins объявите соответствующие строковые параметры job; в `CALLBACK` добавьте также `HGSDLC_GATE_ID` и `HGSDLC_CALLBACK_URL`. GitLab получает эти значения как переменные pipeline.

## Как получить результат

| Режим | Что настроить во внешней системе |
| --- | --- |
| `POLLING` | Дополнительный callback не нужен. HG SDLC сам опрашивает очередь/build Jenkins или pipeline GitLab до результата либо таймаута. |
| `CALLBACK` | Сохраните однократно показанный callback token адаптера в секретах Jenkins/GitLab. На завершающем шаге job/pipeline отправьте результат на полученный `HGSDLC_CALLBACK_URL` с `Authorization: Bearer hgdcb_…` и уникальным `X-HGSDLC-Event-Id`. |

В `CALLBACK` HG SDLC передаёт `HGSDLC_GATE_ID` и `HGSDLC_CALLBACK_URL` как параметры Jenkins job или переменные GitLab pipeline. Токен не передаётся при запуске: внешняя система берёт его из своих секретов. Для общего callback отправьте JSON `{"status":"success","details":{}}` или `{"status":"failure","details":{}}`; [контракт HTTP и коды ответов](../reference/api-and-webhooks.md#external-gate-callback). Если токен потерян, ротируйте его в настройках проекта и обновите секрет job/pipeline. Смена режима завершения действующего адаптера может привести уже ожидающие гейты к таймауту.

Пример шага shell для Jenkins job или GitLab pipeline: передайте `HGSDLC_CALLBACK_TOKEN` из Jenkins Credentials или защищённой переменной GitLab. `origin` должен указывать на репозиторий Run; для нескольких репозиториев используйте соответствующие `HGSDLC_REPO_<ALIAS>_BRANCH` и checkout каждого из них. В `POLLING` блок отправки callback пропускается.

```bash
git fetch origin "$HGSDLC_RUN_BRANCH"
git checkout --detach FETCH_HEAD
set +e
./gradlew test
result=$?
set -e
if [ -n "${HGSDLC_CALLBACK_URL:-}" ]; then
  status=success
  [ "$result" -eq 0 ] || status=failure
  curl --fail-with-body -X POST "$HGSDLC_CALLBACK_URL" \
    -H "Authorization: Bearer $HGSDLC_CALLBACK_TOKEN" \
    -H "X-HGSDLC-Event-Id: ${HGSDLC_GATE_ID}:completed" \
    -H 'Content-Type: application/json' \
    -d "{\"status\":\"$status\",\"details\":{}}"
fi
exit "$result"
```

Успех ведёт по `on_success`. Jenkins `FAILURE`/`UNSTABLE` и GitLab `failed` ведут по `on_rework`; отмена или неизвестный статус могут быть технической ошибкой и идти к failure-узлу. `on_timeout` также завершает Run как `FAILED`, даже если ведёт к terminal-узлу.

## Проверить и исправить проблему

Откройте Run → External Gates: там видны попытки и журнал HTTP-обменов с замаскированными секретами. При `AUTH_FAILURE` проверьте token/права; при `JOB_NOT_FOUND` или `PROJECT_NOT_FOUND` — `job.path` или `project.id`; при недоступности — сеть и `baseUrl`. Если результат отправки триггера неизвестен (`DELIVERY_UNKNOWN`), сначала проверьте внешнюю систему: job/pipeline могла запуститься. Затем используйте ручной Retry dispatch. При `CALLBACK` проверьте доступность callback URL извне и секрет; при `POLLING` — интервал и таймаут.

[К настройке команды](README.md) · [К Flow YAML](../reference/flow-yaml.md) · [К спецификации](../../spec/execution/external_gate/spec.md)
