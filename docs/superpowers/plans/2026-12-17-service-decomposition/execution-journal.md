# Журнал реализации Control Plane и Execution Plane

Начало работ: 18 декабря 2026 г. Текущая ветка `feature/81-cluster-configuration`, исходный код `9bc3af60e`. Согласованные документы зафиксированы в `6ce614cf2`.

## Состояние этапов

| Этап | Состояние | Результат / следующий шаг |
|---|---|---|
| 1. Исходный эталон и жизненный цикл тика | В работе | Инвентаризация и baseline suite, далее scope процесса, непрерывный тик, ограничение очереди, Assistant и проверка supervisor |
| 1.1. Event Stream и SSE | Ожидает 1 | Инвентаризация writer, транспорт, projection, авторизация, frontend cutover, нагрузка |
| 2. Scheduling | Ожидает 1 | Проверка движка, журнал и адресные обработчики, отдельный cutover каждого задания |
| 3. Доменные контракты и разбиение core | Ожидает 1.1 и 2 | Перенос вертикалей и владения данными |
| 4. Принудительные границы | Ожидает 3 | Gradle graph, ArchUnit |
| 5. Исполнение и локальные Java-контракты | Ожидает 4 | Транзакционные use cases и физические адаптеры |
| 6. Ролевая композиция / grants | Ожидает 5 | Проверка Worker scope на PostgreSQL |
| 7. Итоговая приёмка | Ожидает 6 | Full suite, deployment, нагрузка, документация |

## Исходный эталон

- До реализации существовали модули `core`, `api`, `worker`, `standalone`, независимые роли и owner routing, локальный процессный supervisor и завершённый перенос lifecycle каталога. Непрерывное выполнение распространялось на смежные AI-ноды. Обычный wake мог напрямую подавать Run в общий MVC executor. Бизнес-таймеры, требующие переноса, Event Stream и доменные Gradle-модули отсутствовали.
- Ветка была на три коммита впереди origin, рабочая копия содержала четыре незакоммиченных документа плана. Документы включены отдельным коммитом, пользовательские изменения и данные сохраняются.
- [Инвентаризация persistence и зависимостей](baseline-inventory.md) зафиксирована по исходному коду и метаданным локальной PostgreSQL. Локальная БД существовала до миграции 150, которая добавляет `catalog_operation_lease`.

| Проверка | Фактический результат |
|---|---|
| `cd backend && JAVA_HOME=<Java 21> ./gradlew test` | BUILD SUCCESSFUL, 8m 43s; XML: API 38, core 115, Worker 202, Standalone 3909 (23 skipped), 0 ошибок/падений. API/core/Worker актуальны по Gradle cache. В логах завершения были предупреждения Hikari о закрытом тестовом контейнере; итоговые тесты прошли. |
| `cd frontend && npm test` | 154 файла прошли, 1 пропущен; 2671 тест прошёл, 4 skipped, 1 unhandled `ReferenceError: window is not defined` после teardown `flowEditorHooks.test.tsx`, exit 1. Исправление fixture устраняет статические Ant Design notification timers, утверждения не изменены. Целевой повтор 175/175, exit 0. |
| `cd frontend && npm run typecheck` | exit 0 |
| `cd frontend && npm run lint` | 0 ошибок, 19 исходных warnings, exit 0 |
| `cd frontend && npm run build` | exit 0, предупреждение Vite о размере отдельных чанков |
| `:standalone:postgresMigrationTest verifyBackendModuleGraph`, состав JAR, isolated E2E | Ожидают окончания проверки реализации жизненного цикла; текущий граф и route map зафиксированы. |
| Kubernetes (2 API / 2 Worker), Linux supervisor | Предстоит отдельная приёмка на этапе 1. |

## Жизненный цикл тика

В работе. Инварианты исходного Stop/recovery, owner fencing, per-Run допуск и подтверждение выхода дерева процессов сохраняются. Следующий этап требует завершения регрессии тика.
