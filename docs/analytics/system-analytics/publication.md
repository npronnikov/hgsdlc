# Функциональность: Publication Pipeline — публикация в git-каталог

## Что это

Publication Pipeline управляет процессом официальной публикации Rules и Skills во внешний git-репозиторий (каталог). Обеспечивает контроль качества через апрув нескольких рецензентов и автоматический git-workflow (ветка → коммит → push → PR).

## Пользовательские сценарии

### Запрос на публикацию

- Автор (FLOW_CONFIGURATOR) открывает скилл/правило в редакторе
- Нажимает «Submit for Publication»
- Создаётся `PublicationRequest` со статусом `PENDING_APPROVAL`
- Контент скилла/правила версионируется — публикуется конкретная версия

### Апрув публикации

- TECH_APPROVER открывает `PublicationQueue.jsx`
- Видит список запросов в статусе PENDING_APPROVAL
- Просматривает контент, оставляет комментарий, нажимает «Approve» или «Reject»
- При накоплении `required_approvals` апрувов — запрос переходит в `APPROVED`
- Автоматически запускается `PublicationJob`

### Публикация (PublicationJob)

Система автоматически:
1. Клонирует / обновляет каталог-репозиторий (настройки: `catalog.repo_url`, `catalog.default_branch`)
2. Создаёт ветку `publish/<entity_type>/<canonical_name>/<version>`
3. Записывает контент (markdown, yaml, файлы) в соответствующую директорию
4. `git add -A && git commit` с commit message
5. `git push origin <branch>`
6. Если `catalog.publish_mode=pr`: создаёт PR через HTTP API

### Мониторинг

- `PublicationQueue.jsx` показывает статус всех запросов и джобов
- При ошибке джоба: `last_error` доступен для диагностики
- `PublicationPrPollService` периодически опрашивает статус открытых PR

## Статусы PublicationRequest

| Статус | Описание |
|---|---|
| PENDING_APPROVAL | Ожидает апрувов рецензентов |
| APPROVED | Набрано нужное число апрувов, запущен Job |
| REJECTED | Отклонён рецензентом |
| PUBLISHED | Job успешно завершён |
| FAILED | Job завершился ошибкой |

## Статусы PublicationJob

| Статус | Описание |
|---|---|
| PENDING | Создан, ещё не стартовал |
| RUNNING | Выполняется |
| SUCCEEDED | Успешно завершён |
| FAILED | Завершился с ошибкой |

## Конфигурация каталога

Все параметры настраиваются через `Settings.jsx` (admin):

| Ключ | Описание |
|---|---|
| catalog.repo_url | URL git-репозитория каталога |
| catalog.default_branch | Ветка по умолчанию (main/master) |
| catalog.publish_mode | `local` (только коммит) или `pr` (создать PR) |
| catalog.verify_checksum | Проверять checksum при загрузке из каталога |
| catalog.git.ssh_private_key | SSH-ключ для доступа к каталогу |
| catalog.git.username / password_or_pat | Credentials для HTTPS-доступа |
| catalog.local_git.username / email | Git identity для коммитов в workspace |

## Бизнес-правила

- Одновременно может быть только один `PublicationRequest` для комбинации (entity_type, entity_id, version) — unique index
- `required_approvals` по умолчанию = 1; может быть изменено при создании запроса
- После публикации (`PUBLISHED`) — скилл/правило получают `publication_status=PUBLISHED`, `published_commit_sha`, `published_pr_url`
- Если `catalog.repo_url` пуст — публикация недоступна (валидируется перед стартом Job)
- `catalog.publish_mode=local` создаёт только коммит, без push и PR — используется для локальной разработки
- `PublicationPrPollService` опрашивает только PR в статусе OPEN с известным `pr_number`

## Связи с другими функциями

- **Skills / Rules** — являются основными объектами публикации; после публикации получают `publication_status=PUBLISHED`
- **Auth** — автор запроса (`PublicationRequest.author`) и апруверы (`PublicationApproval.approver`) — username пользователей системы
- **Settings** — все git-параметры для работы с каталогом берутся из SettingsService
