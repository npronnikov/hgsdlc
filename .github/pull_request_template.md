<!-- Write the request in English or Russian. Keep it focused on one logical change. -->
<!-- Пишите на русском или английском. Один запрос должен содержать одно логическое изменение. -->

## Summary / Что сделано

<!-- What changed and why? / Что изменено и зачем? -->

-

## Related task / Связанная задача

<!-- Required for new features, large changes, and controversial decisions. -->
<!-- Обязательно для новых функций, крупных изменений и спорных решений. -->

-

## Validation / Проверка

<!-- Check only the items that apply. / Отметьте только применимые пункты. -->

- [ ] Backend tests/build: `cd backend && ./gradlew test && ./gradlew build`
- [ ] Frontend checks: `cd frontend && npm run typecheck && npm run lint && npm test && npm run build`
- [ ] E2E tests for a critical user journey: `cd e2e && ./scripts/run-local.sh`
- [ ] Documentation and examples are updated, or no update is needed
- [ ] Database migrations use a free number, are registered in `db.changelog-master.yaml`, and include compatibility/rollback notes — or there are no migrations
- [ ] No credentials, personal data, generated artifacts, or unrelated changes are included

## AI assistance / Использование AI

<!-- Write "Not used" or list the tools/models and how you reviewed the output. -->
<!-- Напишите «Не использовался» или перечислите инструменты/модели и способ проверки результата. -->

-

## Reviewer notes / Информация для ревьюера

<!-- Risks, breaking changes, migration impact, areas needing special attention. -->
<!-- Риски, breaking changes, влияние миграций и места, требующие особого внимания. -->

-

## Maintainer review / Ревью сопровождающего

<!-- Completed by maintainers. / Заполняется сопровождающими. -->

- [ ] Coding-agent review completed; no unresolved blocking or high-severity findings
- [ ] Human review completed
- [ ] Required repository checks passed, when available
