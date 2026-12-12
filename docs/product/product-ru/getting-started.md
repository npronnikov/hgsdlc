---
key: getting-started
title: Установка и первый вход
group: Начало работы
order: 3.5
status: active
last_updated: 2026-12-12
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
docker compose -f deploy/compose.dev.yaml up -d --wait
docker compose -f deploy/compose.dev.yaml ps
```

Локальная конфигурация использует `localhost:5432`, базу и пользователя `hgsdlc`, пароль `hgsdlc`. Это параметры разработки. Дождитесь готовности контейнера.

## 3. Запустите backend

Подготовьте `~/.config/hgsdlc/standalone.dev.env` с постоянным ключом шифрования, настройками PostgreSQL и workspace. На Linux и WSL сначала соберите process supervisor. [Настройка локального backend](../../user-guide/getting-started/local-installation.md#подготовить-окружение-backend)

Из корня репозитория выполните:

```bash
set -a
. "$HOME/.config/hgsdlc/standalone.dev.env"
set +a
cd backend
./gradlew :standalone:bootRun
```

Оставьте терминал открытым. После миграции БД standalone поднимает API и регистрирует встроенного воркера.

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
curl -fsS http://localhost:8080/actuator/health/readiness
```

Ожидается `status: UP` в JSON-ответе. Войдите в интерфейс как `admin` с паролем `admin`. В разделе «Настройки → Мониторинг» у `Worker Solo` должен отображаться статус «Готов». Development-учётная запись предназначена только для локальной разработки.

Пустые списки проектов и запусков нормальны для новой установки. Далее [настройте агента, каталог и первый проект](journeys/first-project.md).

## Если приложение не запускается

| Признак | Что проверить |
| --- | --- |
| Ошибка подключения к БД | Готовность контейнера, доступность порта 5432 и профиль `local,postgres` |
| Ошибка версии Java | Вывод `java -version` и выбранную Java 21 |
| Интерфейс открыт, запросы завершаются ошибкой | Журнал backend, ответ `/actuator/health/readiness` и `VITE_API_TARGET`, если изменили порт backend |
| Порт интерфейса занят | Фактический адрес в выводе Vite |
| Модели отсутствуют | Установку, авторизацию и настройки агента на машине backend |

## Остановка

Остановите backend и интерфейс сочетанием `Ctrl+C`. Затем из корня репозитория остановите PostgreSQL:

```bash
docker compose -f deploy/compose.dev.yaml down
```

Для следующего запуска сохраните том PostgreSQL, файл окружения и рабочий каталог воркера. [Полная инструкция локального запуска](../../user-guide/getting-started/local-installation.md)
