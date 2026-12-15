# Приёмка кластерной конфигурации

## Штатный переход

- На PostgreSQL 16 проверен первый старт standalone с пустой базой и с базой на схеме `master` из `5cd4e4b7`. Из второй базы удалены четыре прежних Run. Проекты, определения расписаний и настройки SCM и MCP сохранены. Расписания приостановлены. Следующий старт сохранил новый Run и прежнюю запись Liquibase о переходе. [Детали проверки миграции](../superpowers/plans/2026-12-15-cluster-data-migration/plan.md)
- Общий старт на PostgreSQL проверяют тесты миграций и тесты ролевых приложений. На Linux с нативным супервизором выполнены пять split HTTP-сценариев без пропусков. [Проверки CI](../../.gitverse/workflows/ci.yml)
- В раздельном Compose проверены чистый bootstrap и переход со схемы `master` из `5cd4e4b7` на временной PostgreSQL. В контейнерах ролей использовались JAR из `5072a2632`. На пустой БД первая реплика API создала администратора при нуле воркеров. На заполненной БД она стала готова после очистки четырёх Run, сохранила проект и поставила расписание на паузу. Затем штатный набор поднял два API и два воркера в `READY`. При повторном запуске на чистом стенде запись Liquibase о переходе осталась одна. [Команды Compose](../user-guide/getting-started/docker-installation.md#обновление-раздельной-установки)
- На standalone JAR из `5072a2632` выполнено восстановление на отдельной PostgreSQL 16.13. После штатной остановки исходной установки сделаны дамп штатным скриптом и tar-архив workspace. На пустой целевой БД восстановлены права, исходные ID и привязка тома. Существующий пользователь вошёл, проект, опубликованный Flow, прежний Run, аудит и файлы workspace открылись. Новый Run завершился в `COMPLETED`. История Liquibase совпала с исходной. [Команды восстановления](../user-guide/operations/backup-and-restore.md#восстановление)
- Для Kubernetes локально развёрнуты в YAML оба bootstrap-варианта, варианты обновления с нулём воркеров и полные наборы. У воркеров Liquibase выключен. Bootstrap-секрет есть только в overlay чистой установки. [Проверка манифестов](worker-execution-v2-kubernetes-baseline.md#манифесты-текущей-поставки)

Команды установки, перехода и восстановления собраны в эксплуатационном руководстве. Тег опубликованного комплекта и приёмку образов фиксирует чеклист выпуска. [Эксплуатационное руководство](../user-guide/operations/README.md) · [Чеклист выпуска](release-checklist-cluster-configuration.md)

## Историческая приёмка раздельных модулей

Исходный код версии для этой приёмки — `7106e95f0ba0dc7f3e9287e969b714654c5ccfc1`. Java 21, Gradle 8.8 и Qwen Code 0.20.1. Локальные стенды использовали Docker Desktop и Kubernetes на `linux/arm64`.

Ниже приведены результаты этой ревизии, включая действовавший на ней порядок подготовки БД. Для текущей поставки используйте [штатный переход](#штатный-переход).

## Артефакты

| Вариант | Docker target | SHA-256 `/app/app.jar` |
| --- | --- | --- |
| API | `api-runtime` | `5a13f6b4461ce46627b7e32a57b726797eba1d218fef7c567ce52ae85d583cdf` |
| Worker | `worker-runtime` | `28b3ed0f7bfa61a64131087b109cbe75f9faf798590c5afe4e6e87d6043f8d70` |
| Standalone со SPA | `runtime` | `032072dbe51895fc2853cbb0e273226641632f862c92a5b2914ca7a30d41ec47` |

Образы `linux/arm64` с точной ревизией в OCI label.

| Образ | ID |
| --- | --- |
| API | `sha256:126497e7ac0d72eecf30db27b034e1b4daf753bc97c3fd318ece80e8d649923e` |
| Worker | `sha256:a5a7acad436fd3e34c476ad5f058be336f6a4097a8917279e672303696b08bf7` |
| Standalone | `sha256:d707ee7cd3fa0ed95c1967d4406d1647e9e06ad57b3ea889f2c74b3ae19db374` |
| Frontend для Compose | `sha256:f6c7d03caac91c3db5e23ca97d73e1ba4ae2ea28e17705d7d9a36ac9440afcaa` |
| Frontend для Kubernetes | `sha256:07e2432db29e291780d2d8fbf67b678e4a9cf9c8903cf19319272d609ce38bd8` |

`deploy/tests/verify-backend-jars.py --standalone-image` проверил главные классы, данные сборки и содержимое `BOOT-INF/classes` и вложенных библиотек. У API проверены Java 21, единственный файл `/app/app.jar` и отсутствие Git, Node, Qwen и supervisor. Для проверки запущенных Pod и контейнеров использованы образы с общей ревизией. Сверены идентификаторы образов и контрольные суммы JAR внутри работающих ролей.

## Проверки выпуска

- Граф compile, runtime и test classpath проверен `./gradlew :verifyBackendModuleGraph`. Полный backend-прогон и точные пропуски приведены ниже. Тесты `ApiV2ModuleContextPostgresTest` и `WorkerV2ModuleContextPostgresTest` выполнены на настоящем PostgreSQL.
- Playwright прошёл семь сценариев на изолированном H2-стенде с обычным `:bootRun`. Использована проверенная SPA из предыдущей сборки с теми же исходниками frontend. Проверены чтение и запись файла Run, Stop, submit и доработка Gate, чат Assistant, сохранение привязки External Gate при запуске по расписанию и запуск Product Owner по расшаренному профилю. Полный Vitest завершился с 2 654 прошедшими тестами и четырьмя пропусками. Typecheck прошёл. Полный lint завершился без ошибок с 19 предупреждениями в существующих файлах.
- Linux native. Прошли 182 Java-теста и 36 Rust-тестов без пропусков. Для Rust 1.84.0 прошли форматирование, Clippy с `-D warnings`, release-сборка и `self-check`. Исходники Rust и проверка CI совпадают с ревизией `11b1c186`, на которой выполнен прогон Rust. Java-классы собраны на хосте и запущены в Linux из точного образа worker. Проверены те же выборки и XML-отчёты, что в `.gitverse/workflows/ci.yml`.

```bash
cd backend
./gradlew --offline --console=plain --max-workers=2 -PskipFrontend=true \
  -PbuildCommit=7106e95f0ba0dc7f3e9287e969b714654c5ccfc1 \
  :core:test :api:test :worker:test :test :verifyBackendModuleGraph :postgresMigrationTest --continue
```

| Набор | Прошло | Пропущено |
| --- | ---: | ---: |
| Standalone и кросс-ролевые тесты | 3853 | 23 |
| Core | 102 | 0 |
| API | 36 | 0 |
| Worker | 188 | 0 |
| Миграции PostgreSQL | 18 | 0 |

Из 23 пропусков в корневом наборе 20 относятся к условиям Linux или к настройкам native supervisor. Два теста требуют учётных данных GitVerse, один — параметров воспроизведения Qwen. Для Linux выполнен отдельный прогон. Стендовая приёмка использует локальные Git и inference и запускает штатные Qwen Code и process supervisor из образа.

```bash
testing/e2e/scripts/run-local.sh --skip-build -- tests/run-code-editor.spec.ts tests/run-lifecycle-cancel.spec.ts \
  tests/gate-rework.spec.ts tests/assistant/assistant-chat.spec.ts tests/external-gate-schedule.spec.ts \
  tests/gate-human-input.spec.ts tests/product-owner-profile-journey.spec.ts --retries=0
```

## Запуск и замена реплик

- **Standalone.** Штатный запуск на пустой PostgreSQL создал первого администратора. После входа доступны SPA и версия `2.4.0` с SHA сборки. Qwen, self-check supervisor и освобождение блокировки Liquibase проверены. Остановка с `SERVER_SHUTDOWN=graceful` завершилась штатно. Тот же JAR приняли `isValidJar` в npm CLI и `read_backend_artifact` в дистрибуции.
- **Compose 2×2.** После bootstrap с одним API и без воркеров запустились два API и два воркера в `READY`. На каждом завершилось по одному командному Run и одной сессии Qwen с реальным ACP tool call. Замена API сохранила доступ через frontend. Во время перерегистрации воркера чтение дерева кратковременно возвращало `503`, затем восстановилось. Повторный запуск на той же БД и тех же томах сохранил четыре Run, их деревья и SHA-256 обоих файлов сессий Qwen. Владелец каталога отработал repair, Git push, создание и опрос локального MR. Смена назначения при открытом MR вернула `catalog_pr_pending`. После merge состояние Flow и запись публикации стали `PUBLISHED`.
- **Kubernetes 2×2.** Штатный bootstrap на пустой PostgreSQL поднял один API без worker. После первого входа развернулись две готовые реплики API и два воркера в `READY`. Сверены фактические ID образов и SHA-256 ролевых JAR в каждом Pod. Через frontend выполнены командный и Qwen Run на каждом воркере, NDJSON Assistant и Gate Ask с сохранением диалога, отправка и повтор ответа Gate с одной квитанцией, а также запуск по расписанию выбранным лидером. После замены API и воркера и повторного запуска на схеме v2 сохранились файлы и Qwen-сессии обоих владельцев. Во время обновления маршрута API возвращал `run_worker_unavailable`, затем чтение восстановилось.
- **D4, API и worker 1×1.** Публичный API отдал файл и журнал запущенного Run. Stop вернул `202`, Run перешёл в `CANCELLED`, а процесс завершился. Drain вернул `204`, закрыл назначение новых Run и сохранил доступ к текущему. Operator shutdown вернул `202`, сохранил автора команды, остановил Run и процесс и перешёл в `STOPPED`. После повторного запуска worker перешёл в `READY` с новым поколением и отдал прежний workspace.
- **Подготовка схемы.** Команды `worker-v2-cutover` и `worker-v2-schema` прошли в каждом из трёх JAR. Повтор применения схемы сохранил старые записи Liquibase и создал changeset `144` ровно один раз. Обычный запуск и повторный старт standalone и API на наполненных pre-v2 и уже подготовленных v2 БД сохранили историю Run, аудит и связи расписаний. С отключённым Liquibase обе роли отклонили неполную схему и запустились на подготовленной.

Проверки GitVerse для Docker-образов, PostgreSQL и native supervisor объявлены в [CI](../../.gitverse/workflows/ci.yml). Локальная приёмка выполнена без публикации образов и запуска hosted CI. Команды установки и отката приведены в [инструкции Compose](../user-guide/getting-started/docker-installation.md), [инструкции Kubernetes](../../deploy/k8s/README.md) и [порядке обновления](../user-guide/operations/upgrading.md).
