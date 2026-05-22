# Системные требования

## Оглавление

- [Локальный запуск](#локальный-запуск)
- [Docker Compose](#docker-compose)
- [Проверка инструментов](#проверка-инструментов)

## Локальный запуск

Для запуска из исходников нужны:

- macOS или Linux; Windows — через совместимый shell/WSL;
- Git;
- Java 21;
- Node.js 18 или новее и npm;
- Docker Engine/Desktop с Compose plugin — если используется PostgreSQL;
- CLI или ACP adapter выбранного coding agent.

Backend может работать с H2 без Docker, но данные этого режима не сохраняются между чистыми запусками. Для полноценной локальной работы используйте PostgreSQL.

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
