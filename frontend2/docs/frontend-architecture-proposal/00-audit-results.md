# 0. Результаты аудита: текущие проблемы (ground truth)

Полный каталог того, что не так с `frontend/` сегодня. Это **эмпирический фундамент** предложения: каждый последующий раздел опирается на факты отсюда, а не на оценки. [`01-current-state.md`](./01-current-state.md) — инвентаризация фактов (что есть), [`02-problems.md`](./02-problems.md) — краткая выжимка проблем; этот файл — **исчерпывающий** перечень по результатам аудита кода.

**Масштаб и давность.** Аудит проведён 2026-07-18; цифры обновлены 2026-07-21 по коду `frontend/src`. Раздел **самодостаточен** — аудит инлайнен сюда целиком, внешних документов Proposal не требует.

**Метод.** Каждая проблема помечена серьёзностью: **[HIGH]** бьёт по главной цели («контекст кодинг-агента не взрывается», читаемость, риск поломки), **[MEDIUM]** — заметный долг, **[LOW]** — мелочь/запах. Каждая привязана к измеримому факту (числу, копии, file:line).

---

## 0.1 Ключевые метрики

> Все счётчики пересчитаны 2026-07-21 по `frontend/src/`.

- **217 файлов, ~46.5k строк** (141 `.jsx`, 54 `.js`, 1 `.ts`, 21 `.test.mjs`, 64 `.test.jsx`).
- **12 god-файлов 916–1899 строк**; топ: `BenchmarkLab.jsx` 1899, `Settings.jsx` 1600, `NodeDetailPanel.jsx` 1544, `FlowDebugger.jsx` 1499, `useFlowEditor.js` 1475, `SkillEditor.jsx` 1249, `NodeEditPanel.jsx` 1121, `Schedule.jsx` 1103, `ProductPipelineMvp.jsx` 1097, `Users.jsx` 967, `RunDetailView.jsx` 947, `RunLaunch.jsx` 916.
- **API-слой покрывает ~5%**: 3 тривиальных модуля (`schedules`/`teams`/`users`) на ~13 сущностей; `apiRequest(...)` вызывается **inline из 43 файлов** (4 самых сложных домена — flows/runs/settings/skills — модуля не имеют вовсе).
- **43 файла** дёргают `apiRequest(...)` inline (44 — с учётом тестового).
- **13 копий** `Idempotency-Key` двумя механизмами (`uuid` и `crypto.randomUUID()`); **71 ручной snake→camel маппинг** в одном `useFlowEditor.js`.
- **~1159 строк мёртвого кода**: `ActionCenter` 256, `ArtifactViewer` 213, `GateApproval` 236, `GateInput` 277, `autonomyDashboard.js` 177. ⚠️ `catalogIdScope.js` (7 строк) **не мёртвый** — 3 живых импортёра, это две identity-функции.
- **styles.css** — 201 КБ / **10367 строк**, **341** `!important`, **122** `.ant-*` override, ~59 утечек тёмной темы, `isDark` в 35 файлах.
- **Тесты:** 64 `.test.jsx` + 21 `.test.mjs`; страниц-модулей 33, из них лишь **15 имеют хотя бы один тест (~45%)**.
- **3 независимые реализации polling**; 2 Context (Auth/Theme), нет стора, нет cross-tab sync.
- **8 почти идентичных role-гард-обёрток** в `App.jsx`; связь «страница → хедер» — через 2 magic-string DOM-ID, от которых зависят 39 страниц.

---

## 0.2 Каталог проблем (по сквозным срезам)

### 0.2.1 God-файлы — смешанные ответственности

Все 12 крупнейших файлов большие по одной причине: в одном React-компоненте/хуке совмещены 4–7 ортогональных дел (UI-state на 20–40 `useState`, сетевые вызовы, форматтеры, встроенные модалки, state-машины, ветвление по 5 видам сущностей, JSX-вёрстка 380–880 строк).

- **[HIGH] `BenchmarkLab.jsx` (1899)** — лаборатория бенчмарков + редактор скиллов + line-comment CRUD + вердикт-флоу: 8 ответственностей (UI-state ~21%, API ~16%, Monaco/декорации ~10%, context-menu state-machine ~6%, line-comments ~10%, visibility/fullscreen ~6%, версии A/B ~5%, JSX ~26%).
- **[HIGH] `Settings.jsx` (1600)** — шесть посторонних доменов в одном файле: runtime / catalog / git / API keys / webhooks / cleanup. `WebhooksSection` одна весит ~18%, плюс SCM-provider CRUD встроен в главный компонент.
- **[HIGH] `NodeDetailPanel.jsx` (1544)** — dual-purpose: run-level панель + node-level панель (два интерфейса в одном файле через один `if`) + ~250 строк утилит (glob/path-matching, publish-UI-логика), которые должны лежать в `utils/`.
- **[HIGH] `FlowDebugger.jsx` (1499)** — page + вложенный `DraftYamlEditor` + `ExecutionTimeline` + run-lifecycle state-machine + ~100 строк логики ресайза info-панели.
- **[HIGH] `useFlowEditor.js` (1475)** — god-хук, возвращает ~60 значений и тащит: ручной YAML-сериализатор (225 строк), мутации графа нод (300 строк), API (265 строк) — три чистых механизма в одном замыкании.
- **[HIGH] `ProductPipelineMvp.jsx` (1097)** — второй ран-лаунчер параллельно RunConsole/FlowDebugger + собственные gate-панели (**дубликат** существующего каталога `components/run/gate/`) + анимация/layout state-machine + собственный polling.
- **[MEDIUM] `SkillEditor.jsx` (1249)** — file-tree virtual FS + skill CRUD + Monaco-scroll-sync + **дублированные version-утилиты** (переопределяет то, что уже экспортирует `flowVersionUtils.js`).
- **[MEDIUM] `Schedule.jsx` (1103)** — расписание + мульти-репо alias-mapping + форма запуска + фильтры/статистика; alias-логика собрана заново вместо `utils/repositoryLaunch.js`.
- **[MEDIUM] `NodeEditPanel.jsx` (1121)** — почти чистый рендер, но огромный за счёт 5 веток node-kind (~880 строк JSX). Лечится только выносом каждой формы ноды в подкомпонент.
- **[MEDIUM] `Users.jsx` (967)** — пользователи + команды + смена пароля + две workspace-моды + статистика + 3 встроенные модалки.
- **[MEDIUM] Сквозное по god-файлам**: version-утилиты дублируются (3 копии), gate-панели дублируются (`ProductPipelineMvp` vs каталог `components/run/gate/`), модалки встроены в страницы (5 в `Settings`, 3 в `Users`).

### 0.2.2 API-слой — децентрализация и дублирование

Транспорт健全 (`api/request.js`, 67 строк: envelope unwrap, 204→null, 401 event-bus), но всё поверх него пере-реализовано в каждом потребителе.

- **[HIGH] Покрытие ~5%**: 3 тривиальных pass-through модуля против 43 inline-сайтов; `api/flows.js`, `api/runs.js`, `api/settings.js`, `api/skills.js`, `api/gates.js`, `api/projects.js`, `api/benchmarks.js`, `api/auth.js`, `api/webhooks.js` — отсутствуют. Это не решение по сложности, а остаток незавершённой миграции.
- **[HIGH] snake→camel маппинг пишется руками в каждом сайтах и дублируется даже внутри одного файла**: `useFlowEditor.js` — 71 назначение; `loadFlow` и `handleVersionSelect` — почти байт-идентичные 35-строчные блоки одного «типа». Смена поля бэка ломает/мутирует каждую копию независимо.
- **[MEDIUM] `Idempotency-Key` генерится inline в 13 сайтах двумя механизмами** (`uuid` vs `crypto.randomUUID()`), дословно копипастой. Нет центральной политики, нет enforcement'а — легко забыть на новом эндпоинте.
- **[MEDIUM] `request.js` бросает plain `Error` с кодом, склеенным в строку** — потребители не могут ветвиться по коду бэка (`err.code === 'CONFLICT'`) без парсинга текста; нет класса `ApiError` с `.status/.code/.message`.
- **[MEDIUM] AbortController/race-guard дублируется в каждом каталог-листинге** (байт-идентичные 4-строчные блоки в `Flows`/`Skills`/`Subagents`) и работает только благодаря недокументированному спреду `...options`.
- **[MEDIUM] Пагинация несогласована**: каталог — cursor+has_more (triplicated), раны/гейты — хардкод `?limit=200/500/50` (молчаливое обрезание), проекты/skills-каталог — без лимита вовсе. «Список ранов» в разных файлах зовёт 50, 200 и 500.
- **[MEDIUM] PATCH vs PUT несогласованы, в т.ч. внутри одной страницы** (`Settings.jsx` мешает PATCH для SCM-provider и PUT для runtime/catalog/webhook). Идемпотентность шлётся на creates, но не на updates — тоже без документации.
- **[LOW] Form-validation vs API-error disambiguation (`if (err?.errorFields) return`) копипастится** в каждый form-driven handler; забыть — и отмена валидации покажется «Failed to save».
- **[LOW] `request.js` сцеплен с auth**: читает `localStorage.authToken` на каждом вызове, диспатчит `auth:unauthorized`, чистит токен — транспорт не переиспользовать для не-авторизованного трафика.
- **[LOW] Две разные polling-стратегии** для одного понятия (run-data vs run-hooks) без общего хука.
- **[LOW] Envelope-unwrap молча возвращает не-envelope payload** — маскирует дрейф контракта (`status:'running'` от catalog/repair возвращается raw).

### 0.2.3 Переиспользование и копипаста (вкл. мёртвый код)

`utils/` (53 файла) факторён хорошо для тяжёлой доменной логики; проблемы концентрируются в (1) дублировании generic-примитивов и (2) слое мёртвого shared-кода.

- **[HIGH] Мёртвые shared-компоненты и gate-страницы дублируют живую логику (982 LOC)**: `ActionCenter.jsx` (256, 0 импортёров), `ArtifactViewer.jsx` (213, 0), `GateApproval.jsx` (236) + `GateInput.jsx` (277) — не подключены в `App.jsx` (роуты ведут на `HumanGate.jsx` → `components/run/gate/GatePanel.jsx`). Три копии `resolveDiscardUnavailableReason` + `DISCARD_DESTRUCTIVE_WARNING`.
- **[HIGH] `formatDate`/`formatDateTime` дублированы 6+ раз** с разными `timeStyle` и fallback-on-NaN, при том что `utils/runConsoleFormat.js` и `utils/benchmarkLabFormat.js` уже экспортируют его — страницы их игнорируют.
- **[HIGH] `detectLanguage` — 3 живые копии с расходящимися таблицами расширений** (14 vs 8 расширений): `.kt`/`.scss` в гейт-диффе рендерятся plaintext, в BenchmarkLab — kotlin/css.
- **[MEDIUM] `runCodeDataSource` и `gateCodeDataSource` дублируют `normalizeChange`/`normalizeRepositoryGroups`/`loadRaw` дословно** (~13 строк × 2); автор сам отметил комментарием «как и runCodeDataSource.loadRaw».
- **[MEDIUM] `ACTIVE_RUN_STATUSES` скопирован 1:1 в 3 файла + 4-я приватная копия** в `useRunPolling` (`ACTIVE_STATUSES`) — новый терминальный статус тихо пропустят 4 файла.
- **[MEDIUM] `clampInfoPanelHeight` дублирован дословно** между `RunDetailView` и `FlowDebugger` несмотря на существующий `infoPanelHeight.js` (экстракшн остановился на константах).
- **[MEDIUM] `parseMajorMinor`/version-хелперы триплицированы** (`flowVersionUtils.js` canonical + локальные копии в `SkillEditor`/`SubagentEditor` с другим regex).
- **[MEDIUM] `buildRepositoryBranchOverrides` дублирован 1:1** в `RunLaunch` и `Schedule`, никогда не вынесен.
- **[MEDIUM] `resolveDiscardUnavailableReason` + `DISCARD_DESTRUCTIVE_WARNING` в 3 местах** (canonical + 2 мёртвые копии) — три источника правды для user-facing gate-текста.
- **[LOW] `normalizeSearch`/`shortId`/`normalizeCodingAgent` дублированы** по страницам вместо существующих utils.
- **[LOW] `resolvePortalContainer` дублирует `resolveFullscreenOverlayContainer`** — обе возвращают `document.fullscreenElement || document.body`.
- **[LOW] `formatStatusLabel` экспортирован из UI-компонента (`StatusTag.jsx`) и импортируется 7 не-UI файлами** — тянут JSX/AntD-зависимость ради чистого форматтера.
- **[LOW] `encodeBase64` пере-реализован локально** (3 копии) несмотря на `components/code/base64.js`.
- **[LOW] `catalogIdScope.js` — две no-op identity-функции (7 строк)**, импортируются 3 живыми файлами и вызываются «как будто что-то делают». Не мёртвый (удаление требует правки call-сайтов), но артефакт незавершённой абстракции.

### 0.2.4 Состояние и поток данных

Нет глобального стора (Redux/Zustand/SWR/React-Query отсутствуют), ровно 2 Context (Auth, Theme); всё остальное — локальный `useState`; «текущий проект/run» — в URL.

- **[MEDIUM] Нет стора и нет кеша данных**: `/projects` независимо рефетчится на маунте минимум в 8 страницах в свой локальный state. N открытых страниц = N запросов `/projects`; мутация обновляет только текущую страницу.
- **[MEDIUM] Межвкладочная синхронизация отсутствует полностью**: ни одного слушателя `storage`/`BroadcastChannel`. Логаут/смена темы/смена пароля в одной вкладке не видны в других до ближайшего 401. Токен валидируется один раз на маунте, пере-валидации на focus/visibility нет.
- **[MEDIUM] «Текущий проект/run» — это URL, а не состояние; `AppShell` парсит путь вручную**: `location.pathname.split('/')[2]` повторяется ~10 раз + regex-тесты. Любой новый сегмент пути ломает индекс; дублирует логику react-router.
- **[MEDIUM] `RunDetailView` — главный экран прогона — не использует хук `useRunPolling`** и держит собственный polling (`setInterval` 2 c, `Promise.allSettled` по 4 эндпоинтам). Итого 3 параллельные реализации опроса одного агрегата.
- **[MEDIUM] Фоновый polling не останавливается на скрытой вкладке** (кроме `Overview.jsx`): 6+ полеров долбят API каждые 2–5 c даже свёрнутыми.
- **[LOW] Несогласованные интервалы и стратегии** опроса (адаптивный 2/10 c, фиксированные 2/4/5 c); наборы «активных» статусов разные в разных файлах.
- **[LOW] `localStorage`-ключи без общего префикса и без схемы** (`authToken`, `hg-theme-mode`, `lastRunId`, `runConsole.*`, `flowDebugger.*`); `lastRunId` глобален на всё приложение (перетирается между проектами).
- **[LOW] `useMemo` Auth value меняет идентичность на каждом рендере** из-за нестабильных `login`/`logout` (не в deps, не в `useCallback`); плюс холостой перезапуск `fetchMe` после login.
- **[LOW] Ошибки загрузки lazy-чанка не обрабатываются** (типичный кейс после деплоя) — общий ErrorBoundary без кнопки reload.

### 0.2.5 Стили и тема

Один монолитный `styles.css` + двухслойная неполностью консистентная тема.

- **[HIGH] Стили — один монолитный файл 201 КБ без feature-разбиения**: 10367 строк, ~1455 class-селекторов. Feature-классы namespaced по доменам (`.bench-*`, `.vp-*`, `.run-console-*` и т.д.), но физически вперемешку; section-маркеров <5% файла.
- **[HIGH] Тёмная тема НЕ чисто токен-управляемая — ~59 разрозненных dark-override'ов** за пределами `:root[data-theme="dark"]`-блока (градиенты/тени/status-row-тинты/анимации). Миграции «просто перенеси vars» недостаточно.
- **[HIGH] 341 `!important` + 122 уникальных `.ant-*` override** бьют AntD-specificity — при уходе в scoped CSS-модули потеряют силу; обязаны остаться в глобальном слое.
- **[MEDIUM] Тема двухслойная и дублирует палитру** между CSS custom properties (`:root` + dark, 137 токенов, 948 `var()`) и JS-объектом palette в `main.jsx` для AntD ConfigProvider. Brand-цвета набраны дважды — рассинхрон = визуальный drift.
- **[MEDIUM] Три параллельных словаря status-цветов** (`--success/--warning/--danger/--info` × `--status-ok/-warn/-err/-info` × `--status-success/-failed/-running/-waiting`); 21 `--status-*` токен — один цвет в трёх именах.
- **[MEDIUM] Третий канал стилизации — 473 inline `style={{}}` в 58 файлах**: не мигрируют с CSS-файлом, не подчиняются теме, встречаются хардкод-цвета.
- **[MEDIUM] Monaco-тема асимметрична и завязана на `isDark` в 35 файлах**: только тёмная `hg-vs-dark` (`editor.background` захардкожен, не из токена); тему надо вручную прокидывать в каждый редактор → сильная связность.
- **[LOW] `z-index` — ad-hoc магические числа** без `--z-*` токенов и шкалы (15 значений).
- **[LOW] Тема переключается `data-theme`, но CSS не использует `prefers-color-scheme`** (сознательный выбор, но системная смена темы после загрузки не отслеживается).

### 0.2.6 Шелл и инфраструктура

HashRouter + 28 ленивых страниц в единственном корневом ErrorBoundary; role-гарды через чистые функции `roleModel.js`.

- **[HIGH] `ErrorBoundary` один на всё приложение, восстановление — только полный reload**: boundary стоит выше `AppShell`, поэтому краш любой из 28 страниц роняет Sider+Header+навигацию целиком. Нет nested boundary на уровне маршрута, нет `resetKeys`, нет remount по `location.key`. Самый левереджный пункт.
- **[HIGH] `ActionCenter.jsx` (256 строк) — полностью мёртвый код**, логика gate-конвейера дублирована заживую в `pages/GateApproval.jsx` + `components/run/gate/useGate.js` + `HumanGatePanel`. Риск: разработчик правит не тот файл.
- **[MEDIUM] `AppShell.jsx` (663 строки) — god-компонент на 6 ответственностей**: layout-chrome + модель навигации (`routeMeta` 28 записей) + ~90-строчные хлебные крошки (6 веток) + Version Modal + 42-сек анимация лого + 3 независимых эффекта загрузки имени проекта (каждый дёргает `GET /projects`).
- **[MEDIUM] Portal slot-контракт stringly-typed и продублирован в 3 местах**: `HeaderActionsPortal` и `HeaderBreadcrumbChipsPortal` — два идентичных компонента (различаются одной константой ID); ID захардкожены в `AppShell.jsx` и `styles.css`. 39 страниц зависят от двух magic-string ID — переименование якоря тихо ломает 39 потребителей без ошибки компиляции.
- **[MEDIUM] 8 почти идентичных role-гард-обёрток** в `App.jsx` (`RequireAuth`/`RequireRole`/`RequireAnyRole`/`RequireProductLaunch`/`RequireRunConsole`/`RequireRunList`/`RequireBenchmark`/`RequireProjectSettings`); вся дискриминационная логика уже в чистых функциях `roleModel.js` — гард-компоненты дублируют один шаблон.
- **[LOW] Role-list drift**: `CATALOG_EDITOR_ROLES` дублирован инлайнами для `flows/create`/`skills/create`/`subagents/create` вместо ссылки на константу — мина рассинхрона.
- **[LOW] Три эффекта загрузки метки проекта независимо дёргают `GET /projects`** (benchmark-lab/autonomy/settings) — 3 запроса на один эндпоинт при навигации.
- **[LOW] `useFullscreen` возвращает tuple, тогда как `useAuth`/`useThemeMode` — объекты** (API-несогласованность в одном инфра-слое).
- **[LOW] Fallback `ErrorBoundary` смешивает русский с англоязычным UI** остального шелла.
- **[LOW] Тема централизована в `main.jsx`, но инлайн внутри `ThemedApp`** (~60 строк) — кандидат на отдельный theme-модуль.

### 0.2.7 Тесты и контракты

Двухуровневая стратегия: 64 `.test.jsx` (Vitest+jsdom+RTL) + 21 `.test.mjs` (`node:test`, чистая логика). Единый межуровневый контракт — `testids.ts`.

- **[MEDIUM] `testids.ts` — единый e2e-контракт, импортируемый e2e_v2 по жёсткому относительному пути** `'../../frontend/src/testids'` (7 page-объектов + 17 specs). Перенос `testids.ts` на другой путь сломает ВСЕ page-объекты и specs e2e_v2 — жёсткая связность.
- **[MEDIUM] Слабое покрытие страниц: 15 из 33 модулей (~45%)**, RBAC-критичные gate-страницы (`GateApproval`/`GateInput`/`HumanGate`) и основные (`Overview`/`Login`/`Benchmark`/`BenchmarkLab`/`FlowDebugger`/`DeltaSummary`/`PromptPackage`/`PublicationQueue`/`Skills`/`Subagents`/`Audit*`) — без юнит-тестов. Часть компенсирована e2e_v2 (`Artifacts`/`GatesInbox`/`Subagents`/`Users`/`Projects`), но ~12 страниц не покрыты ни юнит-, ни e2e-тестами. Хуки покрыты лишь 2 из 5.
- **[LOW] `App.productOwnerCatalogAccess.test.jsx` — тяжёлый vi.mock-остров** (24 мока) для проверки роутинг-гард: хрупок (каждое добавление страницы требует обновления mock-блока), реальная маршрутизация вырезана. RBAC-матрица размазана по отдельным файлам.
- **[LOW] `test-setup.js` (заглушки jsdom: matchMedia/ResizeObserver/canvas/localStorage) критичен для переноса** — без него рухнут все `.test.jsx` с AntD Select/Drawer/Modal и Monaco. Стили покрыты минимально (2 regex-проверки в `styles.runLaunch.test.mjs`).

> **Активы, не проблема (подробно)** — см. §0.3.

---

## 0.3 Сохраняемые активы (что НЕ проблема)

Эти части работают правильно и являются фундаментом, на который опирается предложение — их не ломаем, а переносим и расширяем:

- **Чистая логика в `utils/` с тестами** (`flowValidator`, `flowSerializer`, `humanInputArtifacts`, `flowVersionUtils`, `errorMessages`, `repositoryLaunch`) — правильный паттерн «правила вне интерфейса, проверяемые отдельно».
- **Живой граф `LiveGraph.jsx`** — переиспользуется в 4 местах без изменений; удачная абстракция.
- **Общий верстак кода** (`CodeChangesWorkbench` + `runCodeDataSource`/`gateCodeDataSource` + `useCodeWorkbench`) — ядро просмотра/правки кода с подключаемыми источниками; удачная абстракция (дублирование normalize-хелперов — лечится, см. §0.2.3).
- **Контракт автотестов интерфейса**: `testids.ts` + дрифт-гард `testids.drift.test.jsx` (сканирует весь `src/`, не зависит от структуры каталогов — переживёт любой рефакторинг, пока литералы `data-testid` остаются в JSX) + `test-setup.js`. Это **стабильный актив**, который переживает перестройку.
- **`roleModel.js`** — чистые функции проверок прав (16 экспортов), уже вынесены из компонентов.
- **Слой error/notification** (`message.errorFrom` + `toRussianError`) + `StatusTag` (22 потребителя) — здоровое переиспользование.

---

## 0.4 Как этот раздел связан с остальными

| Раздел | Берёт отсюда |
|---|---|
| [`01-current-state.md`](./01-current-state.md) | Инвентаризация фактов (домены, фичи, метрики) — «что есть», без оценок |
| [`02-problems.md`](./02-problems.md) | Краткая выжимка проблем (10 шт.) — «что плохо», по одной на абзац |
| [`03-coding-agent-risks.md`](./03-coding-agent-risks.md) | Какие из этих проблем становятся опасными при доработках кодинг-агентом |
| [`04-requirements.md`](./04-requirements.md) | Каждое требование R1–R10 выведено из конкретной проблемы отсюда |
| [`05-decision.md`](./05-decision.md) | Предлагаемая архитектура: что принимаем/отвергаем, с привязкой к факту |
| [`06-working-format.md`](./06-working-format.md) | Формат работы, удерживающий новую структуру от сползания обратно |

**Принцип**: ни один архитектурный вывод в этом предложении не принимается без факта из этого раздела. Если факт устарел — обновляется сначала здесь, затем производные разделы.
