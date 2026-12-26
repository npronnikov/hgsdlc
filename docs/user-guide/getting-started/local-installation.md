# Локальная установка из исходников

При запуске из исходников роль `standalone` объединяет API и воркер в одной JVM. Backend, Vite и coding agent работают на хосте. PostgreSQL 16 или новее можно подключить по `DB_URL` или запустить в Docker. [Системные требования](prerequisites.md) · [Раздельный запуск в Docker Compose](docker-installation.md#раздельный-запуск-двух-реплик-control-plane-и-двух-worker) · [Kubernetes для разработки](../../../deploy/k8s/README.md)

## Оглавление

- [Получить код](#получить-код)
- [Запустить PostgreSQL](#запустить-postgresql)
- [Подготовить окружение backend](#подготовить-окружение-backend)
- [Запустить backend](#запустить-backend)
- [Запустить frontend](#запустить-frontend)
- [Собрать исполняемые JAR](#собрать-исполняемые-jar)
- [Проверить установку](#проверить-установку)
- [Настроить callback для External Gates](#настроить-callback-для-external-gates)
- [Остановить систему](#остановить-систему)

## Получить код

```bash
git clone https://gitverse.ru/kakvsbere/hgsdlc.git
cd hgsdlc
```

Все следующие команды выполняются относительно корня клонированного репозитория.

## Запустить PostgreSQL

Если у вас есть PostgreSQL, укажите её параметры в [окружении backend](#подготовить-окружение-backend). Следующая команда запускает отдельную БД для разработки и дожидается её готовности.

```bash
docker compose -f deploy/compose.dev.yaml up -d --wait
docker compose -f deploy/compose.dev.yaml ps
```

`compose.dev.yaml` запускает только PostgreSQL. Backend и frontend запускаются следующими командами на хосте.

Значения по умолчанию:

| Параметр | Значение |
|---|---|
| Host | `localhost` |
| Port | `5432` |
| Database | `hgsdlc` |
| Username | `hgsdlc` |
| Password | `hgsdlc` |

Если порт `5432` занят, запустите Compose с `POSTGRES_PORT=15432` и укажите `jdbc:postgresql://127.0.0.1:15432/hgsdlc` в `DB_URL`.

## Подготовить окружение backend

Создайте локальный файл окружения из шаблона.

```bash
standalone_env_file="$HOME/.config/hgsdlc/standalone.dev.env"
mkdir -p "$(dirname "$standalone_env_file")"
if [ ! -e "$standalone_env_file" ]; then
  install -m 600 deploy/standalone.dev.env.example "$standalone_env_file"
fi
```

Отредактируйте файл. `DB_URL`, `DB_USERNAME` и `DB_PASSWORD` в шаблоне подходят для `compose.dev.yaml` с настройками по умолчанию. Для новой БД один раз сгенерируйте `HGSDLC_SECRET_STORE_ENCRYPTION_KEY` командой `openssl rand -base64 32` и сохраните его в файле. Для существующей БД используйте её прежний ключ. Без ключа backend не запустится. Смена или потеря ключа сделает сохранённые секреты External Gate, SCM, MCP и webhook недоступными.

По умолчанию `standalone` регистрирует `@Solo` и использует `$HOME/.hgsdlc/workspace`. Другой постоянный каталог можно задать абсолютным путём в `HGSDLC_WORKER_WORKSPACE_ROOT`. При первой регистрации worker создаст каталог и запишет UUID в `.hgsdlc-volume-id`. Для подготовленного тома `HGSDLC_WORKER_WORKSPACE_VOLUME_ID`, если задан, должен совпадать с UUID в этом файле.

При повторном запуске используйте тот же workspace с `.hgsdlc-volume-id` и `.hgsdlc-workers`, тот же абсолютный путь и прежний `HGSDLC_WORKER_ID`, если он был задан. Если проверяете второй стенд, выделите ему отдельные БД и workspace.

После обновления с прежних значений по умолчанию (`worker_solo`, `/tmp/workspace`) новые значения создают другого воркера. История Run сохраняется с прежним владельцем. Для продолжения работы прежнего воркера задайте его ID и существующий workspace явно.

Воркер создаёт `runs/` в корне workspace при подготовке первого запуска. Рабочий каталог каждого запуска имеет вид `<workspaceRoot>/runs/<runId>/`.

На Linux, включая WSL, соберите supervisor из корня репозитория.

```bash
cargo build --release --locked --manifest-path native/process-supervisor/Cargo.toml
printf '%s\n' "$PWD/native/process-supervisor/target/release/hgsdlc-process-supervisor"
```

Укажите выведенный абсолютный путь в `HGSDLC_PROCESS_SUPERVISOR_PATH` в файле окружения. На macOS `standalone` использует встроенную поддержку групп процессов. [Требования к сборке supervisor](../../../native/process-supervisor/README.md)

## Запустить backend

При подключении БД до перехода на кластерную конфигурацию остановите прежний backend и дождитесь завершения процессов исполнения. Обычный запуск нового backend обновит PostgreSQL, очистит прежнюю историю Run и приостановит сохранённые расписания. [Переход существующей базы](../operations/upgrading.md#переход-на-кластерную-конфигурацию)

Из корня репозитория загрузите окружение и запустите Gradle с Java 21.

```bash
set -a
. "$HOME/.config/hgsdlc/standalone.dev.env"
set +a
cd backend
./gradlew :standalone:bootRun
```

`:standalone:bootRun` по умолчанию использует роль `standalone` и профили `local,postgres`. Профиль `local` включает development seed, профиль `postgres` подключает PostgreSQL. При запуске Liquibase создаёт или обновляет схему, затем backend регистрирует встроенного воркера. Backend доступен на `http://localhost:8080`.

Если Java 21 не выбрана автоматически, сначала настройте `JAVA_HOME` способом вашей ОС.

## Запустить frontend

В отдельном терминале из корня репозитория:

```bash
cd frontend
npm ci
npm run dev
```

Vite покажет фактический адрес. По умолчанию интерфейс открывается на `http://localhost:5173`, а запросы к API идут на `http://127.0.0.1:8080`. Если задали другой `SERVER_PORT` для backend, укажите соответствующий `VITE_API_TARGET` при запуске Vite.

## Собрать исполняемые JAR

Для запуска приложения на хосте, npm CLI и сервера дистрибуции используйте standalone JAR со встроенным frontend. Соберите его из каталога `backend` с Java 21 и Node.js.

```bash
./gradlew :standalone:bootJar
```

Gradle сохраняет файл в `backend/standalone/build/libs/`. В примере имя соответствует текущей версии Gradle `0.0.1-SNAPSHOT`. Остановите `bootRun` перед запуском JAR с тем же портом, БД и workspace. Из каталога `backend` выполните:

```bash
set -a
. "$HOME/.config/hgsdlc/standalone.dev.env"
set +a
java -jar standalone/build/libs/human-guided-sdlc-0.0.1-SNAPSHOT.jar
```

Встроенный интерфейс доступен на порту backend. Для раздельных ролей `./gradlew :control-plane:bootJar :worker:bootJar -PskipFrontend=true` создаёт `control-plane/build/libs/hgsdlc-control-plane.jar` и `worker/build/libs/hgsdlc-worker.jar`. Настройки PostgreSQL, адреса worker, общая область workspace и отдельный frontend описаны в инструкциях [Docker Compose](docker-installation.md#раздельный-запуск-двух-реплик-control-plane-и-двух-worker) и [Kubernetes](../../../deploy/k8s/README.md).

## Проверить установку

```bash
curl -fsS http://localhost:8080/actuator/health/readiness
```

Ожидается статус `UP`. Откройте frontend и войдите как `admin / admin` в новой локальной БД. В разделе «Настройки → Воркеры» у `@Solo` должен отображаться статус «Готов» (`READY`). Если задали свой `HGSDLC_WORKER_ID`, ищите его. [Устранение проблем](troubleshooting.md)

Перед запуском Flow с AI-нодой установите Qwen или другой [поддерживаемый coding agent](coding-agents.md). Там же описано, как задать постоянную папку сессий.

## Настроить callback для External Gates

Для режима входящего запроса добавьте `HGSDLC_EXTERNAL_GATE_CALLBACK_BASE_URL` в файл окружения и перезапустите backend. Это базовый URL backend, доступный Jenkins или GitLab. Если эмулятор и backend работают на одном хосте, подойдёт `http://127.0.0.1:8080`. Для внешней системы в контейнере или на другой машине укажите адрес, доступный из её сети. В режиме опроса результата переменную можно оставить пустой.

После обновления заново задайте секрет адаптерам со старой ссылкой `mem://`. Значение из памяти прежнего процесса восстановить после перезапуска нельзя.

## Остановить систему

Остановите backend и frontend сочетанием `Ctrl+C`. Если PostgreSQL запускалась через `deploy/compose.dev.yaml`, остановите её следующей командой.

```bash
docker compose -f deploy/compose.dev.yaml down
```

Команда `down -v` дополнительно удаляет данные PostgreSQL и подходит только для осознанного сброса локального окружения.

[Назад: требования](prerequisites.md) · [Далее: первичная настройка](first-run.md)
