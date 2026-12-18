---
version: "2.0"
last_updated: 2026-12-18
---

# Дизайн: исходящие вебхуки проекта

## Поток отправки

`RunNodeTransitionTxService`, `GateTxService`, `PublishPipelineTxService` и сервисы внешних гейтов регистрируют событие через `AfterCommitHookDispatcher`. Он сохраняет задания доставки в текущей транзакции через `HookDispatchService.enqueue(runId, event)`, после commit и освобождения workflow-блокировки вызывает `deliver(ids)`. Незавершённые доставки обрабатывает текущий Scheduler.

Диспетчер загружает запуск, берёт `run.projectId`, проверяет `projects.outbound_webhooks_enabled` и читает из `WebhookRepository` хуки по `(project_id, event)`. Для каждого совпадения он формирует payload, выполняет HTTP-запрос и отдельно сохраняет `outbound_hook_record`. Сбой сериализации, сети или записи истории не распространяется в движок выполнения и не останавливает остальные уведомления. Гейты не зависят от этого переключателя.

## Хранение

`projects.outbound_webhooks_enabled BOOLEAN NOT NULL DEFAULT FALSE` — переключатель проекта. `outbound_hook.project_id` — обязательный FK на проект. Ограничение `UNIQUE(project_id, name)` позволяет использовать одно имя в разных проектах; индекс `(project_id, event)` обслуживает диспетчеризацию.

`outbound_hook_record` хранит результат отправки на уровне запуска. Удаление хука каскадно удаляет его записи. Пустая таблица `run_outbound_hook` сохраняется для чтения устаревших параметров запуска; новые связи не создаются и на доставку не влияют.

Миграция `121-project-outbound-webhooks.sql` сначала удаляет зависимые таблицы `outbound_hook_record` и `run_outbound_hook`, затем прежний глобальный `outbound_hook`. Она удаляет системный ключ `webhooks.outbound.enabled`, добавляет проектный переключатель и создаёт таблицы заново с проектной привязкой. История доставок и старые конфигурации намеренно не переносятся.

## Управление и безопасность

`WebhookController` обслуживает каталог и переключатель по `/api/projects/{projectId}/webhooks/...`. Чтение проверяет `AuthorizationService.requireProjectView`; изменение — `requireProjectWebhookManage`, соответствующий `project_settings_edit`. Операции по hook ID дополнительно сравнивают `hook.projectId` с проектом в URL. История по `/api/runs/{runId}/outbound-records` проверяет `requireRunView`.

`ProjectWebhooksSection` находится в настройках проекта. `useProjectWebhooks(projectId)` загружает переключатель и каталог для выбранного проекта и игнорирует ответы запросов к предыдущему проекту. Глобальная секция вебхуков удалена из платформенных настроек.
