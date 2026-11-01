---
key: getting-started
title: Установка и первый вход
group: Начало работы
order: 3.5
status: active
last_updated: 2026-11-01
---

# Установка и первый вход

Если команда уже развернула HG SDLC, получите адрес и учётную запись у администратора и переходите к [первому процессу](journeys/first-project.md). GitVerse Pages размещает этот справочник; само приложение запускается отдельно.

## Выберите способ установки

| Способ | Когда использовать | Что потребуется |
| --- | --- | --- |
| Из исходников | Для знакомства и разработки | Git, Java 21, Node.js 22 из `.nvmrc`, npm; Docker Compose для PostgreSQL |
| [CLI](capabilities/operations/cli.md) | Для запуска готовой JAR без сборки | Java 21+, Node.js 18+ и npm, адрес сервера дистрибуции от администратора |
| [Docker Compose](../../user-guide/getting-started/docker-installation.md) | Для подготовленной серверной установки | Образы приложения, конфигурация БД и учётные данные агента |

Ниже пройдём локальную установку из исходников на Linux, macOS или Windows с WSL. Для работы AI-узлов дополнительно установите и авторизуйте выбранного агента на машине backend.

## 1. Получите исходники

```bash
git clone https://gitverse.ru/kakvsbere/hgsdlc.git
cd hgsdlc
```

## 2. Запустите PostgreSQL

Из корня репозитория:

```bash
docker compose -f deploy/compose.dev.yaml up -d
docker compose -f deploy/compose.dev.yaml ps
```

Локальная конфигурация использует `localhost:5432`, базу и пользователя `hgsdlc`, пароль `hgsdlc`. Это параметры разработки. Дождитесь готовности контейнера.

## 3. Запустите backend

Из корня репозитория:

```bash
cd backend
export HGSDLC_SECRET_STORE_ENCRYPTION_KEY='<сохранённый ключ Base64>'
SPRING_PROFILES_ACTIVE=local,postgres ./gradlew bootRun
```

Ключ создайте один раз командой `openssl rand -base64 32` и сохраняйте для следующих запусков; [подробная инструкция](../../user-guide/getting-started/local-installation.md#настроить-external-gates). Оставьте терминал открытым. Проверьте, что Gradle использует Java 21. Миграции БД применяются при старте приложения.

## 4. Запустите интерфейс

Во втором терминале, из корня репозитория:

```bash
cd frontend
npm ci
npm run dev
```

Откройте адрес, показанный Vite; по умолчанию это `http://localhost:5173`.

## 5. Проверьте установку

В третьем терминале:

```bash
curl -fsS http://localhost:8080/actuator/health
```

Ожидается `status: UP` в JSON-ответе. Войдите в интерфейс как `admin` с паролем `admin`. Эти данные предназначены только для локальной разработки; в общей установке используйте персональные учётные записи.

Пустые списки проектов и запусков нормальны для новой установки. Далее [настройте агента, каталог и первый проект](journeys/first-project.md).

## Если приложение не запускается

| Признак | Что проверить |
| --- | --- |
| Ошибка подключения к БД | Готовность контейнера, доступность порта 5432 и профиль `local,postgres` |
| Ошибка версии Java | Вывод `java -version` и выбранную Java 21 |
| Интерфейс открыт, запросы завершаются ошибкой | Журнал backend и ответ `/actuator/health` на порту 8080 |
| Порт интерфейса занят | Фактический адрес в выводе Vite |
| Модели отсутствуют | Установку, авторизацию и настройки агента на машине backend |

## Остановка

Остановите backend и интерфейс сочетанием `Ctrl+C`. Затем из корня репозитория остановите PostgreSQL:

```bash
docker compose -f deploy/compose.dev.yaml down
```

Данные PostgreSQL остаются в томе. Для краткой проверки возможен [режим H2](../../user-guide/getting-started/local-installation.md#быстрый-режим-h2), но его данные в памяти не сохраняются после остановки backend.
