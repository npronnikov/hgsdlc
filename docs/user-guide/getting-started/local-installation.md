# Локальная установка из исходников

При разработке из исходников backend, frontend и coding agent запускаются на хосте. PostgreSQL можно подключить по `DB_URL` или запустить в Docker через `deploy/compose.dev.yaml`. [Docker Compose](docker-installation.md) · [Kubernetes для разработки](../../../deploy/k8s/README.md)

## Оглавление

- [Получить код](#получить-код)
- [Запустить PostgreSQL](#запустить-postgresql)
- [Настроить External Gates](#настроить-external-gates)
- [Запустить backend](#запустить-backend)
- [Запустить frontend](#запустить-frontend)
- [Собрать исполняемые JAR](#собрать-исполняемые-jar)
- [Проверить установку](#проверить-установку)
- [Остановить систему](#остановить-систему)

## Получить код

```bash
git clone https://gitverse.ru/kakvsbere/hgsdlc.git
cd hgsdlc
```

Все следующие команды выполняются относительно корня клонированного репозитория.

## Запустить PostgreSQL

Если у вас есть PostgreSQL, укажите её параметры в [конфигурации backend](#запустить-backend). Следующая команда поднимает отдельную БД для разработки.

```bash
docker compose -f deploy/compose.dev.yaml up -d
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

## Настроить External Gates

Для запуска backend задайте обязательный `HGSDLC_SECRET_STORE_ENCRYPTION_KEY`
в окружении процесса. Он шифрует токены адаптеров Jenkins/GitLab в БД. Один раз
сгенерируйте значение командой `openssl rand -base64 32`, сохраните его в защищённом месте
и используйте тот же ключ при следующих запусках. Смена или потеря ключа сделает уже
сохранённые токены недоступными. Без ключа backend не запустится. После обновления
адаптерам со старой ссылкой `mem://` нужно заново задать секрет: значение в памяти
после перезапуска восстановить нельзя.

Для режима входящего запроса задайте также `HGSDLC_EXTERNAL_GATE_CALLBACK_BASE_URL` —
базовый URL backend, доступный Jenkins/GitLab. Например, если эмулятор и backend запущены
на одном компьютере, используйте `http://127.0.0.1:8080`. Адрес `localhost` не подойдёт,
если внешняя система работает на другом компьютере или в контейнере.

Перед запуском `./gradlew :standalone:bootRun` установите переменные в терминале либо в Run Configuration IDE:

```bash
export HGSDLC_SECRET_STORE_ENCRYPTION_KEY='<сохранённый ключ Base64>'
export HGSDLC_EXTERNAL_GATE_CALLBACK_BASE_URL='http://127.0.0.1:8080'
```

В режиме опроса результата callback URL не требуется.

## Запустить backend

Скопируйте `deploy/standalone.dev.env.example` в отдельный файл вне репозитория. Укажите адрес, пользователя и пароль вашей PostgreSQL. Если ключ шифрования уже задан в окружении, сохраните его значение в этом файле.

Роль `standalone` по умолчанию использует `/tmp/workspace` и регистрирует `worker_solo`. При первом запуске она создаёт каталог и сохраняет UUID в `.hgsdlc-volume-id`. Для другого пути задайте абсолютный `HGSDLC_WORKER_WORKSPACE_ROOT`. Чтобы подключить свой заранее подготовленный том, задайте его UUID в `HGSDLC_WORKER_WORKSPACE_VOLUME_ID`.

Сохраняйте workspace зарегистрированного воркера между запусками, включая `.hgsdlc-volume-id` и `.hgsdlc-workers`. Если система очищает `/tmp`, используйте постоянный каталог. При обновлении установки сохраните ранее заданный `HGSDLC_WORKER_ID`.

На Linux укажите путь к нативному supervisor в `HGSDLC_PROCESS_SUPERVISOR_PATH`. Соберите его командой `cargo build --release --locked --manifest-path native/process-supervisor/Cargo.toml` из корня репозитория. На macOS `standalone` использует встроенную поддержку групп процессов.

```bash
HGSDLC_STANDALONE_ENV_FILE=/absolute/path/to/standalone.dev.env
set -a
source "$HGSDLC_STANDALONE_ENV_FILE"
set +a
cd backend
```

Для существующей БД сначала остановите прежние процессы приложения. Запустите backend обычной командой.

```bash
./gradlew :standalone:bootRun
```

`:standalone:bootRun` по умолчанию использует роль `standalone` и профили `local,postgres`. Профиль `local` включает development seed, профиль `postgres` подключает PostgreSQL. При запуске Liquibase создаёт или обновляет схему, затем backend регистрирует встроенного воркера. Backend доступен на `http://localhost:8080`. [Переход существующей базы](../operations/upgrading.md#обновление)

Если Java 21 не выбрана автоматически, сначала настройте `JAVA_HOME` способом вашей ОС.

## Запустить frontend

В отдельном терминале:

```bash
cd hgsdlc/frontend
npm ci
npm run dev
```

Если терминал уже находится в корне репозитория, используйте `cd frontend`. Vite покажет фактический адрес; по умолчанию это `http://localhost:5173`.

## Собрать исполняемые JAR

Для запуска приложения на хосте, npm CLI и сервера дистрибуции используйте standalone JAR со встроенным frontend. Соберите его из каталога `backend` с Java 21 и Node.js.

```bash
./gradlew :standalone:bootJar
```

Файл называется `standalone/build/libs/human-guided-sdlc-<версия Gradle>.jar`. Для запуска этого файла в том же окружении PostgreSQL, workspace и агента укажите собранную версию Gradle в `HGSDLC_VERSION`.

```bash
java -jar "standalone/build/libs/human-guided-sdlc-${HGSDLC_VERSION}.jar"
```

Встроенный интерфейс доступен на порту backend. Для раздельных ролей `./gradlew :api:bootJar :worker:bootJar -PskipFrontend=true` создаёт `api/build/libs/hgsdlc-api.jar` и `worker/build/libs/hgsdlc-worker.jar`. Настройки PostgreSQL, адреса worker, общая область workspace и отдельный frontend описаны в инструкциях [Docker Compose](docker-installation.md#раздельный-запуск-двух-api-и-двух-worker) и [Kubernetes](../../../deploy/k8s/README.md).

## Проверить установку

```bash
curl -fsS http://localhost:8080/actuator/health
```

Ожидается статус `UP`. Откройте frontend и войдите как `admin / admin`. Эти credentials существуют только для локальной разработки.

Перед запуском Flow с AI-нодой установите Qwen или другой [поддерживаемый coding agent](coding-agents.md). Там же описано, как задать постоянную папку сессий.

## Остановить систему

Остановите backend и frontend сочетанием `Ctrl+C`. Если PostgreSQL запускалась через `deploy/compose.dev.yaml`, остановите её следующей командой.

```bash
docker compose -f deploy/compose.dev.yaml down
```

Команда `down -v` дополнительно удаляет данные PostgreSQL и подходит только для осознанного сброса локального окружения.

[Назад: требования](prerequisites.md) · [Далее: пользовательский CLI](cli-installation.md)
