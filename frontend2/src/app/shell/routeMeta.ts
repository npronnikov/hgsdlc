/**
 * Перенос routeMeta-таблицы из frontend/src/components/AppShell.jsx:74-103.
 * Связка URL → {title, menuKey}. Используется AppShell для подсветки меню и заголовка.
 * 28 записей — 1:1.
 */

export interface RouteMetaEntry {
  title: string;
  menuKey: string;
}

export const routeMeta: Record<string, RouteMetaEntry> = {
  '/overview': { title: 'Overview', menuKey: '/overview' },
  '/projects': { title: 'Projects', menuKey: '/projects' },
  '/flows': { title: 'Flows', menuKey: '/flows' },
  '/flow-editor': { title: 'Flow Editor', menuKey: '/flows' },
  '/skills': { title: 'Skills', menuKey: '/skills' },
  '/skill-editor': { title: 'Skill Editor', menuKey: '/skills' },
  '/subagents': { title: 'Subagents', menuKey: '/subagents' },
  '/subagent-editor': { title: 'Subagent Editor', menuKey: '/subagents' },
  '/benchmark': { title: 'Benchmark', menuKey: '/benchmark' },
  '/requests': { title: 'Catalog Requests', menuKey: '/requests' },
  '/product-pipeline': { title: 'Idea to Dev', menuKey: '/product-pipeline' },
  '/run-launch': { title: 'Run Launch', menuKey: '/run-launch' },
  '/schedule': { title: 'Schedule Run', menuKey: '/schedule' },
  '/run-console': { title: 'Run Console', menuKey: '/run-console' },
  '/settings': { title: 'Settings', menuKey: '/settings' },
  '/gates-inbox': { title: 'Gates Inbox', menuKey: '/run-console' },
  '/human-gate': { title: 'Human Gate', menuKey: '/run-console' },
  '/gate-input': { title: 'Human Input Gate', menuKey: '/run-console' },
  '/gate-approval': { title: 'Human Approval Gate', menuKey: '/run-console' },
  '/audit-runtime': { title: 'Runtime Audit', menuKey: '/run-console' },
  '/audit-agent': { title: 'Agent Audit', menuKey: '/run-console' },
  '/audit-review': { title: 'Review Audit', menuKey: '/run-console' },
  '/prompt-package': { title: 'Prompt Package', menuKey: '/run-console' },
  '/artifacts': { title: 'Artifacts', menuKey: '/run-console' },
  '/autonomy': { title: 'Autonomy', menuKey: '/autonomy' },
  '/delta-summary': { title: 'Delta Summary', menuKey: '/run-console' },
  '/users': { title: 'Users', menuKey: '/users' },
  '/flow-debug': { title: 'Debug', menuKey: '/flows' },
};
