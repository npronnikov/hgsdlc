# Ошибки и диагностика

Начинайте с карточки Run: статус → failed-нода → `errorCode` и message → Node log → audit. Не перезапускайте вслепую ошибку конфигурации.

## Ошибки Flow и данных

| Код | Что проверить |
|---|---|
| `INVALID_FLOW_SNAPSHOT` | Опубликованная версия и snapshot Run |
| `UNSUPPORTED_NODE_KIND` | `type` ноды |
| `INVALID_ROUTING_TYPE` | `routing_type` AI-ноды |
| `INVALID_TRANSITION` / `TRANSITION_NOT_FOUND` | handler и target node ID |
| `MAX_LOOP_COUNT_EXCEEDED` | Выход из цикла и `max_loop_count` |
| `MISSING_EXECUTION_CONTEXT` | required artifact и достижимость producer |
| `PATH_POLICY_VIOLATION` | Путь вышел за разрешенную область |
| `GLOB_RESULT_TOO_LARGE` | Слишком широкий glob |
| `NODE_VALIDATION_FAILED` | Produced artifacts/expected mutations |
| `NODE_SUMMARY_VALIDATION_FAILED` | Route или response schema результата |
| `TEMPLATE_SYNTAX_ERROR` | FreeMarker-синтаксис |
| `TEMPLATE_VAR_UNRESOLVED` | Нет runtime variable; добавьте guard |

## Агент и расширения

| Код | Что проверить |
|---|---|
| `UNSUPPORTED_CODING_AGENT` | Поддерживаемое имя агента |
| `CODING_AGENT_MISMATCH` | Совпадение Flow, Skill/Subagent и runtime agent |
| `RUN_MODEL_UNAVAILABLE` | Модель доступна текущему аккаунту агента |
| `SKILL_NOT_FOUND` | ID, version, status и scope Skill |
| `SUBAGENT_NOT_FOUND` | ID, version, status и scope Subagent |
| `MCP_REF_NOT_FOUND` | MCP-сервер с указанным именем и его эффективную конфигурацию для проекта |
| `MCP_REF_DISABLED` | Включён ли эффективный сервер; выключенная проектная настройка перекрывает глобальную |
| `MCP_CONFIG_MATERIALIZATION_FAILED` | MCP config, secrets и template preview |
| `ACP_PROCESS_START_FAILED` | CLI установлен, launch command и auth |
| `ACP_TIMEOUT` | Node log, сеть, размер задачи и timeout |
| `AGENT_SESSION_RESUME_FAILED` | Сохранность session/workspace; попробуйте new session |

## Git, workspace и команды

| Код | Что проверить |
|---|---|
| `CHECKOUT_FAILED` | Git URL, credential, branch, CA и сеть |
| `COMMAND_EXECUTION_FAILED` | Command, рабочий каталог и exit code |
| `CHECKPOINT_CREATION_FAILED` | Свободное место и права workspace |
| `REWORK_BASELINE_MISSING` | Артефакты предыдущей попытки |
| `ACP_PATH_DENIED` | Агент обращается вне run workspace |

## Состояние воркера

| Код или состояние | Что проверить |
|---|---|
| `503 run_worker_unavailable` при создании Run | В «Настройки → Мониторинг» есть готовый воркер с подходящим профилем. Он применил актуальную ревизию настроек |
| `503 run_worker_unavailable` при чтении файла, diff или лога попытки | Доступен воркер-владелец из карточки Run, он обслуживает свой workspace |
| `RUNTIME_CRASHED` | Прерванное исполнение сверено. Для допустимого Run выберите Recover, для Debug Run проверьте доступность checkpoint для продолжения |
| `PUBLISH_INTERRUPTED` | Публикация прервана. Проверьте вкладку публикации и повторите её после возвращения владельца |
| `STOPPING` | Команда сохранена. Проверьте доступность владельца и состояние остановки процессов |

Порядок действий для воркера, который остаётся в `STARTING` после аварии, описан в [документации развёртывания](../../../deploy/k8s-split/README.md#наблюдение).

## Когда повторять

Retry оправдан для transient ACP timeout/request failure и временной ошибки команды. Исправьте Flow/Settings перед retry для отсутствующей зависимости, неверного template, route или path policy. `retry_policy` работает только для кодов из runtime allowlist.

Если workspace уже очищен, продолжение, node retry и решение gate невозможны. Отмените зависший Run при необходимости и запустите Flow заново.

## Системная проверка

```bash
curl -fsS http://127.0.0.1:8080/actuator/health
docker compose --env-file deploy/.env.prod -f deploy/compose.prod.yml logs --tail=200 backend
```

Для локального запуска backend log находится также в `logs/app.log` относительно рабочего каталога backend.

[Назад: жизненный цикл Run](run-lifecycle.md) · [Далее: глоссарий](glossary.md) · [К справочнику](README.md)
