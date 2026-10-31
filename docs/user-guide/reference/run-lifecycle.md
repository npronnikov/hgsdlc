# Жизненный цикл Run

Run фиксирует Project, версию Flow, launch parameters, репозитории и режим публикации. После создания runtime подготавливает workspace и исполняет граф по одной ноде.

## Статусы

| Статус | Значение |
|---|---|
| `CREATED` | Run сохранен, запуск еще не начат |
| `QUEUED` | Ожидает доступного execution slot |
| `RUNNING` | Выполняется нода или системная операция |
| `WAITING_GATE` | Ожидается input/approval человека |
| `WAITING_EXTERNAL_GATE` | Ожидается результат Jenkins job или GitLab CI pipeline |
| `HUMAN_TAKEOVER` | Workspace передан человеку |
| `WAITING_PUBLISH` | Выполнение завершено, идет публикация |
| `PUBLISH_FAILED` | Код готов, публикация не удалась |
| `COMPLETED` | Успешно завершен |
| `FAILED` | Flow завершен ошибкой |
| `CRASHED` | Runtime оборвался вне штатного failure path |
| `CANCELLED` | Остановлен пользователем |

## Последовательность

```text
Create → Queue → Prepare workspace → Execute nodes → Gate(s) → Publish → Complete
                              └──────── error/retry/rework ────────┘
```

Runtime клонирует репозитории, материализует Project Rules, settings агента, Skills/Subagents/MCP и создает checkpoint перед попыткой ноды. Все существенные переходы записываются в audit.

## Gates

При `WAITING_GATE` уполномоченный пользователь может отправить input, approve или request rework. Human Approval также позволяет просмотреть changes/diff, задать вопрос агенту и при поддержке начать takeover.

При `WAITING_EXTERNAL_GATE` результат приходит через опрос или callback выбранного проектного адаптера. Попытки и HTTP-обмены видны на странице Run → External Gates; [настройка и диагностика](../team-setup/external-gates.md).

## Retry, recover, repeat

- **Retry node** — вернуть workspace к checkpoint и повторить failed-ноду.
- **Recover** — продолжить Run, оставшийся в recoverable состоянии после рестарта runtime.
- **Retry publish** — повторить только публикацию для `PUBLISH_FAILED`.
- **Сохранить в `failure/<runId>`** — вручную сохранить Git-отслеживаемые и новые неигнорируемые файлы упавшего Run (`FAILED`) в отдельной удалённой ветке. Доступно для режима, отличного от `local`, пока каталог Run существует и не очищен, а хотя бы у одного репозитория задан `repoUrl`. Код ошибки, состояние публикации, failed-нода и checkpoint не ограничивают действие. Результат показывается по каждому репозиторию; при частичной отправке используйте **Повторить push**. Действие не меняет статус Run, публикацию или доступность Retry node.
- **Repeat run** — создать новый Run с параметрами предыдущего; нужен после очистки workspace.

## Publish modes

- `branch` — подготовить изменения в ветке.
- `direct_push` — отправить изменения непосредственно в выбранную ветку.
- `pr` — создать ветку/commits и Pull Request.
- `local` — legacy-режим старых Run.

Доступные режимы зависят от SCM и настроек Project. Для multi-repository Run публикация выполняется по каждому workspace; проверяйте итог по всем репозиториям.

Снимок ошибки сохраняется вне обычного пути публикации: он не создаёт PR и не переводит Run в `WAITING_PUBLISH`. Следующий снимок дописывает историю ветки `failure/<runId>`, сохраняя предыдущий SHA достижимым. Повтор push использует уже захваченный SHA, а не текущее состояние файлов. Очистка рабочего каталога по обычному сроку хранения или из-за нехватки места может удалить неотправленный локальный снимок; ранее отправленная удалённая ветка остаётся в Git.

## Наблюдаемость

На странице Run доступны дерево нод, node log, audit, artifacts, changes/diff и параметры запуска. Для диагностики всегда сопоставляйте `errorCode`, сообщение, последнюю audit event и лог конкретной попытки.

[Назад: API и webhooks](api-and-webhooks.md) · [Далее: ошибки](errors.md) · [К справочнику](README.md)
