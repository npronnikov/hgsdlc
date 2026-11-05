# Spec Delta

## Purpose

Определить остановку работающих AI/command-нод без ожидания их нормального завершения, сохраняя единственное выполнение запуска, согласованность решений гейтов и безопасность рабочего каталога.

## ADDED Requirements

### Requirement: Active node cancellation does not wait for node completion

Система SHALL принимать разрешённую отмену run во время работающей AI/command-ноды через существующий `POST /api/runs/{runId}/cancel`, сохранять `CANCELLED` и инициировать остановку выполняющейся работы без ожидания результата ноды или её execution timeout. Это поведение SHALL действовать при первоначальном запуске, явном resume и продолжении после гейта. Ответ отмены SHALL NOT зависеть от выхода command-процесса, который обнаруживает отмену периодическим опросом. Требование не вводит новый SLA для bootstrap, Git-финализации гейта или уже начатой внешней публикации.

#### Scenario: AI node is active before the first gate
- **WHEN** уполномоченный пользователь отменяет run, ожидающий ответ активного AI-агента до первого гейта
- **THEN** API возвращает успешный ответ с `status=cancelled`, не ожидая нормального ответа агента или AI timeout
- **AND** система останавливает активный процесс агента и сохраняет отменённое исполнение ноды

#### Scenario: Command node is still running
- **WHEN** уполномоченный пользователь отменяет run во время долгой command-ноды
- **THEN** отмена сохраняется и API отвечает до нормального завершения команды
- **AND** command-процесс и его дочерние процессы завершаются через существующий механизм проверки отмены с интервалом опроса 5 секунд, а не через ожидание command timeout

#### Scenario: Run has resumed or continued after a gate
- **WHEN** работающая AI/command-нода достигнута через resume либо после Approve/Rework и пользователь отменяет run
- **THEN** отмена не ждёт результата текущей ноды и не зависит от того, каким путём началось её исполнение

### Requirement: Execution dispatch remains single owner and preserves continuation

Система SHALL выполнять не более одного tick-цикла для одного run одновременно независимо от источника start/resume/step dispatch. Повторные dispatch SHALL NOT создавать параллельные исполнения одной попытки ноды. Продолжение, принятое после изменения состояния run, SHALL NOT теряться из-за того, что предыдущий tick ещё завершает выход; после передачи исполнения состояние SHALL перечитываться. Запуски разных run SHALL NOT блокировать друг друга из-за этой координации.

#### Scenario: Duplicate dispatch arrives during an active node
- **WHEN** во время исполнения одной ноды того же run приходят повторные start, resume или step dispatch
- **THEN** текущая попытка исполняется одним worker и агент или команда не запускаются повторно

#### Scenario: Gate decision arrives while the previous worker is exiting
- **WHEN** гейт уже открыт, решение гейта разрешает продолжение, а предыдущий worker ещё завершает выход
- **THEN** продолжение выполняется после освобождения предыдущего исполнителя и не теряется
- **AND** следующий узел не исполняется одновременно двумя worker

#### Scenario: Capacity promotion overlaps worker exit
- **WHEN** run поставлен в очередь из-за ACP capacity и разрешённое освобождением capacity продолжение поступает до окончательного выхода предыдущего worker
- **THEN** run продолжает выполнение после передачи владения без второго одновременного tick-цикла и без зависания в `RUNNING` без исполнителя

### Requirement: Committed cancellation remains terminal for execution

После фиксации отмены система SHALL сохранять `CANCELLED` при позднем успешном результате или ошибке активной ноды. Она SHALL NOT запускать следующую ноду, открывать новый ожидающий гейт, планировать auto-retry или возобновлять отменённый run из ранее принятого continuation. Повторная отмена SHALL NOT создавать дополнительный переход состояния или повторное событие `run_cancelled`.

#### Scenario: Node result arrives after cancellation
- **WHEN** активная AI/command-нода возвращает результат или ошибку после фиксации отмены
- **THEN** run и отменённая попытка остаются cancelled
- **AND** следующая нода, новый ожидающий гейт и auto-retry не запускаются

#### Scenario: Pending continuation belongs to a cancelled run
- **WHEN** отложенное продолжение получает возможность исполняться после отмены run
- **THEN** оно перечитывает cancelled-состояние и завершает работу без новой попытки ноды

#### Scenario: Cancellation request is repeated
- **WHEN** уполномоченный пользователь повторяет отмену уже отменённого run
- **THEN** API возвращает cancelled-состояние без второго события `run_cancelled` и без возобновления выполнения

### Requirement: Cancellation preserves gate finalization ordering

Отмена SHALL сохранять существующий контракт ролевого approval: уже начавшаяся финализация решения гейта и отмена одного run SHALL выполняться согласованно, без частичного повторного Git-эффекта или второго transition. Если отмена зафиксирована первой, гейт SHALL оставаться `CANCELLED`, а direct decision, review outcome и recovery SHALL NOT продолжать run. Уже начатая Git-финализация SHALL иметь право завершиться до фиксации отмены; это исключение SHALL NOT распространяться на длительное выполнение AI/command-нод.

#### Scenario: Gate finalization already owns the decision
- **WHEN** отмена приходит во время начатой Git-финализации Approve/Rework
- **THEN** финализация и отмена завершаются в согласованном порядке без дублирования перехода гейта
- **AND** после фиксации отмены run не продолжает выполнять ноды

#### Scenario: Cancellation wins before a reviewer outcome or recovery
- **WHEN** отмена зафиксирована до попытки финализировать либо восстановить сохранённое решение гейта
- **THEN** гейт остаётся cancelled, история решений доступна, а новое продолжение не создаётся

### Requirement: Workspace survives cancellation teardown

Очистка рабочего каталога SHALL NOT удалять файлы run, пока его исполняющий worker ещё завершает использование каталога, даже если статус run уже `CANCELLED`. После выхода worker штатная очистка SHALL снова быть доступна без оставшейся блокировки. Отмена одного run SHALL NOT требовать ожидания исполнителей других run.

#### Scenario: Cleanup races with a cancelled command worker
- **WHEN** отмена уже сохранена, command-worker ещё завершает работу с каталогом и запускается очистка по возрасту или нехватке места
- **THEN** каталог не удаляется до выхода worker и отмена не зависает из-за взаимного ожидания очистки
- **AND** последующий штатный проход очистки после выхода worker может обработать каталог

### Requirement: Cancellation API remains compatible

Исправление SHALL сохранять существующие права доступа, URL, HTTP-форму команды без нового тела, структуру ответа и правила отмены уже завершённых run. Оно SHALL NOT вводить новый статус cancellation-requested либо требовать изменений клиента.

#### Scenario: Existing clients stop an active run
- **WHEN** Run Console или Flow Debugger отправляет существующий разрешённый запрос отмены без тела
- **THEN** API отвечает существующим представлением run, в котором отмена выражена статусом `cancelled`

#### Scenario: Actor lacks permission to operate the run
- **WHEN** пользователь без права управления run вызывает endpoint отмены
- **THEN** API возвращает существующий отказ в доступе и не меняет run или его процессы
