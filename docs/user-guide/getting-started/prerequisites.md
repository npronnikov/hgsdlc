# Системные требования

## Оглавление

- [Локальный запуск](#локальный-запуск)
- [Docker Compose](#docker-compose)
- [Проверка инструментов](#проверка-инструментов)

## Локальный запуск

Для запуска из исходников нужны:

- macOS или Linux (на Windows используйте WSL с Linux-инструментами);
- Git;
- Java 21;
- Node.js 22 (версия в `.nvmrc`) и npm;
- PostgreSQL или Docker Engine/Desktop с Compose plugin для её запуска;
- на Linux и WSL — Rust/Cargo и системные зависимости для [сборки process supervisor](../../../native/process-supervisor/README.md);
- для запуска AI-нод — CLI или ACP adapter выбранного coding agent.

Для браузерных регрессий предусмотрен [изолированный стенд E2E с H2](../../../testing/e2e/README.md).

## Docker Compose

Для deployment на одной VM нужны:

- Linux;
- Docker Engine и `docker compose`;
- доступ к registry с заранее собранными backend/frontend images;
- Qwen credentials в файле `settings.json`;
- доступные порты frontend, backend и PostgreSQL либо их переопределение в `.env.prod`.

Текущий backend image содержит только Qwen CLI.

## Проверка инструментов

```bash
git --version
java -version
node -v
npm -v
docker --version
docker compose version
```

В выводе Java должна быть версия 21. Если на машине несколько JDK, активируйте Java 21 перед запуском Gradle.

[Назад: установка](README.md) · [Далее: локальная установка](local-installation.md)
