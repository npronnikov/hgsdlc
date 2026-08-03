---
name: project-analysis
description: Комплексный анализ Java/Spring Boot + React проекта: назначение, объем кода, сложность архитектуры
source: auto-skill
extracted_at: '2026-06-17T12:33:11.361Z'
---

# Skill: Комплексный анализ проекта

## Когда использовать
Когда нужно быстро понять:
- Назначение и цели проекта
- Объем и сложность кодовой базы
- Архитектурное устройство
- Качество документации и тестов

## Методология анализа

### Шаг 1: Изучение документации (5 минут)
```bash
# Читать в порядке приоритета:
1. README.md — общее описание, быстрый старт
2. AGENTS.md — гайдлайны разработки
3. TODO.md — планы и roadmap
4. docs/spec/README.md — спецификации доменов
```

**Что извлечь:**
- Тип приложения (платформа/сервис/библиотека)
- Основные сценарии использования
- Ключевые технологии

### Шаг 2: Сбор метрик кода (5 минут)
```bash
# Backend (Java/Kotlin)
find backend/src/main/java -name "*.java" | wc -l        # файлы
find backend/src/main/java -name "*.java" -exec wc -l {} + | tail -1  # строки
find backend/src/test/java -name "*Test.java" | wc -l    # тесты

# Frontend (TypeScript)
find frontend2/src -name "*.ts" -o -name "*.tsx" | wc -l
find frontend2/src \( -name "*.ts" -o -name "*.tsx" \) | xargs wc -l 2>/dev/null | tail -1

# База данных
find backend/src/main/resources/db/changelog -name "*.sql" | wc -l

# Документация
find docs -name "*.md" | wc -l
```

### Шаг 3: Анализ архитектуры backend
```bash
# Структура пакетов (для Java: ru.hgd.sdlc)
find backend/src/main/java -type d -maxdepth 6 | sort

# Разбивка по слоям (DDD/Hexagonal)
find backend/src/main/java/.../domain -name "*.java" | wc -l
find backend/src/main/java/.../application -name "*.java" | wc -l
find backend/src/main/java/.../adapters -name "*.java" | wc -l
```

**Что искать:**
- Доменные области (package под domain/)
- Сервисы (application слой)
- Адаптеры (REST, persistence, messaging)
- Следует ли проектDDD или Clean Architecture

### Шаг 4: Анализ фронтенда
```bash
# Доменная архитектура: src/domains/<name>/<feature>/{api,model,ui,hooks}
ls frontend2/src/domains

# Подсчет компонентов (.tsx) и хуков (.ts) по доменам
find frontend2/src/domains -name "*.tsx" | wc -l
find frontend2/src/domains -name "use*.ts" | wc -l
```

**Что искать:**
- Используемые библиотеки (Ant Design, Material-UI и т.д.)
- Особые компоненты (редакторы кода, графы, диаграммы)
- Архитектурные паттерны (hooks, context, Redux)

### Шаг 5: Изучение конфигурации
```bash
# Backend
cat backend/build.gradle или build.gradle.kts
cat backend/pom.xml  # если Maven

# Frontend
cat frontend2/package.json
```

**Что извлечь:**
- Версия Java/Node.js
- Основные зависимости
- Тестовые фреймворки
- Интеграционные инструменты (Testcontainers, Docker)

### Шаг 6: Проверка качества
```bash
# Тестовое покрытие
find backend/src/test -name "*Test.java" | wc -l
find frontend2/src -name "*.test.*" -o -name "*.spec.*" | wc -l

# Документация спецификаций
find docs/spec -type f -name "*.md" | wc -l
ls docs/spec/*/spec.md docs/spec/*/design.md
```

## Структура отчёта

### 1. Назначение проекта (2-3 параграфа)
- **Что это:** Платформа/сервис/библиотека для X
- **Ключевые возможности:** 3-5 пунктов
- **Сценарии использования:** Когда и зачем применяют

### 2. Объем и сложность кода (таблица + анализ)

**Backend:**
- Таблица метрик (файлы/строки/тесты/миграции)
- Разбивка по слоям
- Доменные области (список)
- Оценка сложности: низкая/средняя/выше среднего/высокая
- Примеры сложной бизнес-логики

**Frontend:**
- Таблица метрик (файлы/строки/компоненты/страницы)
- Основные UI компоненты
- Используемые библиотеки
- Оценка сложности

**Документация:**
- Количество MD файлов
- Наличие спецификаций
- Качество onboarding

### 3. Общая оценка сложности
- **Уровень сложности:** с обоснованием
- **Тип архитектуры:** монолит/микросервисы,DDD/слоистая
- **Enterprise-ready:** да/нет (почему)

## Особые случаи

### Если проект не Spring Boot + React
Адаптируй команды:
- **Python/Django:** `find . -name "*.py"`, смотреть `requirements.txt`
- **Go:** `find . -name "*.go"`, смотреть `go.mod`
- **Node.js backend:** `find . -name "*.ts"` в `src/`
- **Vue:** `find . -name "*.vue"` вместо JSX

### Если нет документации
Не прекращай анализ — извлекай информацию из:
- Названия пакетов/доменов
- Названия тестов (они часто описывают сценарии)
- Комментарии в коде
- Git коммиты (`git log --oneline -20`)

### Если проект очень большой (>100K строк)
Ограничься:
- Общим количеством строк и файлов
- Ключевыми доменными областями (top-5 по размеру)
- Основными компонентами архитектуры
- Не углубляйся в каждый мелкий модуль

## Пример времени выполнения
- Маленький проект (<10K строк): 5-7 минут
- Средний проект (10-50K строк): 10-15 минут
- Крупный проект (>50K строк): 20-25 минут

## Альтернативные подходы

### Быстрая оценка (2-3 минуты)
Только:
1. README.md
2. `find . -name "*.java" | wc -l` и `wc -l`
3. Основные пакеты (`ls -la src/main/java/.../domain`)
4. package.json

### Глубокий анализ (30-40 минут)
Добавить:
1. Чтение спецификаций (`docs/spec/*/spec.md`)
2. Изучение ключевых domain сущностей
3. Просмотр основных REST контроллеров
4. Анализ миграций БД
5. Чтение тестов для понимания сценариев
