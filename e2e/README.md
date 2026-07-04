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
