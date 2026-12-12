# Установка и запуск (PostgreSQL)

Документ описывает локальную установку проекта с PostgreSQL как основной БД.

## 1. Требования

- macOS/Linux (или Windows с совместимым shell)
- Git
- Java 21
- Node.js 22
- Docker Desktop (рекомендуется для локального PostgreSQL)

Проверка версий:

```bash
java -version
node -v
npm -v
docker --version
docker compose version
```

## 2. Подготовка проекта

```bash
cd /path/to/hgsdlc
```

## 3. Поднять PostgreSQL (рекомендуемый путь)

Для локальной разработки используйте `deploy/compose.dev.yaml`:

```bash
docker compose -f deploy/compose.dev.yaml up -d
```

Проверить, что контейнер запущен:

```bash
docker compose -f deploy/compose.dev.yaml ps
```

Параметры БД по умолчанию:

- host: `localhost`
- port: `5432`
- database: `hgsdlc`
- username: `hgsdlc`
- password: `hgsdlc`

## 4. Запуск backend с PostgreSQL

```bash
cd backend
export HGSDLC_SECRET_STORE_ENCRYPTION_KEY='<сохранённый ключ Base64>'
./gradlew :standalone:bootRun
```

Что важно:

- Liquibase включен и применяет миграции автоматически.
- API поднимается на `http://localhost:8080`.
- Профиль `local` создаёт development seed-пользователей; вход: `admin / admin`.
- Эти учётные данные предназначены только для локальной разработки и тестов.
- Если `8080` занят, остановите процесс или задайте `SERVER_PORT`.

Для своей PostgreSQL задайте `DB_URL`, `DB_USERNAME` и `DB_PASSWORD`. На Linux подготовьте нативный supervisor. [Настройка локального backend](../user-guide/getting-started/local-installation.md#запустить-backend)

## 5. Запуск frontend

В отдельном терминале:

```bash
cd /path/to/hgsdlc/frontend
npm ci
npm run dev
```

Frontend будет доступен на `http://localhost:5173`, API-запросы `/api` проксируются на `http://localhost:8080`.

## 6. Быстрая проверка

Проверить backend:

```bash
curl -fsS http://localhost:8080/actuator/health
```

Открыть frontend:

- `http://localhost:5173`

## 7. Остановка

Остановить backend/frontend: `Ctrl+C` в соответствующих терминалах.

Остановить PostgreSQL:

```bash
docker compose -f deploy/compose.dev.yaml down
```

Удалить volume с данными БД (опционально, осторожно):

```bash
docker compose -f deploy/compose.dev.yaml down -v
```

## 8. Тесты и артефакт

Из каталога `backend` выполните тесты всех модулей. Для отдельной миграционной задачи нужен работающий Docker.

```bash
./gradlew test
./gradlew :standalone:postgresMigrationTest
```

Сборка `./gradlew :standalone:bootJar` создаёт standalone со SPA. Тестовый H2 запускается в изолированном E2E-профиле. [Артефакты приложения](../user-guide/getting-started/local-installation.md#собрать-исполняемые-jar) · [Запуск E2E](../../e2e/README.md)

## 9. Частые проблемы

- При `Connection refused` проверьте состояние сервиса `postgres` и его опубликованный порт через `docker compose -f deploy/compose.dev.yaml ps`.
- Ошибки аутентификации БД: проверить `DB_USERNAME/DB_PASSWORD`.
- Ошибки Java: убедиться, что активна Java 21.
- Frontend не видит backend: проверить, что backend доступен на `http://localhost:8080`.
- Если видите ошибку вида `25.0.2`, убедитесь, что backend запускается на Java 21, а не Java 25.
