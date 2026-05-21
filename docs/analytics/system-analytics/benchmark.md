# Функциональность: Benchmark — A/B сравнение запусков агента

## Что это

Benchmark позволяет сравнить результаты работы кодинг-агента в двух различных условиях (arm A и arm B). Классические сценарии: «со скиллом» vs «без скилла», «скилл версии 1» vs «скилл версии 2», «правило A» vs «правило B». Человек выносит вердикт: какой arm сработал лучше.

## Пользовательские сценарии

### Создание Benchmark Case

- Пользователь открывает `Benchmark.jsx`
- Заполняет: instruction (задача), проект, name (опционально)
- Указывает artifact A (тип: SKILL или RULE, id/canonical_name) — скилл/правило для arm A
- Опционально: artifact B — для arm B; если не указан, arm B запускается без скилла
- Создаётся `BenchmarkCase` в БД

### Запуск Benchmark Run

- Для существующего BenchmarkCase нажимает «Run»
- Система автоматически строит два минимальных Flow:
  ```
  ai_node (instruction + artifact A/B) → approval_node → end_node
  ```
- Создаёт два runtime Run (run_a_id, run_b_id) и запускает их параллельно (`TaskExecutor`)
- Статус: `RUNNING`

### Просмотр и вынесение вердикта

- `BenchmarkLab.jsx` (`/benchmark/lab/:caseId`) — основная лабораторная страница для конкретного кейса
- Показывает список всех BenchmarkRun кейса, позволяет запускать новые и повторные прогоны
- Система автоматически переходит в `WAITING_COMPARISON` когда оба Run достигли human_approval-гейта
- На странице отображается:
  - Полный git-diff arm A и arm B (Monaco DiffEditor)
  - diff-of-diffs (разница между дифами) для наглядного сравнения
  - Файловое дерево с фильтром: All / Different / Same
  - Граф выполнения (LiveGraph) для каждого arm в реальном времени
- Пользователь выбирает вердикт: `SKILL_USEFUL` / `SKILL_NOT_HELPFUL` / `NEUTRAL`
- Оставляет комментарий, line comments (JSON), decision scores
- После вынесения вердикта: оба гейта автоматически апрувятся от имени `benchmark-system`

### Rerun (повторный прогон)

- Из `BenchmarkLab.jsx` можно запустить повторный прогон (`rerun`) существующего BenchmarkRun
- Новый `BenchmarkRunEntity` создаётся с `source_run_id` = ID исходного Run — для трассировки истории прогонов

## Статусы Benchmark Run

| Статус | Описание |
|---|---|
| RUNNING | Оба Run ещё выполняются |
| WAITING_COMPARISON | Оба Run на гейте одобрения — готово к сравнению |
| COMPLETED | Вердикт вынесен |
| FAILED | Один или оба Run завершились с ошибкой |

## Вычисление diff

`BenchmarkDiffService`:
- `computeGitDiff(run)` — запускает `git diff` в workspace Run, возвращает unified diff
- `computeDiffOfDiffs(diffA, diffB)` — diff между двумя unified diffs (строка за строкой)
- `compareRunFiles(runA, runB)` — сравнение содержимого конкретных файлов между arm A и arm B

Дифы хранятся в `benchmark_runs.diff_a`, `benchmark_runs.diff_b`, `benchmark_runs.diff_of_diffs` — вычисляются один раз и переиспользуются.

## Конфигурация артефакта

| Поле | Описание |
|---|---|
| artifact_type | SKILL или RULE |
| artifact_id | id скилла/правила или canonical_name |
| artifact_b_type | Тип артефакта для arm B (по умолчанию = artifact_type) |
| artifact_b_id | id/canonical_name для arm B |

Если artifact B не задан — arm B запускается без скилла/правила (чистый агент).

## Бизнес-правила

- artifact A обязателен для запуска BenchmarkRun (artifact B — опционален)
- Типы artifact A и artifact B должны совпадать (нельзя SKILL vs RULE)
- Оба arm используют одного кодинг-агента: определяется из скилла/правила или из системных настроек
- При несовпадении `coding_agent` у artifact A и B — ошибка создания
- Вынести вердикт можно только при статусе `WAITING_COMPARISON`
- `skip_gates=false` — гейт одобрения **не** пропускается (нужен для фиксации состояния перед сравнением), кроме PRODUCT_OWNER-гейтов
- Если хотя бы один Run упал в FAILED — benchmark переходит в FAILED

## Связи с другими функциями

- **Runtime** — BenchmarkService является потребителем RuntimeCommandService и RunLifecycleService; benchmark Run — обычный runtime Run с флагом `skip_gates=true` (за исключением итогового approval)
- **Skills / Rules** — основная цель Benchmark — сравнение эффективности скиллов и правил
- **Flow** — Benchmark строит Flow динамически, не используя хранимые Flow из каталога
