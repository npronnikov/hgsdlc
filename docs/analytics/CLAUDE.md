# Аналитика проекта HGSDLC

> Дата генерации: 2026-04-18  
> Инструмент: автоматический анализ кодовой базы через AI-агентов

---

## Карта материалов

```
docs/analytics/
├── CLAUDE.md                     ← этот файл — карта и правила работы
│
├── architecture.md               — контекст системы, C4-диаграммы, сервисы, потоки данных
├── decisions.md                  — ADR: 12 ключевых архитектурных решений
│
├── code/
│   ├── packages.md               — backend-пакеты: классы, роли, паттерны, dep-граф
│   ├── frontend.md               — frontend: страницы, компоненты, стек, API-интеграция
│   └── logics.md                 — логика выполнения: flow, ноды, гейты, аудит, публикация
│
├── dbml/
│   ├── schema.dbml               — полная схема БД (22 таблицы) в формате DBML
│   └── README.md                 — ER-диаграмма, группы таблиц, описание доменов
│
├── system-analytics/
│   ├── auth.md                   — аутентификация, роли, сессии
│   ├── flows.md                  — типы нод, YAML-граф, валидация
│   ├── runtime.md                — жизненный цикл Run, гейты, артефакты, аудит
│   ├── rules-skills.md           — каталог правил и скиллов, версионирование
│   ├── publication.md            — pipeline публикации в git
│   ├── benchmark.md              — A/B сравнение запусков
│   └── projects.md               — организационная единица, workspaces
│
└── api/
    └── openapi.yaml              — OpenAPI 3.0.3: ~100 эндпоинтов, 14 тегов
```

---

## Что где искать

| Вопрос | Файл |
|--------|------|
| Какие таблицы есть в БД, их поля и связи? | `dbml/schema.dbml` + `dbml/README.md` |
| Как устроена архитектура системы? | `architecture.md` |
| Почему принято то или иное техническое решение? | `decisions.md` |
| Какие backend-пакеты есть, что делает каждый класс? | `code/packages.md` |
| Как устроен frontend: страницы, компоненты, роутинг? | `code/frontend.md` |
| Как выполняется flow: ноды, переходы, checkpoint? | `code/logics.md` |
| Какие API-эндпоинты есть и каковы их контракты? | `api/openapi.yaml` |
| Как работает конкретная фича (auth / runtime / benchmark)? | `system-analytics/<feature>.md` |

---

## Форматы и соглашения

### `architecture.md`
Markdown с mermaid-диаграммами. Содержит:
- **Контекст системы** — роли пользователей, внешние зависимости
- **C4 Container diagram** — backend, frontend, БД, внешние агенты
- **Описание сервисов** — что делает каждый backend-пакет
- **Sequence diagrams** — потоки для ключевых операций (Run, Gate, Publish)

### `decisions.md`
Формат ADR. Каждое решение содержит: дату, статус, контекст, решение, последствия, альтернативы.

### `code/packages.md`
Markdown. Структура:
- Обзор архитектуры (паттерны)
- Раздел на каждый пакет: цель + таблица классов
- Mermaid-граф зависимостей пакетов
- Список ключевых паттернов

### `code/logics.md`
Markdown. По одному разделу на каждый поток выполнения. Каждый раздел содержит:
- Пошаговое описание на русском
- Mermaid sequence diagram с именами методов

### `dbml/schema.dbml`
Формат [DBML](https://dbml.dbdiagram.io/docs/). Читается инструментами dbdiagram.io, dbdocs.io.
- Все таблицы с типами и constraints
- Ref: для внешних ключей
- Note: с описанием таблицы на русском

### `api/openapi.yaml`
OpenAPI 3.0.3. Использовать с:
- **Swagger UI**: `docker run -p 8081:8080 -e SWAGGER_JSON=/api/openapi.yaml -v ./api:/api swaggerapi/swagger-ui`
- **Postman**: File → Import → OpenAPI
- **Редактор**: [editor.swagger.io](https://editor.swagger.io) (вставить содержимое)

Авторизация: `bearerAuth` (Bearer-токен из `/api/auth/login`).

### `system-analytics/*.md`
Markdown. Описание фич с точки зрения пользователя и бизнес-правил. Без диаграмм (они в `code/logics.md`).

---

## Правила актуализации

1. **Не редактировать вручную** — эти файлы генерируются автоматически через AI-анализ кодовой базы. Ручные правки будут перезаписаны при следующей регенерации.

2. **Когда обновлять:**
   - После добавления нового backend-модуля → `code/packages.md`
   - После изменения схемы БД (новая миграция) → `dbml/schema.dbml` + `dbml/README.md`
   - После добавления эндпоинтов → `api/openapi.yaml`
   - После изменения логики выполнения → `code/logics.md`
   - После ключевого архитектурного решения → `decisions.md`

3. **Как регенерировать:** Попросить AI-агента обновить конкретный файл с указанием изменённых Java/SQL/JSX файлов. Не перегенерировать всё — только затронутые материалы.

4. **Версия схемы БД:** Текущий максимум миграции — `048`. При добавлении новой — обновить `dbml/schema.dbml`.

---

## Связанные материалы

| Тип | Путь |
|-----|------|
| Планы рефакторинга | `docs/plans/refactoring/` |
| Проблемы найденные code review | `docs/plans/refactoring/problems.md` |
| AIDLC flows и skills | `docs/aidlc/` |
| Инструкция по созданию flow | `docs/create-flow-instruction.md` |
| Онбординг разработчика | `docs/developer-onboarding.md` |
| Установка и запуск | `docs/installation.md` |
