"use strict";

const callOwners = {
  acp: "AcpTurnRunner",
  admission: "LocalRunAdmission",
  commands: "RunCommandService",
  barriers: "LabBarriersAdapter",
  createRunValidator: "CreateRunValidator",
  effects: "RunEffectService",
  events: "RunEventRepositoryAdapter",
  fixtures: "LabFixturesAdapter",
  gates: "GateRepositoryAdapter",
  mapper: "RuntimeRestMapper",
  placement: "RunPlacementTxService",
  git: "GitCommandsAdapter",
  pool: "WorkerPool",
  process: "AcpProcessAdapter.TurnProcess",
  processes: "AcpProcessAdapter",
  queries: "RunQueryService",
  receipts: "RequestReceiptRepositoryAdapter",
  registry: "WorkerRegistryService",
  review: "GateReview",
  reviews: "GateReviewRepositoryAdapter",
  routing: "RoutingRunWorkerAdapter",
  runs: "RunRepositoryAdapter",
  slot: "LocalRunAdmission.Slot",
  submissionValidator: "GateSubmissionValidator",
  textValidator: "TextValidator",
  ticks: "RunTickService",
  trace: "RunEventRepositoryAdapter",
  tx: "RunStateTxService",
  workers: "WorkerRepositoryAdapter",
  workspace: "RunWorkspaceAdapter",
};

const supportingMethodHints = {
  "AcpProcessAdapter.recover": "Находит и завершает дочерние процессы, оставшиеся от предыдущего запуска воркера.",
  "AcpProcessAdapter.start": "Запускает дочерний процесс для текущего тика и регистрирует его для остановки или восстановления.",
  "AcpProcessAdapter.TurnProcess.isAlive": "Проверяет, работает ли ещё дочерний процесс.",
  "AcpProcessAdapter.TurnProcess.clarification": "Возвращает текст уточнения из последнего сообщения ACP, если агент запросил его.",
  "AcpProcessAdapter.terminate": "Завершает процесс и его дочерние процессы в пределах указанного времени.",
  "Flow.fromCanonicalName": "Выбирает установленный в стенде Flow по имени. Если имя опущено, выбирает основной Flow.",
  "GateDecisionService.requireCurrent": "Проверяет, что Run всё ещё ожидает решения именно по этому Gate.",
  "GateRepositoryAdapter.close": "Записывает переданный статус в gate_instances и повышает версию Gate. Для FINAL_DECISION Gate ждёт решения исполнителя.",
  "GateRepositoryAdapter.get": "Читает Gate по идентификатору из PostgreSQL.",
  "GateRepositoryAdapter.input": "Читает содержимое и SHA-256 ранее принятого ввода для Gate.",
  "GateRepositoryAdapter.lock": "Читает и блокирует строку Gate до конца транзакции.",
  "GateRepositoryAdapter.messageCount": "Считает комментарии к этому Gate.",
  "GateRepositoryAdapter.messages": "Читает комментарии Gate из gate_messages в порядке записи.",
  "GateRepositoryAdapter.recordArtifact": "Вставляет путь и SHA-256 файла в artifact_versions после записи файла владельцем.",
  "GateRepositoryAdapter.storeInput": "Вставляет байты принятого ввода и SHA-256 в run_input_blob.",
  "GateReviewRepositoryAdapter.cancel": "Отменяет открытый цикл ревью для Gate.",
  "GateReviewRepositoryAdapter.finish": "Записывает COMPLETED или RETURNED_TO_ASSIGNEE в gate_review_cycles после последнего голоса.",
  "GateReviewRepositoryAdapter.get": "Читает Gate, цикл и голоса. При lock=true блокирует строку Gate в gate_instances, если цикл существует.",
  "GateReview.outcome": "Возвращает исходный вердикт. Для циклов, открытых до его появления, вычисляет итог по голосам.",
  "GateSubmissionValidator.digest": "Вычисляет SHA-256 переданных байтов и возвращает его в шестнадцатеричном виде.",
  "GateSubmissionValidator.validate": "Сверяет активный Gate, версии и допустимость решения по уже прочитанным данным.",
  "GitCommandsAdapter.invoke": "Запускает Git с переданными аргументами и проверяет результат команды.",
  "LabAgentMain.emit": "Пишет JSON-RPC сообщение в стандартный вывод агента.",
  "LabAgentMain.journal": "Записывает действие агента в журнал его сессии.",
  "LabAgentMain.load": "Возобновляет ранее сохранённую сессию ACP.",
  "LabAgentMain.newSession": "Создаёт новую сессию ACP и возвращает её идентификатор.",
  "LabBarriersAdapter.hit": "Уведомляет стенд о достижении барьера. Если барьер включён, ждёт его снятия.",
  "LabException.conflict": "Создаёт ошибку HTTP 409 для команды, конфликтующей с текущим состоянием.",
  "LabException.missing": "Создаёт ошибку HTTP 404 для отсутствующего объекта.",
  "LabException.unavailable": "Создаёт ошибку HTTP 503 для временно недоступного сервиса.",
  "LabFixturesAdapter.origin": "Возвращает путь к исходному bare-репозиторию стенда по его имени.",
  "LocalRunAdmission.release": "Освобождает занятый локальный слот Run.",
  "LocalRunAdmission.signal": "Сигнализирует текущему тику, что оператор запросил остановку.",
  "LocalRunAdmission.Slot.check": "Прерывает текущую работу, если для слота уже запрошена остановка.",
  "LocalRunAdmission.Slot.enter": "Связывает слот с начавшим работу потоком.",
  "LocalRunAdmission.Slot.leave": "Отвязывает поток от слота после завершения работы.",
  "RequestReceiptRepositoryAdapter.encode": "Преобразует запрос или ответ в JSON для записи ключа повтора.",
  "RunEffectService.remote": "Читает текущий SHA удалённой ссылки Git с помощью ls-remote.",
  "RunRepositoryAdapter.activeInProject": "Проверяет, есть ли у проекта Run, который уже получил допуск и занимает проект.",
  "RunRepositoryAdapter.advanceToAdjacentAi": "Сохраняет позицию следующей AI-ноды.",
  "RunRepositoryAdapter.allEffectsConfirmed": "Проверяет, что публикация всех репозиториев подтверждена.",
  "RunRepositoryAdapter.createAttempt": "Вставляет новую попытку с идентификаторами тика и сессии в node_executions.",
  "RunRepositoryAdapter.effect": "Читает запись публикации для конкретного репозитория.",
  "RunRepositoryAdapter.eventAt": "Вставляет событие в lab_runtime.run_events с временем, переданным вызывающим методом.",
  "RunRepositoryAdapter.firstProjectWaiter": "Читает самый старый Run в очереди проекта.",
  "RunRepositoryAdapter.get": "Читает состояние Run из PostgreSQL по его идентификатору.",
  "RunRepositoryAdapter.ids": "Возвращает Run этого воркера в указанном статусе в порядке очереди.",
  "RunRepositoryAdapter.lock": "Читает и блокирует строку Run до конца транзакции.",
  "RunRepositoryAdapter.lockProject": "Блокирует строку проекта и читает правило параллельных запусков.",
  "RunRepositoryAdapter.markWaitingGate": "Переводит Run в WAITING_GATE и сохраняет, какой Gate открыт.",
  "RunRepositoryAdapter.matches": "Сверяет сохранённого владельца и версию назначения с полученной командой.",
  "RunRepositoryAdapter.repositorySources": "Читает исходные ветки и уже сохранённые SHA репозиториев Run.",
  "RunRepositoryAdapter.resumeAttempt": "Записывает новый тик и RUNNING в существующую строку node_executions.",
  "RunRepositoryAdapter.session": "Читает идентификатор ACP-сессии сохранённой попытки.",
  "RunRepositoryAdapter.setAttemptState": "Записывает новый статус попытки.",
  "RunRepositoryAdapter.setOutcome": "Записывает итоговый статус Run и описание ошибки.",
  "RunStateTxService.currentPermit": "Проверяет, что результат относится к активной попытке и её тику.",
  "RunStateTxService.guarded": "Проверяет инкарнацию воркера и блокирует Run действующего назначения.",
  "RunEventRepositoryAdapter.record": "Пытается вставить диагностическое событие в lab_runtime.run_events. Ошибку записи логирует на уровне DEBUG.",
  "RunCommandService.wakeFromScheduler": "После COMMIT назначения ставит отправку сигнала владельцу в пул lab-wake-*.",
  "RunWorkspaceAdapter.path": "Собирает путь к рабочему каталогу текущей версии назначения на томе владельца.",
  "RuntimeRestMapper.toSessionMode": "Преобразует ai_session_mode в значение SessionMode в памяти. При неизвестном режиме возвращается HTTP 400.",
  "WorkerRegistryService.observeAvailability": "Обновляет доступность воркеров по heartbeat. Владельцы уже назначенных Run сохраняются.",
  "WorkerRegistryService.binding": "По Run находит действующего владельца, версию назначения и адрес внутреннего API.",
  "WorkerRegistryService.incarnation": "Возвращает идентификатор этой JVM, созданный при запуске до регистрации воркера.",
  "WorkerRegistryService.isReady": "Проверяет, что этот воркер закончил запуск и принимает работу.",
  "WorkerRegistryService.local": "Проверяет, что команда пришла текущей инкарнации воркера и относится к её назначению.",
  "WorkerRegistryService.self": "Возвращает имя, адрес и идентификатор текущей инкарнации воркера.",
  "WorkerRegistryService.workerId": "Возвращает имя этого pod для журнала и регистрации воркера.",
  "WorkerRepositoryAdapter.expired": "Сверяет heartbeat воркера с текущим временем PostgreSQL.",
  "WorkerRepositoryAdapter.observe": "Пишет UNREACHABLE в lab_runtime.run_workers для READY-воркеров с просроченным heartbeat.",
  "WorkerRepositoryAdapter.shortestQueue": "Выбирает готового воркера с самой короткой очередью, исключив указанного владельца.",

  "action.get": "Синхронно вызывает переданную лямбду в текущей транзакции для нового ключа повтора.",
  "afterRelease.run": "Вызывает обработчик после освобождения слота, чтобы продолжить подбор работы.",
  "client.post": "Начинает формировать внутренний HTTP POST к воркеру.",
  "deliveries.execute": "Ставит доставку wake в очередь отдельного пула потоков.",
  "executor.execute": "Ставит работу в очередь локального исполнителя.",
  "log.debug": "Записывает диагностическое сообщение уровня DEBUG.",
  "log.warn": "Записывает предупреждение с причиной ошибки.",
  "reader.readLine": "Читает одну строку протокола из вывода дочернего процесса.",
  "response.cancel": "Отменяет ожидание ответа дочернего процесса.",
  "response.get": "Ждёт результат запроса к дочернему процессу в пределах заданного времени.",
  "task.execute": "Выполняет работу Run в занятом слоте.",
  "writer.flush": "Передаёт накопленный вывод дочернему процессу.",
  "writer.newLine": "Завершает строку сообщения протокола.",
  "writer.write": "Пишет сообщение протокола во входной поток дочернего процесса.",

  "Files.createDirectories": "Создаёт каталог вместе с отсутствующими родительскими каталогами.",
  "Files.createTempDirectory": "Создаёт временный каталог в указанном месте.",
  "Files.createTempFile": "Создаёт временный файл в указанном месте.",
  "Files.delete": "Удаляет указанный файл или пустой каталог.",
  "Files.deleteIfExists": "Удаляет указанный файл, если он существует.",
  "Files.exists": "Проверяет, есть ли файл или каталог по этому пути.",
  "Files.isRegularFile": "Проверяет, что путь указывает на обычный файл.",
  "Files.isSymbolicLink": "Проверяет, является ли путь символической ссылкой.",
  "Files.move": "Перемещает файл или каталог с указанными параметрами.",
  "Files.newInputStream": "Открывает поток для чтения файла с диска.",
  "Files.readAllBytes": "Читает содержимое файла как массив байтов.",
  "Files.readString": "Читает содержимое файла как текст.",
  "Files.walk": "Обходит каталог и его содержимое.",
  "Files.write": "Записывает байты в файл.",
  "Files.writeString": "Записывает текст в файл.",
  "HexFormat.of": "Получает форматировщик для шестнадцатеричного представления байтов.",
  "Instant.now": "Возвращает текущее время JVM.",
  "List.of": "Создаёт неизменяемый список из указанных значений.",
  "Map.copyOf": "Создаёт неизменяемую копию отображения.",
  "Map.of": "Создаёт неизменяемое отображение из указанных пар ключ и значение.",
  "MessageDigest.getInstance": "Выбирает алгоритм вычисления хеша по имени.",
  "Optional.empty": "Возвращает пустой результат.",
  "Path.of": "Преобразует строку в путь файловой системы.",
  "Thread.currentThread": "Возвращает поток, который выполняет этот код.",
  "Thread.interrupted": "Читает и сбрасывает признак прерывания текущего потока.",
  "Thread.ofVirtual": "Создаёт настройщик для запуска виртуального потока.",
  "Thread.sleep": "Приостанавливает текущий поток на заданное время.",
  "UUID.fromString": "Преобразует строку в UUID.",
  "UUID.randomUUID": "Создаёт новый случайный UUID.",
  "jdbc.query": "Выполняет SQL-запрос и преобразует строки результата в объекты.",
  "jdbc.queryForList": "Выполняет SQL-запрос и возвращает список результатов.",
  "jdbc.queryForObject": "Выполняет SQL-запрос для получения одного значения или объекта.",
  "jdbc.update": "Выполняет SQL-запись через текущее соединение и возвращает число изменённых строк.",
  "json.readTree": "Разбирает JSON в дерево полей и значений.",
  "json.readValue": "Преобразует JSON в объект нужного типа.",
  "json.writeValueAsString": "Преобразует объект в строку JSON.",
};

const commonMethodHints = {
  actor: "Возвращает имя оператора, от которого пришла команда или запись.",
  alias: "Возвращает короткое имя репозитория в workspace.",
  anyMatch: "Проверяет, подходит ли хотя бы один элемент под условие.",
  append: "Добавляет значение в конец собираемого текста.",
  asBoolean: "Читает логическое значение узла JSON.",
  asInt: "Читает целое число из узла JSON.",
  asLong: "Читает длинное целое число из узла JSON.",
  asText: "Читает текстовое представление значения JSON.",
  assignment: "Возвращает назначение Run с владельцем, инкарнацией и версией.",
  assignmentVersion: "Возвращает номер текущего назначения Run.",
  attemptId: "Возвращает идентификатор активной или возобновляемой попытки.",
  available: "Показывает, доступен ли владелец для внутреннего вызова.",
  baseSha: "Возвращает сохранённый SHA базового коммита репозитория.",
  bases: "Возвращает базовые SHA всех репозиториев из манифеста.",
  body: "Задаёт или возвращает содержимое сообщения.",
  bytes: "Возвращает байты ввода или прочитанного файла.",
  candidates: "Возвращает все проверенные кандидатуры из пула воркеров.",
  complete: "Проверяет, собраны ли все голоса для завершения ревью.",
  contains: "Проверяет наличие значения.",
  containsKey: "Проверяет, есть ли такой ключ в таблице или коллекции.",
  contentType: "Устанавливает тип содержимого HTTP-запроса.",
  context: "Возвращает контекст для следующего промпта агента.",
  continuationId: "Возвращает Gate с принятым решением, которое ещё нужно применить.",
  cycleId: "Возвращает идентификатор цикла ревью.",
  decision: "Возвращает выбранное решение по Gate или голосу.",
  digest: "Возвращает или вычисляет хеш переданного содержимого.",
  equals: "Сравнивает значения на равенство.",
  exclusion: "Возвращает причину, по которой воркер исключён из выбора.",
  feature: "Возвращает текст задачи, переданный при создании Run.",
  filter: "Оставляет элементы, которые проходят условие.",
  findFirst: "Возвращает первый найденный элемент.",
  forEach: "Выполняет действие для каждого элемента.",
  formatHex: "Преобразует байты в шестнадцатеричную строку.",
  formatted: "Подставляет аргументы в шаблон строки.",
  gateId: "Возвращает идентификатор связанного Gate.",
  gateVersion: "Возвращает версию Gate, которую видел отправитель команды.",
  get: "Извлекает значение из результата.",
  getBoolean: "Читает логическое значение из строки результата SQL.",
  getBytes: "Преобразует текст в байты в указанной кодировке.",
  getClass: "Возвращает тип объекта во время выполнения.",
  getFirst: "Возвращает первый элемент последовательности.",
  getInt: "Читает целое число из строки результата SQL.",
  getLong: "Читает длинное целое число из строки результата SQL.",
  getMessage: "Возвращает текст исключения.",
  getNameCount: "Возвращает число компонентов пути.",
  getParent: "Возвращает родительский каталог пути.",
  getSimpleName: "Возвращает короткое имя класса без пакета.",
  getString: "Читает текстовое значение из строки результата SQL.",
  has: "Проверяет наличие заданного поля в узле JSON.",
  id: "Возвращает идентификатор записи или объекта.",
  ifPresent: "Вызывает указанное действие, если результат содержит значение.",
  incarnation: "Возвращает идентификатор конкретного запуска JVM воркера.",
  interrupt: "Устанавливает признак прерывания для потока.",
  isAbsolute: "Проверяет, что путь абсолютный.",
  isBlank: "Проверяет, что строка пустая или состоит из пробельных символов.",
  isEmpty: "Проверяет, пусто ли значение или результат.",
  isPresent: "Проверяет, есть ли значение в результате.",
  kind: "Возвращает тип Gate, например уточнение или одобрение.",
  length: "Возвращает длину строки.",
  map: "Преобразует каждый элемент в новое значение.",
  mayStop: "Проверяет, допускает ли текущий статус Run остановку.",
  name: "Возвращает программное имя значения перечисления.",
  orElseThrow: "Возвращает значение или выбрасывает указанную ошибку, если его нет.",
  path: "Возвращает путь файла или дочернее поле JSON по имени.",
  position: "Возвращает текущую позицию Run в Flow.",
  previous: "Возвращает SHA удалённой ссылки до публикации.",
  projectId: "Возвращает идентификатор проекта Run.",
  put: "Записывает значение по ключу.",
  readNBytes: "Читает не больше заданного числа байтов из потока.",
  reason: "Возвращает обоснование голоса.",
  resolve: "Дописывает относительную часть к указанному пути или адресу.",
  retrieve: "Подготавливает чтение HTTP-ответа. Запрос отправляется при чтении тела или статуса.",
  reverseOrder: "Возвращает сравнение для обратного порядка.",
  role: "Возвращает роль, от имени которой подан голос.",
  runId: "Возвращает идентификатор Run для ответа или следующей команды.",
  sessionMode: "Возвращает выбранный режим ACP-сессии.",
  sharedSession: "Возвращает идентификатор общей сессии агента для Run.",
  size: "Возвращает число элементов или полей.",
  sorted: "Упорядочивает элементы по указанному правилу.",
  sourceRef: "Возвращает исходную ветку, от которой готовится workspace.",
  start: "Запускает подготовленную работу или поток.",
  startsWith: "Проверяет заданное начало строки или пути.",
  state: "Возвращает сохранённое состояние записи или эффекта.",
  status: "Возвращает текущий статус записи.",
  stream: "Открывает поток обработки элементов коллекции.",
  strip: "Удаляет пробельные символы с краёв строки.",
  substring: "Возвращает часть строки от указанного индекса.",
  toBodilessEntity: "Получает HTTP-статус и заголовки ответа. Тело здесь не читается.",
  toHandle: "Возвращает дескриптор процесса для проверки и управления.",
  toList: "Собирает результат потока в список.",
  toRealPath: "Возвращает действительный путь к существующему файлу.",
  toString: "Преобразует значение в строку.",
  uri: "Устанавливает адрес назначения HTTP-запроса.",
  url: "Возвращает адрес внутреннего API воркера.",
  version: "Возвращает версию Gate или цикла ревью для проверки конкурентных изменений.",
  votes: "Возвращает уже записанные голоса ревью.",
  wanted: "Возвращает SHA, который должен появиться в удалённой ссылке после публикации.",
  workerId: "Возвращает имя назначенного воркера.",
  jsonb_agg: "Собирает строки PostgreSQL в массив JSON для снимка.",
  jsonb_build_object: "Создаёт объект JSON из пар ключ и значение для снимка.",
  octet_length: "Считает длину сохранённого содержимого в байтах.",
  to_jsonb: "Преобразует строку PostgreSQL в JSON для снимка.",
};

const javaControlWords = new Set(["assert", "catch", "for", "if", "new", "return", "switch", "synchronized", "throw", "try", "while"]);

const javaKeywords = new Set((
  "abstract assert boolean break byte case catch char class continue default do double else enum extends final finally " +
  "float for if implements import instanceof int interface long native new non-sealed null package permits private " +
  "protected public record return sealed short static super switch synchronized this throw throws transient try var " +
  "void volatile while yield true false"
).split(" "));
const sqlKeywords = new Set((
  "ADD AFTER ALL ALTER AND ANY AS ASC BEFORE BEGIN BIGINT BOOLEAN BY CASE CHECK COALESCE COMMIT CONFLICT CONSTRAINT " +
  "CREATE DECLARE DEFAULT DELETE DESC DISTINCT DO DROP ELSE END EXISTS FALSE FOR FOREIGN FROM FUNCTION GROUP HAVING " +
  "IF IN INDEX INSERT INT INTEGER INTO IS JOIN JSON JSONB LANGUAGE LEFT LIMIT LOCK NOT NULL OF OFFSET ON OR ORDER " +
  "OUTER PRIMARY REFERENCES REPLACE RETURN RETURNING RETURNS RIGHT SELECT SET TABLE TEXT THEN TIMESTAMPTZ TRIGGER " +
  "TRUE UNION UNIQUE UPDATE USING UUID VALUES WHEN WHERE WITH"
).split(" "));
const javaSyntax = /(?<comment>\/\/[^\n]*|\/\*[\s\S]*?\*\/)|(?<string>"""[\s\S]*?"""|"(?:\\.|[^"\\\n])*"|'(?:\\.|[^'\\\n])*')|(?<number>\b(?:0[xX][\da-fA-F_]+|\d[\d_]*(?:\.\d[\d_]*)?)[dDfFlL]?\b)|(?<word>\bnon-sealed\b|@?[A-Za-z_$][\w$]*)|\n/g;
const sqlSyntax = /(?<comment>--[^\n]*|\/\*[\s\S]*?\*\/)|(?<string>'(?:''|[^'])*'|"(?:""|[^"])*")|(?<number>\b\d+(?:\.\d+)?\b)|(?<word>[A-Za-z_][\w$]*)|\n/g;

// Offsets refer to the original line, including indentation and spaces inside literals.
function sourceTokens(source, sql) {
  const lines = [[]];
  let lineStart = 0;
  for (const match of source.matchAll(sql ? sqlSyntax : javaSyntax)) {
    const {comment, string, number, word} = match.groups;
    let kind;
    if (comment !== undefined) kind = "comment";
    else if (string !== undefined) kind = "string";
    else if (number !== undefined) kind = "number";
    else if (word && (sql ? sqlKeywords.has(word.toUpperCase()) : javaKeywords.has(word))) kind = "keyword";
    else if (word && !sql && /^(@|[A-Z])/.test(word)) kind = "type";
    if (!kind && match[0] !== "\n") continue;

    const parts = match[0].split("\n");
    let offset = match.index;
    for (const [index, part] of parts.entries()) {
      if (index > 0) {
        lines.push([]);
        lineStart = offset;
      }
      if (kind && part.length) {
        lines.at(-1).push({start: offset - lineStart, end: offset - lineStart + part.length, kind});
      }
      offset += part.length + 1;
    }
  }
  return lines;
}

function* methodTokens(line) {
  for (const match of line.matchAll(/::\s*([A-Za-z_$][\w$]*)|\b([A-Za-z_$][\w$]*)(?=\s*\()/g)) {
    const name = match[1] ?? match[2];
    const index = match.index + match[0].length - name.length;
    const prefix = line.slice(0, index).trimEnd();
    if (javaControlWords.has(name) || prefix.endsWith("@") || /\bnew$/.test(prefix)) continue;
    const receiver = /([\w$.]+)\s*(?:\.|::)$/.exec(prefix)?.[1];
    yield {name, index, receiver: receiver ?? (prefix.endsWith(".") ? "" : null)};
  }
}

const backendCallHints = {
  "commands.createRun": {
    name: "ExecutionCommandUseCase.createRun",
    explanation: "Синхронно подготавливает Run и сохраняет его через RunStateTxService.createRun. Возвращает записанный Run в RunCreationFacade.",
  },
  "commands.dispatchStartRun": {
    name: "ExecutionCommandUseCase.dispatchStartRun",
    explanation: "Передаёт старт сохранённого Run в локальный executor.",
  },
};

function supportingMethod(frame, {name, receiver}) {
  const backend = frame.file.startsWith("backend-");
  const backendHint = backend ? backendCallHints[receiver + "." + name] : null;
  if (backendHint) return backendHint;
  const owner = receiver == null ? frame.file.split(".")[0] : (backend ? receiver : callOwners[receiver] ?? receiver).split(".").at(-1);
  const qualified = owner ? owner + "." + name : name;
  const exact = methodHints[qualified] ?? supportingMethodHints[qualified];
  const explanation = exact ?? commonMethodHints[name];
  if (!explanation) return null;
  return {name: exact && receiver !== "" ? qualified : receiver ? receiver + "." + name : name, explanation};
}
