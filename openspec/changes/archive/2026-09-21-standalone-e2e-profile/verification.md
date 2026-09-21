# Проверка standalone-e2e-profile

Дата: 2026-09-21. Java 21.0.12, Node.js 24.19.0. Проверки выполнены в текущем checkout.

## Backend

Команда из `backend` (локальный кэш зависимостей, без загрузки из сети):

```bash
./gradlew test --offline --no-daemon \
  --tests '*E2eProfileIntegrationTest' \
  --tests '*LocalSeedProfileIntegrationTest' \
  --tests '*AuthInitializerConditionTest'
```

Результат: **7 тестов прошли**, 0 ошибок: новый профиль — 3, local — 1,
условия выбора auth initializer — 3. Итоговый запуск занял 32 секунды.

Контрольные проверки нового теста:

- До добавления datasource в профиль: 1 из 3 тестов упал, фактический URL
  `jdbc:h2:mem:unrelated_e2e` вместо `jdbc:h2:mem:hgsdlc_e2e`.
- При временном удалении auth из профиля: контекст не запустился,
  `InitialAdminBootstrapService` сообщил `Username is required`.
- После восстановления итогового YAML все 7 целевых тестов снова прошли.

Дважды запущен отдельный процесс `./gradlew bootRun --offline --no-daemon` с
`SPRING_PROFILES_ACTIVE=e2e`, `SERVER_PORT=18493`, без `INITIAL_ADMIN_*` и
`SPRING_DATASOURCE_*`. Переданы посторонние `DB_*` с URL PostgreSQL на недоступном
порту. Оба процесса использовали H2; вход `admin/admin` и авторизованный
`GET /api/flows` вернули HTTP 200. В первом процессе через API создана контрольная
команда; во втором её отсутствие подтвердило новую БД. Оба процесса остановлены.

## Frontend и Playwright

`cd frontend && npm run build`: успешно, 32 секунды. Vite предупредил о крупных
чанках; ошибок сборки нет.

Для каждого браузерного прогона использовались новый backend на профиле `e2e`,
отдельный storage state и Vite preview собранного frontend. Стенды запускались
через `e2e/scripts/run-local.sh --skip-build` с явными портами; профиль и
команды CI не изменялись.

Целевой прогон, instance 93, порты 18494/14194:

```bash
npx playwright test tests/ai-stub-agent.spec.ts tests/assistant/assistant-chat.spec.ts
```

Результат: **1 passed, 1 failed**, 53.1 секунды. AI-сценарий прошёл (19 секунд).
Ассистент исчерпал общий лимит Playwright 30 секунд при ожидании гейта;
backend успел успешно выполнить `ai-refine` через `e2e-stub-session` и открыть
`approval-review`. Этот прогон не считается успешным.

Диагностический повтор, instance 95, порты 18495/14195:

```bash
npx playwright test tests/ai-stub-agent.spec.ts tests/assistant/assistant-chat.spec.ts --timeout=90000
```

Результат: **2 passed**, 1.5 минуты; сценарии заняли 39.1 и 46.3 секунды.
Проверены AI-нода, gate-ask, непустой ответ и сохранение сообщений через реальный
API с существующими заглушками. Изменён только лимит командой запуска;
тестовые файлы, ожидания и конфигурация Playwright не менялись. Диагностический
стенд работал одновременно с полным прогоном, поэтому длительности не являются
оценкой скорости CI. Оба целевых стенда остановлены.

Полный прогон `npx playwright test`, instance 94, порты 18494/14194:
**3 passed, 18 failed**, 5.8 минуты, exit code 1, штатный лимит 30 секунд.

- 13 ошибок `ENOENT`: отсутствует
  `docs/aidlc/flows/gate-workbench-smoke-test/1.0/FLOW.yaml`.
- 5 тайм-аутов: `ai-stub-agent`, `assistant-chat`, `catalog-search`,
  `gate-rework`, `project-repositories-patch`. Остальные тайм-ауты
  не исправлялись в рамках изменения конфигурации; успешная диагностика двух
  stub-сценариев с увеличенным лимитом приведена выше.
- Для `gate-rework` дополнительно сохраняется известное ограничение фикстуры:
  она ожидает файлы от AI-инструкции, а существующий stub пишет только логи.
  В данном прогоне непосредственно зарегистрирован тайм-аут, а не ошибка
  отсутствующего `Alpha.txt`.

Полный набор **не проходит**. Исправление flow-фикстур и тайм-аутов не входит
в этот change. Его контракт запуска и работа существующих заглушек проверены.
Все созданные процессы backend и preview остановлены скриптами стендов.

Локальные HTML-отчёты: `e2e/.run/inst-93/report/index.html` (целевой),
`e2e/.run/inst-95/report/index.html` (диагностика),
`e2e/.run/inst-94/report/index.html` (полный). Эти файлы игнорируются Git.
