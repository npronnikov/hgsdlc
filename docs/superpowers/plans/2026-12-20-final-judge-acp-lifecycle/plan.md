# План реализации

## Краткое резюме

Подключить Final Judge бенчмарка к общему механизму `WorkerRunProcesses.Task`, который уже используется для Run, Assistant и запросов Ask Agent. Три шага ограничивают жизненный цикл ACP одной оценкой, согласуют завершение оценки с освобождением ресурсов и проверяют аварийные сценарии. Основной риск связан с публикацией результата или освобождением квоты до подтверждения завершения всех дочерних процессов.

## Архитектурные решения

- **Граница ACP-исполнения.** Открывать `WorkerRunProcesses.Task` в `AcpRuntimeAdapter.executeNodeTurn()` перед `withSessionResume()`. Сейчас единственный production-вызов этого метода приходит из `BenchmarkJudgeAcpTurn`. Все внутренние попытки восстановления сессии принадлежат одной задаче. Обычный Run использует `prepareNodeTurn()` и существующую задачу `OwnedRunDispatcher`.
- **Единая физическая очистка.** Использовать `AcpProcessManager.beginTask()` и существующий callback `afterTaskExit` в `registerStartedProcess()`. `Task.close()` подтверждает завершение конкретных launch tickets, после чего менеджер снимает регистрацию процесса.
- **Владение ресурсами.** Final Judge продолжает выполняться через `BenchmarkWorkDispatcher` на выбранном потоке. Квота Benchmark резервируется на работу судьи целиком, включая восстановление ACP-сессии. Writer permit действует до завершения очистки. Отдельная квота и приоритет ожидающего Judge управляются `AcpProcessManager`.
- **Порядок завершения.** Сначала подтверждается выход ACP и всех потомков, затем читается результат оценки и повторно проверяются исходные материалы. Публикация результата через `claims.finish()` разрешена при актуальной claim и подтверждённом завершении процесса.
- **Аварийное восстановление.** При неподтверждённом выходе сохраняются регистрация launch ticket, занятая квота и защита workspace. Использовать текущие гарантии `WorkerRunProcesses` и supervisor. Работа с БД осуществляется через существующий claim и репозиторий оценок.

## Шаги реализации

### Шаг 1 — ограничить жизненный цикл ACP Final Judge (low)

**Цель** — гарантировать очистку всех процессов, запущенных в рамках ACP-вызова судьи, до возврата из адаптера.

**Файлы**

- `backend/worker/src/main/java/ru/hgd/sdlc/adapters/plugin/agent/acp/AcpRuntimeAdapter.java` — открыть задачу в `executeNodeTurn()` и закрыть через `try-with-resources`, включая исключения из запуска, сессии, prompt и повторных попыток.
- `backend/modules/orchestration/execution/src/main/java/ru/hgd/sdlc/application/execution/port/out/AcpRuntimePort.java` — зафиксировать контракт самостоятельного вызова `executeNodeTurn()` с подтверждённой остановкой процессов перед возвратом результата. Согласовать контракт с реализацией e2e stub.
- `backend/modules/orchestration/execution/src/main/java/ru/hgd/sdlc/application/execution/support/BenchmarkJudgeAcpTurn.java` — сохранить вызов этого метода с идентификатором кейса, `NEW_SESSION`, настройками модели и read-only roots.
- `backend/standalone/src/test/java/ru/hgd/sdlc/adapters/plugin/agent/acp/AcpRuntimeAdapterTest.java` — добавить проверку закрытия задачи после успешного ответа и исключения.

**Детали реализации**

```java
public AcpTurnResult executeNodeTurn(NodeTurnRequest request) {
    try (var task = processManager.beginTask()) {
        return withSessionResume(request,
                (operation, session) -> executeNodeTurnOnce(request, operation, session));
    }
}
```

Задача открывается один раз на вызов. Существующий `registerStartedProcess()` регистрирует каждый запущенный процесс в задаче, в том числе при повторной попытке после сбоя. Результат возвращается после успешного закрытия задачи.

**Зависит от** — нет зависимостей.

**Проверка**

- Из `backend/` выполнить `./gradlew :standalone:test --tests '*AcpRuntimeAdapterTest' --tests '*AcpSessionResumeTest' --tests '*AcpCompletionProtocolTest'`.
- Подтвердить одну задачу на вызов, её синхронное закрытие и сохранение действующих правил восстановления сессии и завершения субагентов.

### Шаг 2 — согласовать завершение оценки, claim и квоту (medium)

**Цель** — подтвердить остановку процесса до чтения артефактов и обеспечить правильный порядок освобождения ресурсов при успехе и исключении.

**Файлы**

- `backend/modules/evaluation/execution/src/main/java/ru/hgd/sdlc/application/benchmark/OwnedBenchmarkJudge.java` — держать writer permit в течение оценки и освобождения квоты. Сохранить проверку актуальности claim перед `claims.finish()` и повторную проверку evidence после завершения ACP.
- `backend/worker/src/main/java/ru/hgd/sdlc/application/benchmark/BenchmarkJudgeExecution.java` — читать файл результата только после успешного возврата `acp.execute()`. Проверить обработку сообщения об ошибке очистки, чтобы неподтверждённый выход исключал публикацию валидной оценки.
- `backend/worker/src/main/java/ru/hgd/sdlc/adapters/plugin/agent/acp/AcpProcessManager.java` — проверить взаимодействие `afterTaskExit`, `stopPreparedProcess`, `judgeOwners` и `releaseBenchmarkSlot`. При необходимости скорректировать порядок освобождения квоты так, чтобы живой либо неподтверждённо остановленный процесс учитывался до подтверждения выхода.
- `backend/standalone/src/test/java/ru/hgd/sdlc/application/benchmark/OwnedBenchmarkEvidenceServiceTest.java` — проверить, что запись результата и освобождение квоты происходят после подтверждённого завершения, включая потерю claim и исключение при исполнении.
- `backend/standalone/src/test/java/ru/hgd/sdlc/adapters/plugin/agent/acp/AcpCapacityAdmissionTest.java` — проверить сохранение единственной резервированной квоты между остановкой ACP задачей и финальным освобождением квоты судьи.

**Детали реализации**

Порядок операций при нормальном выполнении

1. Получить writer permit для case ID, проверить допуск worker и зарезервировать Benchmark-слот.
2. Зафиксировать claim и попытку, подготовить workspace и evidence, выполнить ACP в общей задаче.
3. Дождаться `Task.close()` и обработать результат ACP. Проверить завершение процесса перед чтением файла оценки.
4. Повторно проверить claim и evidence, сохранить результат оценки.
5. Освободить Benchmark-слот в `finally` внутри writer permit, затем закрыть writer permit и вернуть поток исполнителю.

Сохранить существующий `acp.stop()` перед `claims.finish()` как идемпотентную проверку завершения, включая путь обработки ошибки из `BenchmarkJudgeExecution`. При успешном закрытии задачи соответствующий процесс уже вышел и снят с регистрации менеджера. При исключении закрытия задачи обработать состояние по существующим правилам подтверждения выхода и восстановления worker. Не допускать повторного prompt при неопределённом исходе остановки.

**Зависит от** — шаг 1.

**Проверка**

- Из `backend/` выполнить `./gradlew :standalone:test --tests '*OwnedBenchmarkEvidenceServiceTest' --tests '*AcpCapacityAdmissionTest' --tests '*BenchmarkWorkDispatcherTest' --tests '*BenchmarkJudgeSchemaTest' --tests '*BenchmarkJudgeComparativeValidationTest'`.
- Невалидный ответ, потеря владения кейсом и остановка worker сохраняют предусмотренные состояния оценки. При недостатке квоты не создаётся новая попытка. Квота освобождается ровно один раз после выхода процесса.

### Шаг 3 — проверить физическое завершение и зафиксировать контракт (medium)

**Цель** — проверить путь Final Judge с реально запущенным управляемым процессом и подтвердить соответствие общему ACP lifecycle.

**Файлы**

- `backend/standalone/src/test/java/ru/hgd/sdlc/adapters/plugin/shared/ManagedWorkerExecutionTest.java` — добавить регрессию через `AcpRuntimeAdapter.executeNodeTurn()` с резервированным идентификатором Judge, ACP-фикстурой и дочерним процессом. Использовать существующий `AcpShellFixture` в режиме `prompt-ok` с поддержкой `qwen/status/session/tasks`, `LaunchTicketStore` и `ManagedProcessController`.
- `backend/standalone/src/test/java/ru/hgd/sdlc/adapters/plugin/shared/WorkerRunStartAdmissionTest.java` — покрыть неподтверждённый выход и прерывание в момент очистки через существующие сценарии supervisor и launch tickets.
- `docs/spec/execution/acp_runtime.md` — описать, что Final Judge открывает общую задачу на одну оценку ACP, подтверждает выход до чтения результата и удерживает Benchmark-слот до завершения оценки.

**Детали реализации**

| Сценарий | Ожидаемое поведение |
|---|---|
| Успешная оценка с фоновым дочерним процессом | ACP и потомок завершены, launch tickets убраны до возврата результата ACP. Benchmark-слот освобождается после работы Judge. |
| Ошибка инициализации или таймаут prompt | Все процессы этой задачи очищены, возвращается существующая ошибка, следующий кейс получает свободный слот. |
| Внутренний retry ACP | Все процессы повторных попыток отслеживаются одной задачей, Benchmark-слот остаётся один. |
| Stop или потеря claim | Завершение дерева подтверждается, устаревшая оценка не публикуется. |
| Supervisor не подтвердил выход | Сохраняются launch ticket и учёт занятой квоты, повторный запуск с тем же workspace блокируется. |
| Другой Run или Assistant работает одновременно | Завершение Judge затрагивает только его launch tickets и слот. |

**Зависит от** — шаги 1 и 2.

**Проверка**

- Из `backend/` выполнить `./gradlew :standalone:test --tests '*ManagedWorkerExecutionTest' --tests '*WorkerRunStartAdmissionTest' --tests '*AcpProcessManagerTest'`.
- Проверить Linux supervisor на Linux через существующие `LinuxSubreaperProcessLauncherTest` и связанные тесты физического завершения. При недоступной платформе явно отметить эту часть проверки.
- Выполнить `./gradlew test` из `backend/`.

## Риски и способы их снижения

| Риск | Вероятность | Воздействие | Способ снижения |
|---|---|---|---|
| Вложенная задача на том же потоке | low | high | Ограничить новую задачу самостоятельным `executeNodeTurn`, проверить вызовы и обычный Run через `prepareNodeTurn`. |
| Преждевременное освобождение квоты при выходе ACP или retry | med | high | Проверить `judgeOwners`, учёт занятого слота и callback на нескольких запусках в одной задаче. |
| Чтение результата при живом потомке | med | high | Возвращать успешный ACP-результат после `Task.close()`, проверять физическое завершение на тестовом процессе. |
| Потеря claim или неподтверждённая остановка | med | high | Сохранить гарантии owner admission, supervisor и запрет повторного запуска до подтверждения выхода. |
| Ошибка очистки при закрытии задачи | med | high | Проверить сохранение исходной ошибки, состояние launch ticket и недопуск валидной оценки. |

## Критические точки

- Успешный возврат из `executeNodeTurn()` возможен только после подтверждения выхода всех процессов его задачи.
- Резервирование Benchmark-слота живёт до конца оценки, включая чтение и валидацию результата. Разрешение на следующую работу выдаётся после очистки.
- Исключения из `Task.close()` должны сохранять защиту workspace и попадать в действующий путь восстановления, даже если ACP уже выдал корректный JSON.

## Итоговые критерии готовности

- [ ] `./gradlew test` в `backend/` проходит с учётом предусмотренных платформенных пропусков.
- [ ] Нет новых предупреждений компилятора, связанных с изменением.
- [ ] Final Judge, Run, Assistant и Gate Ask используют общий механизм подтверждения завершения ACP.
- [ ] Результат Judge читается и публикуется после остановки ACP и его потомков.
- [ ] Benchmark-слот сохраняется при внутреннем retry и освобождается после завершения работы Judge.
- [ ] Ошибка, таймаут, Stop и потеря claim покрыты целевыми тестами, неподтверждённое завершение сохраняет квоту и защиту workspace.
- [ ] Завершение Judge не влияет на ACP-процессы других Run и Assistant.
