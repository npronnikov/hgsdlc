# Verification

Дата: 2026-09-21. Node.js 24.19.0, Playwright 1.61.1, Java 21.0.12.
Проверки выполнены в текущем checkout с backend на единственном профиле `e2e`,
H2 и готовым `frontend/dist`. Код UI и backend не менялся.

## Статические проверки

- `npm run typecheck --prefix e2e` — успешно, включая финальную версию тестов.
- `cd frontend && npm run typecheck` — успешно.
- `bash -n e2e/scripts/run-local.sh` — успешно.
- `openspec validate stabilize-assistant-gate-e2e --strict` — успешно.
- `git diff --check` — успешно.
- Загрузка конфигураций Playwright и Vite с assertions подтвердила `127.0.0.1`
  по умолчанию, привязку dev/preview к IPv4, сохранение `E2E_BASE_URL`,
  `VITE_API_TARGET` и `VITE_PREVIEW_PORT`.
- Оставшиеся `localhost` в E2E относятся к паре SCM provider host /
  `file://localhost` для локальных git-фикстур и документации этой пары.

## Контролируемые проверки и ревью

На стенде instance 199 команда:

```bash
JAVA_HOME=/home/ivano/.jdks/temurin-21.0.12 \
  bash e2e/scripts/run-local.sh --instance 199 --skip-build -- \
  tests/assistant/assistant-gate-wait.spec.ts tests/assistant/assistant-chat.spec.ts --retries=0
```

Дала **20 passed, 1 failed**: все контролируемые проверки прошли, реальный
сценарий исчерпал 30 секунд при подготовке/ожидании гейта до вызова нового
`askGate`. Это ещё был запуск через `localhost`, до изменения адресов.

Первый запуск контролируемых проверок выявил ошибку фикстуры: задерживался
посторонний запрос. После уточнения условия все 20 проверок прошли.
Ревью дополнительно потребовало отправлять посторонние запросы до целевого и
возвращать им HTTP 500, чтобы неправильная корреляция не могла пройти случайно.
Финальный усиленный сценарий отдельно выполнен на стенде полного прогона:
`playwright test tests/assistant/assistant-gate-wait.spec.ts --grep 'delayed request' --retries=0` —
**1 passed (3.7s)**. Отчёт: `e2e/.run/assistant-correlation-review/report`.
Второе ревью не обнаружило проблем в замене адресов.

## Диагностика localhost

Одинаковые авторизованные GET `/api/settings/runtime` через Playwright:

- `http://localhost:14373`: HTTP 200 за 3012 и 10376 мс.
- `http://127.0.0.1:14373`: HTTP 200 за 18 и 16 мс.
- `--dns-result-order=ipv4first` не устранил задержки hostname.

Попытка 10 повторов через `localhost` остановлена после обнаружения этой
проблемы: итог **4 failed, 1 interrupted, 5 did not run**. Сбои включали общий
тайм-аут подготовки и диагностированный тайм-аут `history-request`, когда
сам ответ ассистента уже был получен. Точная причина задержки hostname в этой
локальной среде не установлена; она не объявляется доказанной причиной
исторического CI-падения.

## Десять повторов реального сценария

Временный runner `/tmp/hgsdlc-assistant-verify.sh` поднял отдельный backend
на `127.0.0.1:18281`, Vite preview на `127.0.0.1:14374` с тем же IPv4 proxy,
отдельными storage state и отчётами. Команда:

```bash
bash /tmp/hgsdlc-assistant-verify.sh 18281 14374 assistant-repeat-ipv4 \
  tests/assistant/assistant-chat.spec.ts --repeat-each=10 --retries=0
```

**10 passed (39.6s)**, exit 0. Длительности повторов: 3.9, 3.1, 3.1, 2.9,
3.1, 3.0, 3.3, 3.0, 3.3, 3.0 секунды. Общий лимит теста оставлен 30 секунд.
API gate-ask не перехватывался; проверены UI, HTTP-ответ и текущая пара в истории.
Отчёт: `e2e/.run/assistant-repeat-ipv4/report`.

После замены адресов этот запуск воспроизводится штатным скриптом:

```bash
JAVA_HOME=/home/ivano/.jdks/temurin-21.0.12 \
  bash e2e/scripts/run-local.sh --instance 201 --skip-build -- \
  tests/assistant/assistant-chat.spec.ts --repeat-each=10 --retries=0
```

## Полный E2E-набор

После замены адресов выполнен штатный скрипт с новым стендом:

```bash
JAVA_HOME=/home/ivano/.jdks/temurin-21.0.12 \
  bash e2e/scripts/run-local.sh --instance 202 --skip-build -- --retries=0
```

**41 passed (1.5m)**, exit 0: 21 сквозной сценарий и 20 контролируемых проверок.
Backend: `127.0.0.1:18282`; frontend: `127.0.0.1:14375`.
Отчёт: `e2e/.run/inst-202/report`; консольный лог:
`/tmp/hgsdlc-assistant-full.log`.

Все созданные стенды остановлены. Проверка TCP-портов 18278–18282 и
14371–14375 после завершения не обнаружила слушающих процессов.
Тесты не запускались повторно в удалённом CI; приведены результаты локальных
прогонов. Полная backend unit-suite не запускалась: backend не изменён.

## Повторная проверка по verification-before-completion

По отдельному запросу пользователя выполнены свежие проверки текущего дерева,
а не только просмотр предыдущих результатов:

```bash
npm run typecheck --prefix e2e
npm run typecheck --prefix frontend
bash -n e2e/scripts/run-local.sh
openspec validate stabilize-assistant-gate-e2e --strict
git diff --check
JAVA_HOME=/home/ivano/.jdks/temurin-21.0.12 \
  bash e2e/scripts/run-local.sh --instance 203 -- --retries=0
```

Все команды завершились успешно. На этот раз `--skip-build` не использовался:
frontend собран заново за **33.72 секунды**; Vite сообщил только предупреждение
о крупных чанках. Полный набор: **41 passed (1.4m)**, exit 0, штатные тайм-ауты,
без retries. Отчёт: `e2e/.run/inst-203/report`; лог:
`/tmp/hgsdlc-assistant-reverification.log`. Порты 18283 и 14376 после завершения
проверены и закрыты.

Дополнительно выполнен red/green-контроль на временной копии браузерной фикстуры
быстрого ответа без typing-индикатора. Основной код не менялся:

- С прежним методом `AssistantConsole.ask('question', 500)` — ожидаемый
  **1 failed**, exit 1, причина `Assistant did not start a turn (typing indicator never appeared)`.
- На той же фикстуре с текущим `AssistantConsole.askGate` — **1 passed (951ms)**,
  exit 0. Временные исходник и конфигурация удалены; результаты сохранены в
  `e2e/.run/verification-red-green/{red-results,green-results}`.

Сверка требований с реализацией и свежими проверками:

| Требование | Подтверждение |
|---|---|
| Текущий ход без обязательного typing | Быстрый/отложенный ответ, одинаковые последовательные ответы, отклонение посторонних запросов и старого bubble; сквозной assistant-chat прошёл |
| Диагностика по консольному логу | Проверки HTTP 500, ошибочного/пустого/некорректного 200, отсутствия запроса/ответа, network failure, UI-сбоя и ограниченного тела прошли |
| Сохранение текущей пары | Реальный вопрос и ответ проверены через историю; негативные проверки формы и отсутствующих сообщений прошли |
| Явный IPv4 и сохранение переопределений | Штатный запуск на нестандартных портах; повторная загрузка конфигураций с assertions для defaults и env overrides прошла |

Новых несоответствий в пределах change не обнаружено. Изменения приложения и
тестов при повторной проверке не потребовались. Свежего запуска удалённого CI нет.
