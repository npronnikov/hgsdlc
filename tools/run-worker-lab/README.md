# Run Worker Lab

Лаборатория собирает две версии HGSDLC из дерева `backend/src/main`, закреплённого в [runtime/backend-revision](runtime/backend-revision). Одноворкерная сборка сохраняет реализации, JPA-маппинги и миграции Liquibase исходного backend. Кластерная сборка применяет к той же копии [изменения сервисов](runtime/cluster/runtime.patch) и [миграцию PostgreSQL](runtime/cluster/src/main/resources/db/changelog/lab-cluster.sql). Импорт YAML, сохранение `flow_snapshot_json` и переходы Flow проходят через штатный runtime.

## Запуск панели

```bash
cd tools/run-worker-lab
./start.sh
```

Нужны Java 21, Node.js 22, Docker Compose, Git и локальный Qwen Code с рабочим подключением к модели. Нативный запуск ACP поддерживает macOS и Linux. Для Linux требуются glibc 2.39+, доступный `clone3` и делегированная cgroup v2 с правом создавать дочерние группы и записывать `cgroup.kill`. При ручной настройке укажите корень делегированной области в `LAB_ACP_CGROUP_ROOT`. Python 3 используется в интеграционных тестах.

Если зависимости frontend ещё отсутствуют, выполните `npm ci` в каталоге `frontend`. Gradle компилирует стили Tailwind и упаковывает их в JAR вместе с Monaco Editor. Панель открывается по адресу [127.0.0.1:18100](http://127.0.0.1:18100/). По умолчанию она запускает `dc1/run-0` и `dc1/run-1` в двух JVM. У каждого worker свой каталог, пул, процессы ACP и heartbeat. PostgreSQL запускается в Compose-проекте `run-worker-lab-runtime`. Панель подключается отдельной ролью с правом чтения.

1. На вкладке «Запуск» выберите входной worker и сценарий. «Команды и Git» выполняет две команды и публикует результат без модели. «Qwen, уточнение и Rework» проводит AI1, загрузку файла, две попытки AI2 и одобрение. Кнопка «Запустить Run» сохраняет YAML штатным импортом и открывает вкладку Run. Свой YAML можно загрузить или отредактировать в редакторе.
2. Для сценария Qwen выберите «Вход для Gate», отличный от владельца. Ответьте на уточнение, передайте `requirements.md`, запросите доработку с инструкцией `Set the second line to revision=2.` и одобрите новый Gate. В дереве файлов откройте `app/src/result.txt` и `app/src/command-a.txt` в Monaco. Для сценария команд итог лежит в `app/src/smoke-check.txt`. «Вход для файлов» можно выбирать отдельно. Текстовый файл можно сохранить на паузе Run, например на одобрении. После завершения Run workspace доступен для чтения.
3. Вкладка «Пул» показывает занятые и созданные потоки, лимит, очередь executor и очередь Run по heartbeat. Рядом с управлением JVM приведены назначение барьеров, их текущий статус и эффект выбранной границы.
4. Вкладка «Запросы» хранит последние 100 команд и открытых вручную HTTP-чтений за время жизни панели. Для запроса показаны входная JVM, HTTP-ответ, время и подтверждённая квитанция Gate, когда она есть.
5. Во вкладке PostgreSQL лента показывает последние вставки и обновления строк. Нажмите запись, чтобы увидеть поля в колонках «До записи» и «После записи». Цветом отмечены добавленные, удалённые и изменившиеся значения. Раздел «Текущие строки» показывает состояние выбранной таблицы.

Управление JVM доступно в панели. После завершения панели через Ctrl+C команда `./stop.sh` останавливает контейнер этого Compose-проекта. База и рабочие каталоги хранятся между запусками. Каталог по умолчанию — `build/runtime-data`. Команда агента задаётся через `LAB_ACP_COMMAND`, по умолчанию `qwen --acp --yolo`. Тестовые барьеры доступны при `LAB_WORKER_TEST_CONTROLS=true`.

После падения во время выполнения ноды нажмите «Восстановить Run». Панель отправляет `POST /api/runs/{id}/recover` без тела запроса. Владелец ставит Run в свою очередь и запускает новую попытку текущей ноды.

После рестарта воркера прерванная публикация получает статус `PUBLISH_FAILED` и код `PUBLISH_INTERRUPTED`. Кнопка «Повторить публикацию» ставит Run в очередь владельца для новой попытки публикации.

## Локальный запуск на Windows через WSL2

Установите Ubuntu 24.04 из PowerShell с правами администратора. После установки проверьте, что у дистрибутива в колонке `VERSION` стоит `2`. [Установка WSL](https://learn.microsoft.com/en-us/windows/wsl/install)

```powershell
wsl --install -d Ubuntu-24.04
wsl --list --verbose
```

Если в колонке `VERSION` стоит `1`, переключите установленный дистрибутив командой `wsl --set-version Ubuntu-24.04 2` из PowerShell.

Для уже установленной Ubuntu проверьте `systemctl --user show-environment >/dev/null` из её терминала. Если systemd выключен, добавьте `systemd=true` в секцию `[boot]` файла `/etc/wsl.conf`. Затем выполните `wsl --terminate Ubuntu-24.04` из PowerShell и снова откройте Ubuntu. [Настройка systemd в WSL](https://learn.microsoft.com/en-us/windows/wsl/systemd)

В Ubuntu нужны Linux-версии Java 21, Node.js 22, Git, `rsync`, `patch` и `openssl`. Для сценария с моделью установите Qwen Code в Ubuntu и настройте доступ к модели. PostgreSQL запускается через Docker Compose. Если используете Docker Desktop, включите интеграцию с этим дистрибутивом. [Docker Desktop и WSL2](https://docs.docker.com/desktop/features/wsl/)

Откройте корень репозитория в файловой системе Ubuntu, например `~/src/hgsdlc`, и запустите стенд под обычным пользователем.

```bash
npm --prefix frontend ci
cd tools/run-worker-lab
./start.sh
```

Панель доступна в браузере Windows по адресу [127.0.0.1:18100](http://127.0.0.1:18100/). `start.sh` автоматически создаёт пользовательский systemd scope с делегированной cgroup v2 и передаёт её JVM панели и воркеров через `LAB_ACP_CGROUP_ROOT`. Если этот каталог уже задан в окружении, стенд использует его.

Для полного останова выполните `./stop.sh` из второго терминала Ubuntu. Для перезапуска после этого выполните `./start.sh`. Укажите те же `LAB_ROOT` и `COMPOSE_PROJECT_NAME`, если задавали их при запуске. При автоматическом делегировании `stop.sh` сначала останавливает scope лаборатории и подтверждает его очистку, затем останавливает контейнер PostgreSQL. Следующий запуск подключает тот же том БД и рабочие каталоги.

## Проверка исходной копии

[Контрольная точка](runtime/BASELINE.md) содержит Git SHA и команды сравнения исходного backend с его отдельной сборкой. Проверка запускает один YAML в двух PostgreSQL-базах, сравнивает порядок переходов, попытки, решения Gate и хеши артефактов. Вариант YAML с другой целью `on_approve` проходит на той же копии.

## Проверка двух worker

```bash
cd tools/run-worker-lab
export LAB_TEST_PG_BIN=/path/to/postgresql-16/bin
bash runtime/build.sh cluster
./gradlew :lab-control:integrationTest
```

Gradle запускает отдельную PostgreSQL и две JVM. В тесте `runtime/acp_fixture.py` играет роль внешней ACP-стороны. Команды, Git, обработчики Gate, проверка версии назначения и данные артефактов идут через runtime. PostgreSQL-строки читаются через независимую роль наблюдателя.

Для запуска обоих сценариев кликами в Chromium нужны зависимости Playwright из `e2e/`. После сборки выполните:

```bash
python3 lab-control/src/integration/runtime_cluster_test.py --browser
python3 lab-control/src/integration/runtime_cluster_test.py --browser --qwen
```

[Результаты проверок](runtime/VERIFICATION.md) содержат команды, наблюдения по гонкам и результат запуска с Qwen Code.
