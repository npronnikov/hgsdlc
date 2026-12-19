# Исходные нагрузочные измерения P3

## Исходная ревизия и повторяемость

Исторический P1 code SHA — `b8882376a98abc7aa17ab1735233ae6cb1575a5c`, SHA приёмки документации — `6fa2a7cf3eb875d1b38746c3ec8ce603990a8bec`. На момент подготовки baseline изменены только документы дорожной карты/P2 и тестовые инструменты. Фактическая code revision измерения совпадает с исторической P1. Скопированы production Boot JARs, `build.commit` и SHA-256 подтверждены по артефактам P1:

| Роль | SHA-256 |
| --- | --- |
| Control Plane | `c6e2bb09297a97125c46a058f49780bf60edc327846c78ff14925ae7751953cb` |
| Worker | `f56c7c2d20d2dadab2d6f22bc727f392b0001a99486a98d287d036978665b3a1` |

Команда повторной сборки на неизменяемом checkout с Java 21:

```sh
cd backend
./gradlew :control-plane:bootJar :worker:bootJar \
  -PbuildCommit=b8882376a98abc7aa17ab1735233ae6cb1575a5c
```

Файлы для проверки двусторонней совместимости сохранены в `/tmp/hgsdlc-p2-baseline-p1/`. Перед запуском восстанавливаются из точного SHA при отсутствии файлов. Fixture использует реальные production API/Worker JARs в отдельных Linux-контейнерах, PostgreSQL 16 Alpine, два API и два Worker, одну disposable БД и общий empty workspace с новым UUID. Используются реальные ограниченные SQL grants Worker из `deploy/k8s/worker-postgres.sql`. Docker Desktop выделяет 16 vCPU / 16 786 825 216 bytes RAM. Параметры каждой JVM `-Xms128m -Xmx768m`.

- Runtime image `hgsdlc-worker-v2/worker-runtime:3ff8daebb` с ID `sha256:47dbe662d7a2b7517ad559c43aea79f1b70011ad6df88440e97a869c3a8d86a8` используется как Linux Java/Node/Git runtime; в него монтируется exact P1 JAR.
- PostgreSQL image `postgres:16-alpine`, ID `sha256:20edbde7749f822887a1a022ad526fde0a47d6b2be9a8364433605cf65099416`.
- Native Linux supervisor из прежнего Linux split build, SHA-256 `7471181dc0fce7b20afb8be428fd23b6e9989b796b0a566ba59a171bf23a7b91`.
- ACP, Git HTTP и shell fixture детерминированы и размещены в `testing/tools/run-execution-baseline/`. Внешние SCM и ACP credentials не используются. Каждый запуск создаёт независимый набор идентифицированных контейнеров, network, volume, секреты и fixture data; teardown удаляет этот набор.

Из корня репозитория:

```sh
python3 testing/tools/run-execution-baseline/baseline.py \
  --repo . \
  --api-jar /tmp/hgsdlc-p2-baseline-p1/hgsdlc-control-plane.jar \
  --worker-jar /tmp/hgsdlc-p2-baseline-p1/hgsdlc-worker.jar \
  --supervisor /tmp/hgsdlc-linux-split.Vql1MI/native/process-supervisor/target/release/hgsdlc-process-supervisor \
  --output /tmp/hgsdlc-p2-baseline-03
```

Для P3 тот же инструмент запускается с candidate JARs и новым `--output`. Docker image IDs, SHA JARs, конфигурация runtime, объём данных, последовательность сценариев и JSONL метрики фиксируются в `evidence.jsonl`. При сравнении необходимо использовать одинаковые ресурсы стенда и учитывать конкурирующую загрузку машины.

## Нагрузочный профиль

Это bounded локальный профиль для P3, а не утверждение о целевой production ёмкости. Измеряем latency p50/p95 в миллисекундах, количество выполненных операций, durable состояния и размер данных PostgreSQL. Функциональный бюджет — отсутствие непредусмотренных failure/deadlock и нарушения fence; целевые сравнительные бюджеты для этого профиля — p95 REST launch ≤ 2 s, p95 SSE first event ≤ 5 s, p95 API list/history/analytics ≤ 1 s, время восстановления ≤ 180 s после подтверждённого выхода. При превышении записывается фактическое значение и анализируется в P3.

| Группа | Входные данные и измерение |
| --- | --- |
| Параллельное исполнение / очередь | Burst 19 held shell Runs, конкурентность 8 запросов через 2 API. Пер-Worker run-task pool 8, ACP total limit 3, Assistant и Benchmark по 1 (общий pool, без фиксированной резервации). При заполнении ожидаются 16 RUNNING, 3 CREATED/QUEUED. Placement — количества по worker/status; release — drain до terminal. |
| ACP / backpressure | Burst 8 held AI Runs, шесть фактических ACP slot одновременно (3/Worker), два ожидающих; после снятия барьеров выполнение всех, один prompt на Run. |
| PostgreSQL / pool | Во время burst и роста истории выборка `pg_stat_activity`, `pg_locks`, счётчик deadlocks с интервалом 1 s; Micrometer Hikari gauges каждой роли на заполнении. |
| SSE | Попарно 16 одинаковых project filters и 16 различных Run filters на двух API (запуск перед снятием shell barriers); latency первого события и число событий. Seed `runtime.events.runs.enabled=true` в disposable БД. |
| Scheduler | 6 реальных schedule definitions / trigger requests через разные API, launch completion, средние lag/duration в разрезе job/outcome из durable scheduler journal. |
| История / аналитика | Сравнить 10 запросов на маршрут (список, team analytics, project autonomy, scheduler history) до нагрузки и после 64 дополнительных завершённых Run через REST; число записей и суммарный размер таблиц PostgreSQL. |
| Массовый рестарт | 19 held shell Runs, 16 активных и 3 ожидающих; два контейнера Worker одновременно SIGKILL, замена на прежнем volume с теми же worker ID. Независимый `docker inspect` подтверждает exit 137/PID 0 до operator confirmation. Измерять время READY, CRASHED active (RUNTIME_CRASHED), дальнейший успех queued/created. |

## Выполнение

- Первый изолированный запуск `/tmp/hgsdlc-p2-baseline-01/evidence.jsonl`: двухрольный стенд 2×2 и модель ACP успешно подготовлены. 19 Run, launch p50 232,541 ms, p95 380,249 ms; placement 10/9, обе очереди 8 RUNNING per Worker, остаток 2/1 находился в `CREATED`. Пробный harness прерван из-за ошибочного ожидания статуса `QUEUED` для всех ожидающих Run. Действующий контракт и ранее принятая tick acceptance допускают `CREATED` или `QUEUED`; ожидание исправлено, исходная попытка сохранена как калибровка. Production-код P1 не менялся.
- Второй запуск `/tmp/hgsdlc-p2-baseline-02/evidence.jsonl`: shell burst и SSE завершены (19/19 COMPLETED; 16 same-filter clients p95 first event 52,189 ms, минимум 197 событий; 16 distinct-filter clients p95 50,646 ms, минимум 7 событий). Пул каждой JVM 10, pending=0; PostgreSQL 43 connections, в shell samples 0 lock waits/deadlocks. В группе AI раннее предположение о фиксированной резервации ACP для Assistant/Benchmark оказалось ошибочным: `AcpProcessManager.available` ограничивает total=3 и индивидуальные consumer quotas, поэтому измерено 6 RUNNING и 2 QUEUED. Fixture исправлена; была прервана только неверная проверка ожидаемого 2/6. Сохранены 49 AI samples, максимум 3 lock waiters и 0 deadlocks. Production-код P1 не менялся. H2/unit/architecture Gradle проверка stage 1 выполнялась параллельно с частью первых калибровок, поэтому для сравнения предпочтителен третий запуск.
- Третий свежий запуск `/tmp/hgsdlc-p2-baseline-03/evidence.jsonl` с приведённым профилем выполнен после окончания тяжёлой параллельной проверки: **PASS, exit 0** (19:32:33–19:36:11 UTC, 22:32:33–22:36:11 MSK). Все группы завершены, до изменений production-кода P2.

### Run 03 — результаты

| Сценарий | Фактический результат |
| --- | --- |
| Shell 19 | 19/19 COMPLETED. При saturation 8 RUNNING per Worker, остаток CREATED 2/1, placement 10/9. Launch p50/p95 256,063/357,803 ms. От начала SSE client setup до terminal check 21,259 s, включая открытие соединений, release и 20 s чтения SSE (исходное поле `elapsed_since_release_ms`, для повторов уточнено имя `elapsed_sse_and_terminal_check_ms`); независимая 1-секундная выборка уже в 19:33:57 UTC показала 19 COMPLETED после saturation в 19:33:55 UTC. |
| AI 8 | 8/8 COMPLETED, 3 RUNNING + 1 QUEUED per Worker, один физический prompt на каждый Run. Launch p50/p95 133,472/220,282 ms. |
| Scheduler 6 | 6/6 COMPLETED, elapsed 1503,859 ms. До прогона истории все 58 записанных scheduler invocations SUCCEEDED (11 job types); `run-schedule-dispatch` 3/3, mean scheduled lag 89,829 ms, mean duration 2,256 ms. |
| История +64 | 64/64 COMPLETED; launch p50/p95 142,992/177,948 ms. После роста 97 Run, 194 attempts, 1586 audit events, 61 scheduler invocations, 28 delivery attempts. |
| SSE same filter | 16/16, first-event p50/p95 44,966/53,272 ms, min/max 194/198 событий. |
| SSE distinct filter | 16/16, first-event p50/p95 43,948/50,518 ms, min/max 7/8 событий. |

Hikari: при насыщенном shell и AI burst на каждом из четырёх JAR-процессов snapshot 0 active / 10 idle / 0 pending / 10 max. PostgreSQL one-second samples:

| Группа | Samples | Max DB connections | Max active | Max lock waiters / ungranted | Deadlocks before/after |
| --- | ---: | ---: | ---: | ---: | ---: |
| Shell | 22 | 43 | 2 | 0/0 | 0/0 |
| AI | 3 | 43 | 5 | 3/3 | 0/0 |
| History | 5 | 43 | 6 | 5/5 | 0/0 |

В `pg_stat_activity` включено соединение самого Sampler. Краткие locks при конкурентной записи наблюдаемы; sampling не измеряет длительность всех отдельных ожиданий.

| REST query, 10 повторов | Empty p50 / p95, ms | 97 Run p50 / p95, ms |
| --- | ---: | ---: |
| Run list page 100 | 7,602 / 19,061 | 20,680 / 37,636 |
| Team analytics | 9,323 / 29,977 | 7,021 / 8,487 |
| Project autonomy | 8,244 / 25,220 | 6,411 / 7,693 |
| Scheduler history page 100 | 8,499 / 17,278 | 6,369 / 8,405 |

Первый read включает прогрев; перед сравнением P2 повторить ту же последовательность. Рост отношения PostgreSQL (`pg_total_relation_size`, включая indexes) — `runs` 1 310 720 bytes, `node_executions` 303 104, `audit_events` 1 392 640, `scheduler_job_executions` 131 072, `scheduler_delivery_attempts` 81 920 bytes.

### Массовый рестарт (Run 03)

Отдельный burst 19 shell Run, launch p50/p95 106,593/128,826 ms. После насыщения 16 RUNNING, 3 CREATED, оба прежних Docker worker container одновременно остановлены `docker kill --signal=KILL` в 19:34:28 UTC. `docker inspect` независимо подтвердил `ExitCode=137`, `Pid=0`, `Running=false`. Новый запуск на том же volume и прежних worker ID вызвал `STARTING` с `WAITING_FOR_PREVIOUS_WRITERS`; operator подтверждение отправлено только для каждого независимо подтверждённого predecessor (19:34:40 UTC).

| Worker | Predecessor incarnation | Replacement incarnation |
| --- | --- | --- |
| baseline-worker-0 | `3a1e7587-700b-45ac-8a99-3e58c1d4b7f7` | `7abb581a-71cb-4c2b-b070-a08a1e015d88` |
| baseline-worker-1 | `5d6f5156-1cfa-4d03-99be-de364ed5317f` | `d65e4ce1-caf8-42a5-82b3-9e33a05ba16d` |

Обе реплики READY в 19:35:39 UTC, измеренное от начала рестарта время 71 645,668 ms. Прежняя volume identity `1e0e714f-8f4e-49dd-9899-7a3cd0a6a6a1` совпала. Действующий production default heartbeat/refresh 60 s виден в задержке 59 s после operator confirmation. В независимой проверке БД 16/16 formerly RUNNING перешли в `CRASHED` с `RUNTIME_CRASHED`; 3/3 formerly CREATED продолжили и завершили `COMPLETED` в 19:36:09 UTC после стандартного 30 s queue-poll. Условие baseline по времени READY выполнено.

Код завершения процесса baseline 0. `baseline-pass` и `stand-teardown` в `/tmp/hgsdlc-p2-baseline-03/evidence.jsonl`. После teardown независимые `docker ps -a`, `docker volume ls`, `docker network ls` по точному префиксу `hgsdlc-p2test-328d1793e653` вернули пустой результат. Профиль завершён, baseline SHA подтверждён и зафиксирован до изменений production-кода P2. Все сравнительные бюджеты локального профиля достигнуты. Пропуски отсутствуют.

Для функциональных crash/upgrade тестов тот же stand поддерживает явные параметры `worker_heartbeat_interval` и `worker_queue_interval` для ускорения тестовых таймеров. Их значения по умолчанию отсутствуют, поэтому они не меняют нагрузочный профиль P3. Измеренное восстановление использовало production default 60s/30s.
