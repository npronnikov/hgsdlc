/**
 * Перенос routeMeta-таблицы из frontend/src/components/AppShell.jsx:74-103.
 * Связка URL → {title-ключ i18n (route.*), menuKey}. Используется AppShell для
 * подсветки меню и заголовка. 27 записей — 1:1.
 */

export interface RouteMetaEntry {
  title: string;
  menuKey: string;
}

export const routeMeta: Record<string, RouteMetaEntry> = {
  '/analytics': { title: 'route.analytics', menuKey: '/analytics' },
  '/overview': { title: 'route.overview', menuKey: '/overview' },
  '/first-run-setup': { title: 'firstRun.title', menuKey: '/settings' },
  '/projects': { title: 'route.projects', menuKey: '/projects' },
  '/flows': { title: 'route.flows', menuKey: '/flows' },
  '/flow-editor': { title: 'route.flowEditor', menuKey: '/flows' },
  '/skills': { title: 'route.skills', menuKey: '/skills' },
  '/skill-editor': { title: 'route.skillEditor', menuKey: '/skills' },
  '/subagents': { title: 'route.subagents', menuKey: '/subagents' },
  '/subagent-editor': { title: 'route.subagentEditor', menuKey: '/subagents' },
  '/requests': { title: 'route.requests', menuKey: '/requests' },
  '/product-pipeline': { title: 'route.productPipeline', menuKey: '/product-pipeline' },
  '/run-launch': { title: 'route.runLaunch', menuKey: '/run-launch' },
  '/schedule': { title: 'route.schedule', menuKey: '/schedule' },
  '/run-console': { title: 'route.runConsoleBreadcrumb', menuKey: '/run-console' },
  '/settings': { title: 'route.settings', menuKey: '/settings' },
  '/user-activity': { title: 'route.userActivity', menuKey: '/user-activity' },
  '/gates-inbox': { title: 'route.gatesInbox', menuKey: '/run-console' },
  '/human-gate': { title: 'route.humanGate', menuKey: '/run-console' },
  '/gate-input': { title: 'route.gateInput', menuKey: '/run-console' },
  '/gate-approval': { title: 'route.gateApproval', menuKey: '/run-console' },
  '/gate-clarification': { title: 'clarification.title', menuKey: '/run-console' },
  '/audit-runtime': { title: 'route.auditRuntime', menuKey: '/run-console' },
  '/audit-agent': { title: 'route.auditAgent', menuKey: '/run-console' },
  '/audit-review': { title: 'route.auditReview', menuKey: '/run-console' },
  '/prompt-package': { title: 'route.promptPackage', menuKey: '/run-console' },
  '/artifacts': { title: 'route.artifacts', menuKey: '/run-console' },
  '/delta-summary': { title: 'route.deltaSummary', menuKey: '/run-console' },
  '/users': { title: 'route.users', menuKey: '/users' },
  '/benchmark': { title: 'route.benchmark', menuKey: '/benchmark' },
  '/flow-debug': { title: 'route.flowDebug', menuKey: '/flows' },
};
