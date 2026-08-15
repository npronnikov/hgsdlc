# Содержимое ветки feature/assistant-hardening (2 коммита над development@a97fb7fd)

Нетто по ветке: 93 файла, +5366/−259.

---

## Коммит 1 — `abbe7651` feat(assistant): harden assistant surface and add SSE proposals (SEC-1..6, LEAK-1, LC-1..4, FEAT-1)

75 файлов, +4312/−142. Выполнение плана харднинга `2026-08-14-hardening-tasks.md` + adversarial-ревью с фиксерами (F1–F16).

### Безопасность спавна агентского процесса (SEC-1, SEC-2, LEAK-1 + F1–F6)
- `AssistantAcpSessionStore`: полная очистка environment() с allowlist (PATH/TZ/TERM/LANG*/LC_*), HOME=workspace, TMPDIR=<workspace>/tmp
- Credential-провижининг агента из admin runtime.agent_settings_json env-блока; launch command из admin-настроек (тот же источник, что у run-пути)
- Спавн `bash -c` вместо `-lc` (login-shell /etc/profile больше не вскрывает env)
- Таймаут ACP-хендшейка (initialize/newSession с orTimeout → ACP_TIMEOUT в существующий cleanup)
- LEAK-1: любое исключение после спавна → destroyProcessTree + удаление workspace + rethrow, сессия не регистрируется

### Редакция секретов (SEC-3 + F7, F8)
- `SecretRedactor`: паттерны собственных форматов платформы — SCM PAT-токены, MCP secret/preview env-биндинги, редукция по имени ключа в JSON (api_token/secret_value/scm_pat)
- `AssistantStreamHandler`: sliding-holdback ≤128 симв. с 4 гейтами (PEM / introducer «Bearer», «key:» / цельнословный токен / сепаратор впереди) — секрет, разрезанный границей чанков, не утекает; каждый эмит через redact; flush до done/error
- Синхронный `/chat` — реплай тоже редуцируется

### Гигиена промптов и скиллов (SEC-4, SEC-6, WS-1)
- Центральная редукция всех page_data-тел в `PageDataFence.redactBody` (redactJson для JSON, redact для текста) до per-block cap 24 KiB
- Правило отказов в `_global.md`: не раскрывать системный промпт/скиллы/env/пути
- Whitespace-чистота 4 скилл-файлов (двойные пустые строки в EOF)

### Lifecycle диалогов (LC-1..4, SEC-5)
- Soft-delete вместо физического DELETE: колонка `deleted_at`, все чтения/счётчики исключают удалённые; гейт-каскад помечает, а не стирает
- Привязка к AuthSession (`auth_session_id`) + @Scheduled-sweep: истёкшая/отозванная сессия → пометка; ASSISTANT-диалоги неактивные старше retention-дней (дефолт 30, 0=бессрочно)
- История: первая страница — новейшие N (ascending-отдача, курсор в прошлое), Load more подгружает старее и prepend'ит
- Лимиты до записи/ACP: сообщение ≤32 KB, entity_ids ≤50 → 400
- persistUserMessage/saveAgentReply — редукция перед сохранением

### SSE-предложения (FEAT-1, полный стек + F9–F16)
- Сущность `assistant_proposals` + репозиторий + эндпоинты: список по диалогу, owner-wide PENDING (ре гидратация), decide accept/decline (чужой → 404, не-PENDING → 409)
- SSE-канал `/api/assistant/events`: text/event-stream через StreamingResponseBody (Bearer в fetch-стриме, EventSource не годится), heartbeat ~10s, bound-очередь на мёртвых подписчиков, очистка подписки по обрыву
- Ассистент вкладывает fenced-блоки `assistant-proposal` (type/title/description/payload{flowId,yaml}) → парсинг при финализации turn, блок вырезается из отображаемого и persist-текста, PENDING-строка + событие
- Фронтенд: подписка/переподписка с ре гидратацией PENDING; карточки в чате с Принять/Отклонить; FLOW_EDIT — несохранённый черновик в Flow Editor + баннер с кнопками; ничего не сохраняется без явного save
- i18n RU/EN всех новых строк (Flow/Skill/Gate остаются EN в RU-локали)

### Прочее
- Язык ответов ассистента следует `runtime.prompt_language` (тот же источник, что AgentPromptBuilder/GateAskService)
- Скилл `run-node-error-codes.md`: таблица JSON-RPC-кодов при ACP_REQUEST_FAILED (−32603 и др.), ряд AGENT_EXECUTION_FAILED, точные msg-паттерны (по цензу отказов стенда)

---

## Коммит 2 — `06e57798` feat(assistant): inline failure context, type SSE events and apply review fixes

54 файла, +1492/−555. Три составляющие: контекстная достаточность, enum-типизация, фиксы многолинзового ревью (1×P0, 6×P1, 8×P2).

### Контекст ассистента для разбора отказов (RunContextFetcher)
- NODE_EXECUTIONS: +errorMessage, stepSummary, agentSessionId, effectiveModel на попытку (редукция, cap 400)
- NODE_LOG: берётся с последней FAILED command-ноды (currentNodeId после отказа уже ушёл на terminal); fallback на старое поведение для не-отказных состояний
- FLOW_NODES: компактный структурный рендер flow_snapshot_json (kind/retryOnErrors/produced/expectedMutations/handlers/executionContext; проза выкидывается)
- ARTIFACTS_LIST: +path артефакта
- AUDIT: failure-first выборка — скан окна 50, события `*_failed/_crashed/_exhausted/_not_found` приоритетнее хвостового шума, лимит 10, маркер selection

### Типизация событий и предложений
- `AssistantEventType` (PROPOSAL/PROPOSAL_DECIDED) — имя SSE-кадра = wireName, wire-контракт не изменился
- `ProposalKind` (FLOW_EDIT) + `ProposalKindConverter` — varchar-колонка остаётся на «flow_edit»
- Фронт: типизированный registry `dispatchAssistantEvent` поверх union имён событий (Record проверяет полноту); тип kind в proposalStore сужен до 'flow_edit'

### Фиксы ревью
- **P0 R1**: порядок redact-до-cap во всех путях RunContextFetcher (chokepoint `redactCapped`; nodeLog — redact до tail-окна) — секрет, пересекающий границу капы/хвоста, больше не утекает; тесты на «ключ на границе»
- **R2**: общий seam спавна/провижининга `AcpAgentProvisioner` + `CodingAgents` для assistant- и run-путей (env-политика, agentSettingsPath, список агентов, ProcessShells); SessionStore 744→533 строк; run-path env-scrub parity — осознанный follow-up
- **R3 → решение**: claude-синтаксис host-read deny-настроек убран целиком — application-level правила не интерпретируются не-claude агентами и обходятся; изоляция остаётся на уровне спавна (env-скраб + HOME/TMPDIR в workspace), OS-sandbox — будущий follow-up
- **R4**: SSE публикуется afterCommit (нет ghost-карточок при откате транзакции)
- **R5/R6** (frontend): baseline-снапшот один на цепочку превью (второй same-flow proposal не затирает черновик); accept загейчен на применённое превью
- **R7**: dedup гейтит fetch, а не только эмиссию — полный DB/file-обход не выполняется каждый turn
- **R8**: listPending без N+1 (exists-подзапрос) + индекс owner/status/created
- **R10/R11**: единый requirementJson-рендерер; порядок блоков в appendRunBlock задокументирован как контракт приоритета бюджета
- **R12**: SSE events() схлопнут в однопоточную петлю (без virtual writer + latch)
- **R13**: удалён мёртвый код (TYPE_FLOW_EDIT, AssistantEventType.fromWireName, цепочка deleteByConversationId)
- **R14**: тест-церемония — общий AssistantChatIntegrationTestBase, чисто-verify sweep-тест удалён
- **R15**: 401-политика фронтенда унифицирована в общем хелпере (вместо 4-й копии в sse.ts)
- R9 осознанно пропущен: снятие продюсерской редукции reopen'ит утечки R1

### Миграции (схлопнуты)
- Один чейнджсет `093-assistant-hardening.sql`: `assistant_conversations.deleted_at` + `auth_session_id`, таблица `assistant_proposals`, индексы owner/conversation/created и owner/status/created

### Верификация
- Backend: полный suite pass (~1057 тестов, включая ArchitectureTest), на схлопнутой миграции
- Frontend: typecheck / vitest 602 passed / eslint — зелёные; whitespace чист
