/**
 * Витрина домена catalog. Внешний код (routes.tsx) импортирует страницы отсюда.
 *
 * Экспортирует:
 *   - listings: FlowsPage, SkillsPage, SubagentsPage (тонкие обёртки вокруг CatalogListPage);
 *   - editor: SkillEditorPage, SubagentEditorPage;
 *   - requests: RequestsPage.
 *
 * Lib-функции (catalogIdScope/catalogPublishGuard/versionMath/frontmatter) также проброшены для
 * смежных доменов, но они уже опубликованы через lib/index.ts; здесь их дублировать не нужно.
 */

export { FlowsPage, SkillsPage, SubagentsPage, CatalogListPage, type CatalogListPageProps } from './listings';
export { SkillEditorPage, SubagentEditorPage } from './editor';
export { RequestsPage } from './requests';
