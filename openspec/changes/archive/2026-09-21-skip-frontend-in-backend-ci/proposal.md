# Proposal

## Why

Этап `Backend (build)` в GitVerse запускает `assemble testClasses`, а зависимость `bootJar` дополнительно собирает frontend. Это дублирует отдельный этап `Frontend (build)` и связывает проверку backend со сборкой UI.

## What Changes

- Добавить существующий параметр `-PskipFrontend=true` в команду `Build (no tests)` job `backend-build` в `.gitverse/workflows/ci.yml`.
- Сохранить компиляцию main/test и упаковку backend JAR; выполнение тестов остаётся в `backend-test`.
- Сохранить поведение обычного `bootJar`: без параметра он продолжает включать frontend.

## Capabilities

### New Capabilities

Нет. Это настройка CI с использованием уже реализованного Gradle-параметра.

### Modified Capabilities

Нет. Контракт `e2e-stand-configuration` и поведение приложения не меняются. Для изменения задано `skip_specs: true`.

## Impact

Единственный целевой файл реализации — `.gitverse/workflows/ci.yml`, команда этапа `Backend (build)`. `backend/build.gradle.kts` уже поддерживает параметр; он также используется в `deploy/backend.Dockerfile`. Новые зависимости и изменения frontend/E2E job не требуются.
