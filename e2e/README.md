# E2E (Playwright)

Браузерные end-to-end тесты против полного стека (Vite preview → backend H2).

## Локальный запуск

В трёх терминалах:

```bash
# 1. Backend (H2, дефолтный профиль)
cd backend && ./gradlew bootRun

# 2. Frontend (прод-сборка + preview)
cd frontend && npm run build && npm run preview   # http://localhost:4173

# 3. E2E
cd e2e && npx playwright test
```

Дождаться готовности стенда можно так:
```bash
e2e/scripts/wait-for.sh http://localhost:8080/api/flows
e2e/scripts/wait-for.sh http://localhost:4173
```

Отчёт: `cd e2e && npx playwright show-report`.

## Единый скрипт (изолированный стенд на кастомных портах)

`scripts/run-local.sh` поднимает собственный стенд (backend H2 + vite preview),
ждёт готовности, гоняет Playwright и гасит стенд. Порты выводятся из `--instance`,
поэтому несколько прогонов запускаются параллельно без конфликтов по портам и по
файлам состояния (каждый пишет в `e2e/.run/inst-<N>/`).

```bash
# один изолированный прогон (backend :18080, frontend :14173)
e2e/scripts/run-local.sh

# два стенда параллельно (be :18080/:18081, fe :14173/:14174)
e2e/scripts/run-local.sh -i 0 &
e2e/scripts/run-local.sh -i 1 &
wait

# переиспользовать готовый frontend/dist и прогнать только часть тестов
e2e/scripts/run-local.sh --skip-build -- tests/rbac

# явные порты + оставить стенд поднятым для отладки
e2e/scripts/run-local.sh -b 9090 -f 5000 --keep-up
```

Полный список опций: `e2e/scripts/run-local.sh --help`.

Отчёт конкретного прогона: `npx playwright show-report e2e/.run/inst-<N>/report`.

Переопределяемые переменные окружения (использует и скрипт, и конфиги):
`E2E_BASE_URL`, `E2E_STORAGE_STATE`, `E2E_AUTH_DIR` (Playwright),
`VITE_API_TARGET`, `VITE_PREVIEW_PORT` (vite preview).
