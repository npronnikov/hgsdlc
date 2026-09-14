# Human Guided SDLC

Human Guided SDLC — платформа для управляемого выполнения задач кодинг-агентом: через версии `flows`, `rules`, `skills`, публикационный pipeline и runtime с аудитом.

## Что в репозитории

- `backend/` — Spring Boot (Java 21), REST API, Liquibase, JPA.
- `frontend/` — UI на React + TypeScript + Vite (доменная архитектура, i18n-каркас RU/EN).
- `deploy/` — production compose/Dockerfiles/scripts.
- `docs/` — проектная документация.

## Быстрый старт через hgsdlc CLI

Запустить локальный сервер дистрибуции из корня репозитория:

```bash
python3 cli/server.py --host 127.0.0.1 --port 8081
```

В другом терминале установить CLI из npm-архива, который отдаёт этот сервер:

```bash
npm install -g http://127.0.0.1:8081/cli/hgsdlc-cli-latest.tgz
```

Установить управляемые зависимости и запустить приложение:

```bash
hgsdlc setup
hgsdlc run
```

CLI проверит Java 21+, установит/проверит `gigacode`, скачает JAR `human-guided-sdlc` в `~/.hgsdlc/jars` и запустит приложение через `java -jar`.

Если нужно запустить конкретную версию:

```bash
hgsdlc run --version 1.2.3
```

Если нужно выбрать порт приложения:

```bash
hgsdlc run --port 8081
```

Остановить приложение, запущенное через CLI:

```bash
hgsdlc stop
```

Посмотреть версию CLI:

```bash
hgsdlc version
hgsdlc --version
hgsdlc -v
```

Показать логи приложения:

```bash
hgsdlc logs
```

Локальный сервер дистрибуции ищет backend JAR только в папке `cli/dist`, расположенной рядом с `cli/server.py`. Имя файла не важно: версия берётся из `META-INF/MANIFEST.MF`, а сервер публикует URL и SHA-256 выбранного JAR.

Для локальной сборки JAR:

```bash
cd backend
./gradlew bootJar
cp build/libs/*.jar ../cli/dist/
```

## Ручной локальный запуск

1. Запустить backend:

```bash
cd /Users/nick/IdeaProjects/human-guided-development/backend
./gradlew bootRun
```

2. Запустить frontend (в отдельном терминале):

```bash
cd /Users/nick/IdeaProjects/human-guided-development/frontend
npm install
npm run dev
```

3. Открыть приложение:

- Frontend: `http://localhost:5173`
- Backend API: `http://localhost:8080`
- Health check: `http://localhost:8080/actuator/health`

Примечание: при таком запуске используется in-memory H2, данные не сохраняются между перезапусками backend.

## Запуск с PostgreSQL

Через CLI:

```bash
hgsdlc configure
hgsdlc run
```

1. Поднять локальный PostgreSQL:

```bash
cd /Users/nick/IdeaProjects/human-guided-development
docker compose -f deploy/compose.dev.yaml up -d
```

2. Запустить backend с профилями `local,postgres`, чтобы сохранить development seed-пользователей:

```bash
cd /Users/nick/IdeaProjects/human-guided-development/backend
export JAVA_HOME=$(/usr/libexec/java_home -v 21)
export PATH="$JAVA_HOME/bin:$PATH"
SPRING_PROFILES_ACTIVE=local,postgres ./gradlew bootRun
```

Подробно: [docs/onboarding/installation.md](docs/onboarding/installation.md)

## Полная инструкция установки

См. подробный гайд: [docs/onboarding/installation.md](docs/onboarding/installation.md)

## Конфигурация

Backend читает параметры БД из переменных окружения:

- `DB_URL`
- `DB_USERNAME`
- `DB_PASSWORD`

Если не задавать их, backend стартует на in-memory H2 (подходит для локальных быстрых запусков, но не основной режим разработки).

CLI сохраняет PostgreSQL-настройки в `~/.hgsdlc/config.env`; следующий `hgsdlc run` подставит их в окружение backend.

## Доступ для локальной разработки

- Обычный `./gradlew bootRun` автоматически активирует профиль `local`.
- Development seed-пользователь: `admin / admin`.
- Эти учётные данные не создаются в production. Первый production-администратор создаётся
  однократно из секрета по инструкции `deploy/INSTALL-PROD-VM.md`.

## Полезные команды

Сборка backend:

```bash
cd /Users/nick/IdeaProjects/human-guided-development/backend
./gradlew build
```

Сборка frontend:

```bash
cd /Users/nick/IdeaProjects/human-guided-development/frontend
npm run build
```
