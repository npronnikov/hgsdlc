# Локальная установка из исходников

Для standalone-разработки используйте `deploy/compose.dev.yaml` и `deploy/standalone.dev.env.example`. Для разработки в Kubernetes используйте отдельные манифесты и инструкцию стенда. [Kubernetes для разработки](../../../deploy/k8s/README.md)

## Оглавление

- [Получить код](#получить-код)
- [Запустить PostgreSQL](#запустить-postgresql)
- [Настроить External Gates](#настроить-external-gates)
- [Запустить backend](#запустить-backend)
- [Запустить frontend](#запустить-frontend)
- [Проверить установку](#проверить-установку)
- [Остановить систему](#остановить-систему)

## Получить код

```bash
git clone https://gitverse.ru/kakvsbere/hgsdlc.git
cd hgsdlc
```

Все следующие команды выполняются относительно корня клонированного репозитория.

## Запустить PostgreSQL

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

Перед запуском `./gradlew bootRun` установите переменные в терминале либо в Run Configuration IDE:

```bash
export HGSDLC_SECRET_STORE_ENCRYPTION_KEY='<сохранённый ключ Base64>'
export HGSDLC_EXTERNAL_GATE_CALLBACK_BASE_URL='http://127.0.0.1:8080'
```

В режиме опроса результата callback URL не требуется.

## Запустить backend

Скопируйте `deploy/standalone.dev.env.example` в отдельный файл вне репозитория. Укажите адрес, пользователя и пароль вашей PostgreSQL. Если ключ шифрования уже задан в окружении, сохраните его значение в этом файле.

```bash
HGSDLC_STANDALONE_ENV_FILE=/absolute/path/to/standalone.dev.env
set -a
source "$HGSDLC_STANDALONE_ENV_FILE"
set +a
cd backend
./gradlew bootRun
```

`bootRun` по умолчанию использует профили `local,postgres`. Профиль `local` включает development seed, профиль `postgres` подключает PostgreSQL. При запуске JAR без профиля `postgres` задайте `DB_URL`, `DB_USERNAME` и `DB_PASSWORD`. Liquibase применит миграции автоматически. Backend доступен на `http://localhost:8080`.

Если Java 21 не выбрана автоматически, сначала настройте `JAVA_HOME` способом вашей ОС.

## Запустить frontend

В отдельном терминале:

```bash
cd hgsdlc/frontend
npm ci
npm run dev
```

Если терминал уже находится в корне репозитория, используйте `cd frontend`. Vite покажет фактический адрес; по умолчанию это `http://localhost:5173`.

## Проверить установку

```bash
curl -fsS http://localhost:8080/actuator/health
```

Ожидается статус `UP`. Откройте frontend и войдите как `admin / admin`. Эти credentials существуют только для локальной разработки.

Перейдите к [настройке coding agent](coding-agents.md), прежде чем запускать Flow с AI-нодой.

## Остановить систему

Остановите backend и frontend сочетанием `Ctrl+C`, затем PostgreSQL:

```bash
docker compose -f deploy/compose.dev.yaml down
```

Команда `down -v` дополнительно удаляет данные PostgreSQL и подходит только для осознанного сброса локального окружения.

[Назад: требования](prerequisites.md) · [Далее: пользовательский CLI](cli-installation.md)
