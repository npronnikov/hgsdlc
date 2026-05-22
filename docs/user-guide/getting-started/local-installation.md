# Локальная установка из исходников

## Оглавление

- [Получить код](#получить-код)
- [Запустить PostgreSQL](#запустить-postgresql)
- [Запустить backend](#запустить-backend)
- [Запустить frontend](#запустить-frontend)
- [Проверить установку](#проверить-установку)
- [Остановить систему](#остановить-систему)
- [Быстрый режим H2](#быстрый-режим-h2)

## Получить код

```bash
git clone https://github.com/npronnikov/hgsdlc.git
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

## Запустить backend

```bash
cd backend
SPRING_PROFILES_ACTIVE=local,postgres ./gradlew bootRun
```

Профиль `local` включает development seed, профиль `postgres` — постоянную БД. Liquibase применит миграции автоматически. Backend доступен на `http://localhost:8080`.

Если Java 21 не выбрана автоматически, сначала настройте `JAVA_HOME` способом вашей ОС.

## Запустить frontend

В отдельном терминале:

```bash
cd hgsdlc/frontend
npm install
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

## Быстрый режим H2

Для краткой проверки backend можно не запускать PostgreSQL:

```bash
cd backend
./gradlew bootRun
```

Локальный профиль включается автоматически. H2 хранит данные в памяти; созданные проекты, настройки и Runs не следует считать постоянными.

[Назад: требования](prerequisites.md) · [Далее: пользовательский CLI](cli-installation.md)
