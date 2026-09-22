# Verification

Проверено 2026-09-22. Реализованы все восемь задач change, включая дополнительное исправление задержки resize.

## Дополнительная проверка задержки resize

После сообщения пользователя задержка воспроизведена в режиме просмотра Flow: у disabled textarea оставался Ant Design `transition: all 0.3s`. Его обработчик mousedown не срабатывает на disabled-поле, поэтому класс mouse-active, отключающий анимацию height/width, не устанавливается. В браузере во время drag измерены заданная высота 567 px, видимая 376.890625 px и одна активная CSS-анимация height. В режиме редактирования тот же сценарий проходил до исправления.

Общее правило instruction теперь ограничивает transition свойствами border-color, background-color и box-shadow. Размеры не анимируются независимо от disabled-состояния. Тест drag измеряет видимую и заданную высоту до mouseup (допуск менее 2 px) и проверяет отсутствие активной анимации height. Добавлены четыре сценария увеличения/уменьшения в режиме просмотра с проверкой сохранения disabled и текста.

- До исправления: новый сценарий просмотра AI упал на активной анимации высоты; `e2e/.run/instruction-resizing/evidence/lag-red.log` содержит измерения.
- После исправления: полный `instruction-resizing.spec.ts` на dev-стенде 14181 — **15 passed**, exit 0; `e2e/.run/instruction-resizing/evidence/lag-green.log`.
- На production preview 14182 команда `npm test -- instruction-resizing.spec.ts --project=chromium --grep 'read-only flow' --reporter=line` — **4 passed**, exit 0; `e2e/.run/instruction-resizing/evidence/lag-production.log`.
- `cd e2e && npm run typecheck` — exit 0.
- `cd frontend && npm run build` — exit 0, существующее предупреждение о размере chunks; `e2e/.run/instruction-resizing/evidence/lag-build.log`.
- Для этого дополнения изменены CSS, браузерные проверки и документация; результаты полного Vitest ниже относятся к первоначальному исправлению.

## Результат

Ручной vertical resize работает для instruction у `ai`, `command`, `human_input`, `human_approval`, общей инструкции rework и диалогов доработки файла/выделения. Высотой управляет нативное поле; удалены конфликтующий `height: 100% !important` и autoSize у этих полей. Остальные textarea не затронуты.

Перед исправлением семь браузерных вариантов падали на проверке увеличения фактической высоты. После исправления итоговые 11 сценариев дважды прошли на production-сборке: **22 passed**. Проверены увеличение/уменьшение, длинный текст без изменения ширины, ввод без сброса высоты, сериализация и повторное открытие Flow, payload rework с файлом/областью/выделением, защищённый draft и прокрутка трёх контейнеров при viewport 1200×560.

Сохранён существующий перевод строки в конце YAML literal block: проверка повторного открытия Flow учитывает этот формат сериализации. Размеры UI не входят в сохраняемые данные.

## Команды

| Проверка | Результат |
|---|---|
| `cd frontend && npm run typecheck` | Успешно |
| `cd frontend && npm test` | 163 test files passed, 1 skipped; 1383 tests passed, 4 skipped |
| `cd frontend && npm run build` | Успешно; предупреждение Vite о крупных chunks |
| `cd e2e && npm run typecheck` | Успешно |
| `cd e2e && E2E_BASE_URL=http://127.0.0.1:14182 E2E_STORAGE_STATE=/tmp/instruction-resize-preview-auth.json npm test -- instruction-resizing.spec.ts --project=chromium --repeat-each=2 --reporter=line` | 22 passed, exit 0 |
| `openspec validate fix-instruction-field-resizing --strict` | Успешно |
| `git diff --check` | Успешно |

Стенд: backend с профилем `e2e` и изолированной H2 на 18088; production frontend preview на 14182 с прокси к этому backend. Node 24.19.0, Java 21.0.12. Авторизация проходит через существующий global setup. Тесты используют настоящие страницы, компоненты и стили, фиксируя ответы API только для своих Flow/run/gate: это проверка UI, сериализации и запросов, а не отдельный тест серверной персистентности. Monaco берётся из установленных frontend-зависимостей, внешний CSS шрифтов заменён пустым ответом для проверки системного fallback без зависимости от CDN.

На промежуточном прогоне один сценарий завершился по 30-секундному тайм-ауту mouse.move; повторная диагностика с трассировкой дважды прошла без изменения приложения. После устранения внешней зависимости шрифтов оба полных прогона прошли без retries. В тестах также учитывается завершение анимации открытия диалога перед измерением размеров.

Backend-код не менялся, PR не создавался. Перед созданием PR остаётся выполнить обязательный для PR полный backend-набор `cd backend && ./gradlew test`.

## Локальные доказательства

Сохранены в игнорируемом каталоге `e2e/.run/instruction-resizing/evidence/`:

- `red.log` — семь исходных падений проверки высоты.
- `playwright.log`, `frontend-tests.log`, `build.log` — итоговые результаты.
- `flow-before.png`, `flow-after.png` — исходное поле и увеличенное поле после исправления.
- `short-inspector.png`, `short-drawer.png`, `short-modal.png` — доступность действий после прокрутки на низком viewport.

Каждый браузерный тест также сохраняет и прикладывает соответствующий PNG в `e2e/test-results/`. Следующий прогон может перезаписать test-results; копии в evidence остаются.
