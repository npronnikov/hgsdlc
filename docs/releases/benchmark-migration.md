# Переход на бенчмарки 2.4

Changeset 127 защищает существующие `runs.launch_source=BENCHMARK` до удаления legacy таблиц. Changesets 128–129 создают новую модель. Changeset 130 удаляет `benchmark_suite_task_attachments`, `benchmark_suite_cells`, `benchmark_judge_cache`, `benchmark_suites`, `benchmark_tasks` и `projects.bench_tasks_dir`; он останавливается, если есть `RUNNING` suite или legacy клетки `PENDING`, `RUNNING`, `EVALUATING`. Changeset 131 создаёт независимый от удаляемых Run аудит ручного purge. Changeset 132 отделяет сохранённые конфигурации бенчмарков от прогонов. Применяйте всю последовательность `127–132`.

Перед обновлением остановите прежние benchmark workers и проверьте, что они завершились. Снимите резервную копию БД и persistent workspace. Проверьте объём удаляемых данных:

```sql
SELECT status, count(*) FROM benchmark_suites GROUP BY status;
SELECT status, count(*) FROM benchmark_suite_cells GROUP BY status;
SELECT count(*) FROM benchmark_tasks;
SELECT count(*) FROM benchmark_judge_cache;
SELECT count(*) FROM benchmark_suite_task_attachments;
SELECT count(*) FROM runs WHERE launch_source = 'BENCHMARK';
SELECT id, run_id, judge_run_id FROM benchmark_suite_cells
WHERE run_id IS NOT NULL OR judge_run_id IS NOT NULL;
```

Последний запрос помогает сопоставить legacy candidate/Judge Runs с их workspace. Сами Run не удаляются миграциями, но после всей последовательности `127–132` прежние Run не сохраняют защиту от автоматической очистки. Сохраните нужные workspace до обновления. Защита устанавливается при добавлении источника в новую корзину и при создании нового candidate Run; затем очистка таких Run возможна только через ручной purge с отдельной галочкой. После применения миграций проверьте схему, доступ к реестру бенчмарков, сохранение конфигурации без запуска и запуск одного нового кейса. Проверьте также повторный прогон той же конфигурации и счётчик защищённых Run в dry-run очистки. Для отката приложения восстановите резервные копии БД и workspace вместе: прежний код требует удалённые таблицы и не может работать только с откатом бинарника.

В локальной dev PostgreSQL на 2026-11-09 перед добавлением changeset 130 все пять legacy таблиц и выборка legacy Benchmark Runs содержали ноль строк. Это наблюдение не заменяет проверку рабочей БД перед обновлением.

Общий порядок установки и отката: [2.3.2 → 2.4.0](upgrade-2.3.2-to-2.4.0.md) или [2.3.1 → 2.4.0](upgrade-2.3.1-to-2.4.0.md). Возможности и ограничения: [руководство по бенчмаркам](../user-guide/benchmarks/benchmark-runs.md).
