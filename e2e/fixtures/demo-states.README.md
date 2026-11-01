# Демо-состояния: конфигурации запуска и внешние гейты

Сид `demo-states.mjs` наполняет стенд всеми демонстрационными состояниями двух
фич через реальные API (health-статусы честно вычисляются на чтении).

## Запуск

```bash
# свежий бэкенд (in-memory H2, admin/admin)
cd backend && HGSDLC_SECRET_STORE_ENCRYPTION_KEY="$(openssl rand -base64 32)" \
  SPRING_PROFILES_ACTIVE=e2e SERVER_PORT=18101 ./gradlew bootRun

# сид (из корня репозитория); DEMO_KEEP_ALIVE=1 оставляет fake Jenkins живым
# для кейса WAITING — процесс не завершается, Ctrl+C — остановить
node e2e/fixtures/demo-states.mjs http://127.0.0.1:18101        # обычный прогон
DEMO_KEEP_ALIVE=1 node e2e/fixtures/demo-states.mjs http://127.0.0.1:18101
```

## Что создаётся

**Проекты:** `Demo States` и `Demo States 2` (команда Demo States Team,
адаптеры jenkins с разными сценариями, три флоу).

**Конфигурации запуска** — настройки проекта → «Конфигурации запуска»
и поиск в консоли запуска:

| Конфигурация | Демонстрирует |
|---|---|
| A1 Всё ок | ok / ok / ok |
| A2 Репозиторий не задан | артефакт-репо unset |
| A3 Репозиторий удалён | репо missing (удалён из проекта) |
| A4 Адаптер отключён | binding disabled |
| A5 Адаптер удалён | binding missing (адаптер удалён) |
| A6 / A7 | флоу с открытой draft-версией и deprecated-флоу (видны в каталоге) |
| B1 Второй проект | кросс-проектный поиск по имени/проекту/флоу |

**Внешние гейты** — Runs (6 прогонов, панель «Внешние гейты» у каждого):

| Прогон | Ран | Исполнение |
|---|---|---|
| on-success | completed | `resolved` / on_success |
| on-rework | completed | `resolved` / on_rework + вторая попытка on_success |
| timed-out | failed | `timed_out` / on_timeout |
| failed | failed | `failed` (AUTH_FAILURE, 401 на trigger) |
| cancelled | cancelled | `cancelled` (отмена в ожидании) |
| waiting-live | waiting_external_gate | `waiting` — живой, поллинг идёт |

## Ограничения

- Теги «не опубликован» / «выведен» у конфигурации зависят от того, какую
  версию флоу возвращает `findFirstByCanonicalName` (порядок строк): при живом
  published v0.1 читается она. Сами draft/deprecated флоу видны в каталоге.
- Транзиентные состояния исполнений (`dispatch_pending`, `resolving`,
  `delivery_unknown`) в демо-набор не входят.
- Требуется свежая БД (in-memory): повторный прогон на тех же данных упрётся
  в идемпотентные ключи и уникальность имён — перезапустите бэкенд.
