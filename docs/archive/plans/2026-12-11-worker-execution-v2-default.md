# Worker Execution v2 по умолчанию

Worker v2 становится штатным режимом для `standalone`, `api` и `worker`. Все три роли автоматически обновляют общую схему через Liquibase при запуске. `standalone` по умолчанию регистрирует одного воркера `worker_solo` и использует `/tmp/workspace`.

## 1. Подготовить схему и запуск по ролям

- [x] Подключить общий changelog к запуску приложения. При обновлении сохранить историю, завершить незаконченные Run с записью прежнего статуса в аудит и поставить расписания на паузу. [Changelog](../../../backend/src/main/resources/db/changelog/db.changelog-worker-execution-v2-runtime.yaml) · [Порядок обновления](../../user-guide/operations/upgrading.md#обновление)
- [x] Включить v2 по умолчанию. `standalone` запускает API и локальный исполнитель, `api` назначает запуски удалённым воркерам, `worker` исполняет их. [Выбор компонентов](../../../backend/src/main/java/ru/hgd/sdlc/bootstrap/ApplicationRoleComponentFilter.java#L77)
- [x] Для E2E обновлять временную файловую H2 при обычном старте. Прежние схемы сохранить для исторических тестов через фикстуры в тестовом classpath. [Запуск E2E](../../../testing/e2e/scripts/run-local.sh)

## 2. Задать ID и workspace встроенного воркера

- [x] Объявить явный ID и дефолт standalone в [application.yml](../../../backend/src/main/resources/application.yml). Значение из `HGSDLC_WORKER_ID` имеет приоритет. При обновлении существующей установки сохранить её явно заданный ID.

  ```yaml
  hgsdlc:
    worker:
      id: ${HGSDLC_WORKER_ID:}
      standalone-id: worker_solo
      standalone-workspace-root: /tmp/workspace
  ```

- [x] При первом запуске `standalone` инициализировать UUID workspace и повторно читать его при последующих запусках. Для отдельной роли `worker` требовать явный ID и параметры тома. [Локальный запуск](../../user-guide/getting-started/local-installation.md#запустить-backend) · [Конфигурация роли worker](../../../deploy/k8s-split/roles/worker.yaml)

## 3. Проверить запуск без флагов

- [x] **Миграция.** Запустить приложение на чистой и заполненной PostgreSQL. Проверить сохранность связанных данных, повторный запуск и совместимость с ранее применённой схемой. [Тесты миграции](../../../backend/src/test/java/ru/hgd/sdlc/runtime/WorkerExecutionV2MigrationPostgresTest.java)
- [x] **Standalone.** Запустить один backend без явного `HGSDLC_WORKER_ID` и без флагов. Проверить один `READY`-воркер `worker_solo`, успешный Run с этим владельцем и одну вкладку в мониторинге. После перезапуска на том же workspace сверить прежний `worker_id` и новый `incarnation_id`. Повторить запуск с явно заданным `HGSDLC_WORKER_ID` на отдельной БД и убедиться, что он имеет приоритет.
- [x] **Раздельный запуск.** На отдельной мигрированной БД запустить один `api` и два `worker` с разными ID. Проверить две записи `READY`, назначение и выполнение Run на одном из воркеров и две вкладки в мониторинге. Проверить, что API не зарегистрирован как воркер и что запуск `worker` без своего ID завершается ошибкой конфигурации.

## 4. Удалить переходные флаги

- [x] Удалить `hgsdlc.worker.enabled` и `hgsdlc.worker.schema-v2.enabled` из условий запуска, тестовых конфигураций, переменных окружения, манифестов и актуальных инструкций. Сохранить выбор роли и проверку схемы.
- [x] Повторить проверки standalone и раздельного запуска из предыдущего шага. Выполнить штатные тесты и проверить отсутствие ссылок на флаги в коде и конфигурации. Для PostgreSQL-тестов использовать Docker и убедиться, что они выполнились.

```bash
(cd backend && ./gradlew postgresMigrationTest)
(cd backend && ./gradlew test)
e2e/scripts/run-local.sh -- tests/external-gate-schedule.spec.ts
rg -n 'hgsdlc\.worker\.(enabled|schema-v2\.enabled)|HGSDLC_WORKER_(ENABLED|SCHEMA_V2_ENABLED)' backend/src deploy e2e
```

Шаг завершён, когда тесты проходят и поиск флагов не находит совпадений.

## Результаты проверки

- После подключения автоматических миграций прошли 4 020 backend-тестов, 22 пропущены. Все 9 тестов перехода Worker v2 на PostgreSQL прошли.
- После проверки дефолтного endpoint прошли 26 целевых тестов. Два теста раздельного запуска отдельно прошли на полной схеме v2.
- Собранный JAR запустился с `worker_solo` без заданных ID и endpoint. Перезапуск сохранил привязку workspace и создал новую incarnation. Отдельная БД подтвердила приоритет явного ID.
- `e2e/scripts/run-local.sh --skip-build -- tests/external-gate-schedule.spec.ts` дал 1 проход и 0 ошибок. Оба Run выполнил `worker_solo`. Повтор с унаследованными JVM-параметрами использовал только временную H2 стенда.
