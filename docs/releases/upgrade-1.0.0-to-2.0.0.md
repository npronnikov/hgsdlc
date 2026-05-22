# Обновление HG SDLC с 1.0.0 до 2.0.0

> **Важно.** Версия 2.0.0 применяет необратимые в штатном режиме изменения
> схемы данных. После успешного запуска Liquibase нельзя откатиться, просто
> вернув backend 1.0.0. Полный откат требует восстановления резервных копий БД,
> файловых workspace, конфигурации и артефактов 1.0.0.

Обзор возможностей и несовместимостей приведён в
[примечаниях к выпуску 2.0.0](./release-notes-2.0.0.md).

## Область применимости

Инструкция предназначена для обновления существующей инсталляции HG SDLC 1.0.0
с PostgreSQL и сохраняемым каталогом рабочих областей. Она не предполагает
конкретный способ доставки артефактов, управления процессами или настройки
reverse proxy.

Если используется промежуточная сборка между 1.0.0 и 2.0.0, сначала сравните её
таблицу `databasechangelog` с релизной: часть описанных изменений уже могла быть
применена. Не удаляйте записи Liquibase и не запускайте SQL changesets вручную.

Все команды выполняются от учётной записи с доступом только к нужной инсталляции.
Значения в угловых скобках необходимо заменить до начала работ.

## Что потребует простоя

Период недоступности начинается до остановки backend и заканчивается после
приёмочных проверок. В это время нельзя создавать запуски, отвечать на gate,
изменять каталог или проекты и запускать внешние задания.

Во время простоя выполняются:

- согласованное завершение или отмена активных runs;
- резервное копирование PostgreSQL, workspace, конфигурации и секретов;
- замена backend и frontend артефактов;
- применение Liquibase changelog `070`–`089`;
- проверка данных и базовые smoke tests.

Продолжительность зависит от размера БД и workspace, скорости резервного
копирования и времени smoke runs. До production обновления измерьте её на копии
данных, сопоставимой по объёму.

## 1. Инвентаризация

### 1.1. Зафиксируйте исходное состояние

До окна обновления запишите:

- точный build/tag backend и frontend 1.0.0 и их checksums;
- команды остановки, запуска, проверки статуса и просмотра логов;
- параметры подключения к PostgreSQL;
- текущий `runtime.workspace_root`;
- пути к конфигурации, credentials и agent settings;
- используемые coding agents и команды их запуска;
- интеграции SCM, webhooks, schedules и внешние клиенты REST API;
- ответственных за решение об откате.

Получить сохранённый workspace root можно запросом:

```sql
SELECT setting_key, setting_value
FROM system_settings
WHERE setting_key = 'runtime.workspace_root';
```

Если строка отсутствует или значение пустое, backend использует
`/tmp/workspace`. Убедитесь, что проверяете фактически используемый каталог, а не
одноимённый путь на другом узле.

### 1.2. Исключите активную запись

Запретите новые ручные, внешние и запланированные запуски. Проверьте состояния:

```sql
SELECT status, count(*) AS run_count
FROM runs
GROUP BY status
ORDER BY status;
```

Перед копированием workspace не должно оставаться runs в состояниях `CREATED`,
`RUNNING`, `QUEUED`, `WAITING_GATE`, `HUMAN_TAKEOVER`, `WAITING_PUBLISH` или
`PUBLISH_FAILED`. Завершите либо отмените их по принятой эксплуатационной
процедуре. Не меняйте status прямым SQL.

### 1.3. Проверьте свободное место и права

Резервная копия должна храниться вне каталогов приложения и workspace. На
файловой системе должно хватать места минимум для:

- полного дампа PostgreSQL;
- полной копии workspace;
- старых и новых артефактов одновременно;
- временных файлов миграции и диагностических логов.

## 2. Подготовка legacy rules и внешних клиентов

Эти действия выполняются на работающей версии 1.0.0 до остановки приложения.

### 2.1. Сохраните нужные Rules

Liquibase changeset `071` удаляет publication jobs/requests типа `RULE` и таблицу
`rules`. Автоматического преобразования Rules Catalog в project bootstrap rules
нет.

1. Через UI или API 1.0.0 экспортируйте содержимое всех Rules, которые должны
   использоваться после обновления.
2. Сопоставьте каждый Rule с проектами, где он действительно нужен.
3. Подготовьте единый Markdown bootstrap rules для каждого такого проекта.
4. Сохраните экспорт в защищённом каталоге будущей резервной копии, но не
   включайте в него открытые секреты.

Найдите flow, которые ссылались на Rules Catalog:

```sql
SELECT id, canonical_name, rule_refs
FROM flows
WHERE rule_refs IS NOT NULL
  AND btrim(rule_refs) NOT IN ('', '[]')
ORDER BY canonical_name;
```

Changeset `072` удалит `flows.rule_refs`. Убедитесь, что смысл этих правил
перенесён в подготовленные project bootstrap rules или в другой поддерживаемый
артефакт.

### 2.2. Найдите затронутые API integrations

Проверьте клиентов, которые:

- создают или обновляют проекты через `repo_url` и `default_branch`;
- читают эти поля из project response;
- запускают run через общий `target_branch`;
- читают общие publication fields run: `publish_commit_sha`, `push_status`,
  `pr_status`, `pr_url` или `pr_number`;
- используют Rules Catalog endpoints;
- записывают legacy SCM fields в settings.

Для 2.0.0 подготовьте переход на `repositories`, `scm_provider_id`,
`repository_aliases`, `repository_alias_mapping`, `flow_repository_alias`,
`repository_branch_overrides` и repository-specific publication responses.

## 3. Остановка приложения

Выполните зафиксированные на шаге 1 команды в следующем порядке:

1. Остановите внешние инициаторы runs, schedules и входящие webhooks.
2. Остановите frontend, чтобы пользователи не создавали изменения во время
   окна обслуживания.
3. Остановите backend и убедитесь, что процесс завершён.
4. Проверьте отсутствие новых записей в `runs`, `audit_events` и workspace.
5. Только после этого создавайте финальные резервные копии.

Не оставляйте одновременно работающие экземпляры backend 1.0.0 и 2.0.0 на одной
БД.

## 4. Резервное копирование

Создавайте rollback backup только после полной остановки writers. Так дамп БД и
архив workspace описывают одну и ту же точку восстановления.

### 4.1. Задайте параметры текущей инсталляции

Используйте существующий защищённый способ передачи пароля PostgreSQL, например
`.pgpass` или переменную `PGPASSWORD` из secret store. Не помещайте пароль в
историю shell.

```bash
export HGSDLC_BACKUP_DIR="<existing-writable-backup-directory>"
export HGSDLC_WORKSPACE_ROOT="<runtime.workspace_root>"
export PGHOST="<postgres-host>"
export PGPORT="<postgres-port>"
export PGDATABASE="<postgres-database>"
export PGUSER="<postgres-user>"
```

Убедитесь, что каталог backup существует, доступен на запись и не находится
внутри `${HGSDLC_WORKSPACE_ROOT}`.

### 4.2. Создайте дамп PostgreSQL

```bash
pg_dump \
  --format=custom \
  --file="${HGSDLC_BACKUP_DIR}/hgsdlc-1.0.0-before-2.0.0.dump"
```

Проверьте, что архив читается:

```bash
pg_restore \
  --list \
  "${HGSDLC_BACKUP_DIR}/hgsdlc-1.0.0-before-2.0.0.dump" \
  >/dev/null
```

### 4.3. Скопируйте workspace

Backend должен оставаться остановленным во время копирования.

```bash
tar \
  --create \
  --gzip \
  --file="${HGSDLC_BACKUP_DIR}/hgsdlc-workspaces-1.0.0-before-2.0.0.tar.gz" \
  --directory="$(dirname "${HGSDLC_WORKSPACE_ROOT}")" \
  "$(basename "${HGSDLC_WORKSPACE_ROOT}")"
```

Проверьте архив:

```bash
tar \
  --list \
  --gzip \
  --file="${HGSDLC_BACKUP_DIR}/hgsdlc-workspaces-1.0.0-before-2.0.0.tar.gz" \
  >/dev/null
```

### 4.4. Сохраните конфигурацию и подтвердите backup

Скопируйте применяемым в вашей инфраструктуре способом:

- application configuration и переменные окружения без вывода секретов в лог;
- credentials Git/SCM и agent settings;
- кастомные scripts, reverse proxy configuration и service definitions;
- артефакты или ссылки на неизменяемые артефакты 1.0.0.

Зафиксируйте размеры и checksums созданных файлов:

```bash
ls -lh \
  "${HGSDLC_BACKUP_DIR}/hgsdlc-1.0.0-before-2.0.0.dump" \
  "${HGSDLC_BACKUP_DIR}/hgsdlc-workspaces-1.0.0-before-2.0.0.tar.gz"

sha256sum \
  "${HGSDLC_BACKUP_DIR}/hgsdlc-1.0.0-before-2.0.0.dump" \
  "${HGSDLC_BACKUP_DIR}/hgsdlc-workspaces-1.0.0-before-2.0.0.tar.gz"
```

Не продолжайте, если дамп или архив пуст, не читается либо находится на том же
ненадёжном хранилище, которое защищает.

## 5. Установка и первый запуск 2.0.0

1. Установите согласованные backend и frontend артефакты 2.0.0 и проверьте их
   checksums.
2. Сохраните прежние `DB_URL`, `DB_USERNAME`, `DB_PASSWORD` и значение
   `runtime.workspace_root`.
3. Убедитесь, что backend имеет Java 21 и доступ к тем coding agent binaries,
   которые используются в этой инсталляции.
4. Пока не запускайте frontend, внешние инициаторы и schedules.
5. Запустите один экземпляр backend 2.0.0 и непрерывно следите за логом старта.
6. Дождитесь завершения Liquibase и успешного старта приложения.

Liquibase должен применить все ещё не выполненные changesets из файлов
`070`–`089`. Не запускайте несколько экземпляров backend для ускорения миграции.

Если Liquibase сообщает об ошибке:

- оставьте внешнюю запись выключенной;
- сохраните полный лог и имя changeset;
- не удаляйте lock или запись `databasechangelog` без анализа причины;
- если исправление невозможно в пределах окна, выполните полный откат из
  раздела ниже.

## 6. Проверка миграций БД

### 6.1. Проверьте Liquibase history

```sql
SELECT id, author, filename, dateexecuted, exectype
FROM databasechangelog
WHERE id ~ '^(070|071|072|073|074|075|076|077|078|079|080|081|082|083|084|085|086|087|088|089)'
ORDER BY orderexecuted;
```

Все ожидаемые release changesets должны присутствовать с `EXECTYPE =
'EXECUTED'`. Имена файлов зависят от changelog path, поэтому не используйте
только filename как доказательство полноты.

### 6.2. Проверьте новые таблицы

```sql
SELECT table_name
FROM information_schema.tables
WHERE table_schema = 'public'
  AND table_name IN (
    'subagents',
    'project_repositories',
    'run_repositories',
    'scm_providers',
    'mcp_server_settings',
    'mcp_server_secrets'
  )
ORDER BY table_name;
```

Запрос должен вернуть все шесть таблиц.

### 6.3. Проверьте перенос проектов

Посмотрите результат миграции существующих проектов:

```sql
SELECT p.id, p.name, pr.alias, pr.repo_url, pr.default_branch
FROM projects p
LEFT JOIN project_repositories pr ON pr.project_id = p.id
ORDER BY p.id, pr.alias;
```

У каждого проекта 1.0.0 должен существовать репозиторий с alias `main`. Следующий
запрос должен вернуть ноль строк:

```sql
SELECT p.id, p.name
FROM projects p
WHERE NOT EXISTS (
  SELECT 1
  FROM project_repositories pr
  WHERE pr.project_id = p.id
    AND pr.alias = 'main'
);
```

### 6.4. Проверьте удалённые структуры

```sql
SELECT table_name, column_name
FROM information_schema.columns
WHERE table_schema = 'public'
  AND (
    (table_name = 'projects' AND column_name IN ('repo_url', 'default_branch'))
    OR
    (table_name = 'flows' AND column_name = 'rule_refs')
    OR
    (
      table_name = 'runs'
      AND column_name IN (
        'publish_commit_sha', 'push_status', 'pr_status', 'pr_url', 'pr_number'
      )
    )
  )
ORDER BY table_name, column_name;
```

Запрос должен вернуть ноль строк. Отдельно убедитесь, что таблица `rules`
удалена:

```sql
SELECT to_regclass('public.rules') AS legacy_rules_table;
```

Ожидаемое значение — `NULL`.

## 7. Послемиграционная настройка

### Обязательно

1. В интерфейсе каждого проекта проверьте список репозиториев, alias `main`, URL
   и default branch.
2. Создайте SCM providers и назначьте их проектам и каталогу, если используются
   publication, pull requests или provider-specific credentials.
3. Для проектов с legacy Rules сохраните подготовленный Markdown как project
   bootstrap rules и проверьте agent-specific preview.
4. Адаптируйте внешние REST-клиенты к новым project/run payloads и
   repository-aware launch fields.
5. Проверьте доступность прежних coding agents и их launch commands.

### Только для используемых возможностей

- Создайте MCP servers, внесите required environment secrets и проверьте render
  preview только для flow с `mcp_refs`.
- Установите и проверьте `opencode acp`, если выбран coding agent OpenCode.
- Для агентов, работающих через ACP, проверьте model discovery, idle timeouts и
  `acp_max_live_processes`.
- Если стандартные интервалы планировщика не подходят, задайте
  `RUN_SCHEDULE_DISPATCH_INTERVAL_MS` и
  `RUN_SCHEDULE_DISPATCH_INITIAL_DELAY_MS`.
- Если политика retry отличается от стандартной, переопределите
  `runtime.retryable-node-error-codes` в конфигурации Spring.

Не переносите секреты MCP или SCM через screenshots, логи или незашифрованные
Markdown-файлы.

## 8. Приёмочная проверка

Запускайте компоненты и интеграции постепенно.

1. Проверьте health backend:

   ```bash
   curl -fsS <backend-base-url>/actuator/health
   ```

   Ожидается `UP`.

2. Проверьте release metadata:

   ```bash
   curl -fsS <backend-base-url>/api/system/version
   ```

   Ожидаются `version: 2.0.0`, `nightly: false` и commit SHA релизной сборки.

3. Запустите frontend, откройте его в новом browser session и проверьте login,
   RBAC, список проектов, settings и каталог.
4. Откройте существующий проект и убедитесь, что repository `main` доступен и
   его default branch верна.
5. Выполните короткий smoke run в одном репозитории без publication. Проверьте
   логи, gate и успешное завершение.
6. Если используется takeover, измените тестовый файл, проверьте repository-aware
   diff и возврат управления runtime.
7. Если используется publication, выполните безопасный тест в отдельной ветке и
   проверьте commit/push/pull request для нужного repository alias.
8. Если используются schedules, выполните один контролируемый scheduled run и
   проверьте выбранные repositories и branch overrides.
9. Если используются multirepository flow, MCP или ACP, выполните отдельный
   smoke test каждой возможности и проверьте warnings/model/capacity state.
10. После успешных проверок включите внешние инициаторы runs, schedules и
    webhooks и наблюдайте за логами и очередью в течение согласованного периода.

Если frontend показывает старый интерфейс, очистите кеш внешнего proxy для HTML
shell и выполните полную перезагрузку страницы. Хэшированные assets очищать
выборочно не требуется.

## Откат на 1.0.0

### Когда откатываться

Откат выполняется, если Liquibase не завершился, обязательная проверка данных не
прошла или smoke run выявил блокирующую проблему, которую нельзя безопасно
устранить в пределах окна обслуживания.

### Что будет потеряно

Восстановление pre-upgrade backup удалит все данные, созданные после его снятия:
runs, audit events, настройки, изменения каталога, SCM/MCP configuration и
файлы workspace. Если они нужны для расследования, сначала сохраните отдельную
копию post-upgrade БД, workspace и логов.

### Порядок отката

1. Остановите frontend, backend 2.0.0 и все внешние writers.
2. Сохраните диагностические логи и при необходимости отдельную копию состояния
   после неудачного обновления.
3. Подготовьте пустую PostgreSQL database для HG SDLC с прежним именем, owner и
   правами. Используйте утверждённую DBA-процедуру. Не восстанавливайте dump
   поверх схемы 2.0.0: новые таблицы, отсутствующие в архиве 1.0.0, могут
   остаться.
4. Только после проверки имени целевой БД восстановите dump:

   ```bash
   pg_restore \
     --clean \
     --if-exists \
     --no-owner \
     --dbname="${PGDATABASE}" \
     "${HGSDLC_BACKUP_DIR}/hgsdlc-1.0.0-before-2.0.0.dump"
   ```

   `--clean` удаляет объекты из архива и является destructive. Команда допустима
   только для проверенной HG SDLC database; наиболее надёжная цель — новая
   пустая database.

5. Переместите изменённый workspace в отдельный диагностический путь, не удаляя
   его, затем распакуйте архив 1.0.0 в исходный parent directory:

   ```bash
   mv \
     "${HGSDLC_WORKSPACE_ROOT}" \
     "${HGSDLC_WORKSPACE_ROOT}.failed-2.0.0-$(date -u +%Y%m%dT%H%M%SZ)"

   tar \
     --extract \
     --gzip \
     --file="${HGSDLC_BACKUP_DIR}/hgsdlc-workspaces-1.0.0-before-2.0.0.tar.gz" \
     --directory="$(dirname "${HGSDLC_WORKSPACE_ROOT}")"
   ```

6. Восстановите конфигурацию, secrets, service definitions и backend/frontend
   артефакты 1.0.0.
7. Запустите один backend 1.0.0, проверьте Liquibase history и health, затем
   frontend.
8. Повторите базовые smoke checks 1.0.0 и только после этого включите внешние
   writers.

## Диагностика

### Liquibase сообщает checksum mismatch

Не выполняйте `clearCheckSums` автоматически. Сначала проверьте, что используется
неизменённый релизный артефакт и что ранее применённые changelog-файлы не
редактировались локально. Сохраните `databasechangelog` и лог ошибки для анализа.

### Проект не содержит repository `main`

Не запускайте run для этого проекта. Проверьте, существовали ли в 1.0.0 значения
`projects.repo_url/default_branch`, и сопоставьте проект с backup. Исправление
должно сохранять уникальность `(project_id, alias)` и проходить через
поддерживаемый API либо согласованную data-repair процедуру.

### Режим публикации недоступен

Проверьте, что проект и каталог привязаны к существующему SCM provider, host
репозитория соответствует provider и credentials имеют нужные права.

### Run возвращает MCP warnings

Проверьте, что все `mcp_refs` существуют и включены, required environment
bindings заполнены, а render preview соответствует выбранному coding agent. Не
публикуйте secret values в incident report.

### Старый REST-клиент получает ошибку валидации

Сравните payload с новыми repository-aware полями. Общий `target_branch` и
project-поля `repo_url/default_branch` больше не являются контрактом 2.0.0.
