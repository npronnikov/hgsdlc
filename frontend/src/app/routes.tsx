import { lazy, type ComponentType } from 'react';
import { Navigate, Route, Routes, useMatch, useParams } from 'react-router-dom';
import {
  RequireAuth,
  RequirePermission,
  RequireProductLaunch,
  RequireRunConsole,
  RequireRunList,
  RequireBenchmark,
  LandingRedirect,
  isAuditor,
  useAuth,
} from '@shared/index';
import { AppShell } from '@app/shell';
import { AssistantOverlay } from '@domains/assistant';
import { FirstRunSetupEntry } from '@domains/platform/settings';

// После редеплоя устаревшая вкладка может ссылаться на уже удалённый чанк
// (assets/index-<hash>.js); lazy import() тогда падает с "Failed to fetch
// dynamically imported module", и рендер всего приложения уходит в корневой
// ErrorBoundary. Обёртка ловит отказ и один раз принудительно перезагружает
// страницу (тащит свежий index.html со свежими ссылками на чанки); HashRouter
// восстанавливает текущий роут после перезагрузки. sessionStorage-флаг страхует
// от петли, если чанк действительно недоступен.
const FORCE_REFRESH_KEY = 'hg-lazy-force-refreshed';

function lazyWithRetry<T extends ComponentType<unknown>>(
  factory: () => Promise<{ default: T }>,
) {
  return lazy<T>(async () => {
    const forceRefreshed =
      typeof window !== 'undefined' &&
      window.sessionStorage.getItem(FORCE_REFRESH_KEY) === '1';
    try {
      const module = await factory();
      if (typeof window !== 'undefined') {
        window.sessionStorage.removeItem(FORCE_REFRESH_KEY);
      }
      return module;
    } catch (error) {
      if (typeof window !== 'undefined' && !forceRefreshed) {
        window.sessionStorage.setItem(FORCE_REFRESH_KEY, '1');
        window.location.reload();
        // Перезагрузка в полёте — возвращаем пустышку, чтобы обещание не
        // реджектилось и React не уходил в ErrorBoundary до выгрузки страницы.
        return { default: (() => null) as unknown as T };
      }
      throw error;
    }
  });
}

// Code-splitting: каждая страница в свой чанк (Monaco/Mermaid/ReactFlow едут
// только в чанки тех страниц, которые их используют). Паритет с v1, где все
// 25 страниц были обёрнуты React.lazy (App.jsx:21-48). Lazy-обёртка над barrel
// re-export: Rollup при lazy создаёт отдельный чанк на каждый named import.
const LoginPage = lazyWithRetry(() => import('@domains/auth').then((m) => ({ default: m.LoginPage })));
const OidcCallbackPage = lazyWithRetry(() => import('@domains/auth').then((m) => ({ default: m.OidcCallbackPage })));
const OverviewPage = lazyWithRetry(() => import('@domains/overview').then((m) => ({ default: m.OverviewPage })));
const FlowsPage = lazyWithRetry(() => import('@domains/catalog').then((m) => ({ default: m.FlowsPage })));
const SkillsPage = lazyWithRetry(() => import('@domains/catalog').then((m) => ({ default: m.SkillsPage })));
const SubagentsPage = lazyWithRetry(() => import('@domains/catalog').then((m) => ({ default: m.SubagentsPage })));
const SkillEditorPage = lazyWithRetry(() => import('@domains/catalog').then((m) => ({ default: m.SkillEditorPage })));
const SubagentEditorPage = lazyWithRetry(() => import('@domains/catalog').then((m) => ({ default: m.SubagentEditorPage })));
const RequestsPage = lazyWithRetry(() => import('@domains/catalog').then((m) => ({ default: m.RequestsPage })));
const FlowEditorPage = lazyWithRetry(() => import('@domains/runtime').then((m) => ({ default: m.FlowEditorPage })));
const FlowDebuggerPage = lazyWithRetry(() => import('@domains/runtime').then((m) => ({ default: m.FlowDebuggerPage })));
const RunConsolePage = lazyWithRetry(() => import('@domains/runtime').then((m) => ({ default: m.RunConsolePage })));
const RunLaunchPage = lazyWithRetry(() => import('@domains/runtime').then((m) => ({ default: m.RunLaunchPage })));
const SchedulePage = lazyWithRetry(() => import('@domains/runtime').then((m) => ({ default: m.SchedulePage })));
const GatesInboxPage = lazyWithRetry(() => import('@domains/runtime').then((m) => ({ default: m.GatesInboxPage })));
const AuditRuntimePage = lazyWithRetry(() => import('@domains/runtime').then((m) => ({ default: m.AuditRuntimePage })));
const AuditAgentPage = lazyWithRetry(() => import('@domains/runtime').then((m) => ({ default: m.AuditAgentPage })));
const AuditReviewPage = lazyWithRetry(() => import('@domains/runtime').then((m) => ({ default: m.AuditReviewPage })));
const ArtifactsPage = lazyWithRetry(() => import('@domains/runtime').then((m) => ({ default: m.ArtifactsPage })));
const DeltaSummaryPage = lazyWithRetry(() => import('@domains/runtime').then((m) => ({ default: m.DeltaSummaryPage })));
const PromptPackagePage = lazyWithRetry(() => import('@domains/runtime').then((m) => ({ default: m.PromptPackagePage })));
const HumanGatePage = lazyWithRetry(() => import('@domains/runtime').then((m) => ({ default: m.HumanGatePage })));
const ProjectsPage = lazyWithRetry(() => import('@domains/project').then((m) => ({ default: m.ProjectsPage })));
const ProjectSettingsPage = lazyWithRetry(() => import('@domains/project').then((m) => ({ default: m.ProjectSettingsPage })));
const UsersPage = lazyWithRetry(() => import('@domains/project').then((m) => ({ default: m.UsersPage })));
const ProductPipelinePage = lazyWithRetry(() => import('@domains/project').then((m) => ({ default: m.ProductPipelinePage })));
const AnalyticsPage = lazyWithRetry(() => import('@domains/analytics').then((m) => ({ default: m.AnalyticsPage })));
const FirstRunSetupPage = lazyWithRetry(() => import('@domains/platform').then((m) => ({ default: m.FirstRunSetupPage })));
const SettingsPage = lazyWithRetry(() => import('@domains/platform').then((m) => ({ default: m.SettingsPage })));
// Журнал действий — только администратору и аудитору
const UserActivityPage = lazyWithRetry(() => import('@domains/activity').then((m) => ({ default: m.UserActivityPage })));
const BenchmarkRegistryPage = lazyWithRetry(() => import('@domains/benchmark').then((m) => ({ default: m.RegistryPage })));
const BenchmarkWizardPage = lazyWithRetry(() => import('@domains/benchmark').then((m) => ({ default: m.WizardPage })));
const BenchmarkDefinitionPage = lazyWithRetry(() => import('@domains/benchmark').then((m) => ({ default: m.BenchmarkDefinitionPage })));
const BenchmarkRunPage = lazyWithRetry(() => import('@domains/benchmark').then((m) => ({ default: m.BenchmarkRunPage })));
const BenchmarkCasePage = lazyWithRetry(() => import('@domains/benchmark').then((m) => ({ default: m.BenchmarkCasePage })));

/**
 * Декларативные редиректы из App.jsx. Контракт сохранён дословно.
 */
function LegacyProjectRulesRedirect(): JSX.Element {
  const { projectId } = useParams<{ projectId: string }>();
  return <Navigate to={`/projects/${projectId}/settings`} replace />;
}

// API ассистента закрыт для аудитора на сервере (AuditorScopeFilter): не монтируется
// ни кнопка, ни фоновая подписка на события, иначе она переподключается по 403 бесконечно.
function ShellAssistant({ hidden }: { hidden: boolean }): JSX.Element | null {
  const { user } = useAuth();
  if (isAuditor(user)) return null;
  return <AssistantOverlay hidden={hidden} />;
}

export function AppRoutes(): JSX.Element {
  const clarificationRoute = useMatch('/gate-clarification');
  return (
    <Routes>
      <Route path="/login" element={<LoginPage />} />
      {/* Возврат с Keycloak после authorization-code flow (PKCE). */}
      <Route path="/login/callback" element={<OidcCallbackPage />} />
      <Route
        path="/"
        element={
          <RequireAuth>
            <AppShell />
            <ShellAssistant hidden={Boolean(clarificationRoute)} />
          </RequireAuth>
        }
      >
          <Route index element={<LandingRedirect />} />
          <Route path="overview" element={<FirstRunSetupEntry><OverviewPage /></FirstRunSetupEntry>} />
          <Route path="first-run-setup" element={<FirstRunSetupPage />} />
          <Route path="user-activity" element={<RequirePermission permission="user_activity_view"><UserActivityPage /></RequirePermission>} />
        <Route path="analytics" element={<AnalyticsPage />} />
        <Route path="projects" element={<ProjectsPage />} />
        <Route path="projects/:projectId/rules" element={<LegacyProjectRulesRedirect />} />
        <Route path="projects/:projectId/settings" element={<ProjectSettingsPage />} />
        <Route
          path="flows"
          element={
            <RequirePermission permission="catalog_view">
              <FlowsPage />
            </RequirePermission>
          }
        />
        <Route
          path="flows/create"
          element={
            <RequirePermission permission="catalog_edit">
              <FlowEditorPage />
            </RequirePermission>
          }
        />
        <Route
          path="flows/:flowId"
          element={
            <RequirePermission permission="catalog_view">
              <FlowEditorPage />
            </RequirePermission>
          }
        />
        <Route
          path="flow-editor"
          element={
            <RequirePermission permission="catalog_edit">
              <FlowEditorPage />
            </RequirePermission>
          }
        />
        <Route path="rules/*" element={<Navigate to="/overview" replace />} />
        <Route path="rule-editor" element={<Navigate to="/overview" replace />} />
        <Route
          path="skills"
          element={
            <RequirePermission permission="catalog_view">
              <SkillsPage />
            </RequirePermission>
          }
        />
        <Route
          path="skills/create"
          element={
            <RequirePermission permission="catalog_edit">
              <SkillEditorPage />
            </RequirePermission>
          }
        />
        <Route
          path="skills/:skillId"
          element={
            <RequirePermission permission="catalog_view">
              <SkillEditorPage />
            </RequirePermission>
          }
        />
        <Route
          path="skill-editor"
          element={
            <RequirePermission permission="catalog_edit">
              <SkillEditorPage />
            </RequirePermission>
          }
        />
        <Route
          path="subagents"
          element={
            <RequirePermission permission="catalog_view">
              <SubagentsPage />
            </RequirePermission>
          }
        />
        <Route
          path="subagents/create"
          element={
            <RequirePermission permission="catalog_edit">
              <SubagentEditorPage />
            </RequirePermission>
          }
        />
        <Route
          path="subagents/:subagentId"
          element={
            <RequirePermission permission="catalog_view">
              <SubagentEditorPage />
            </RequirePermission>
          }
        />
        <Route
          path="subagent-editor"
          element={
            <RequirePermission permission="catalog_edit">
              <SubagentEditorPage />
            </RequirePermission>
          }
        />
        <Route
          path="requests"
          element={
            <RequirePermission permission="publication_view">
              <RequestsPage />
            </RequirePermission>
          }
        />
        <Route
          path="run-launch"
          element={
            <RequireRunConsole>
              <RunLaunchPage />
            </RequireRunConsole>
          }
        />
        <Route
          path="run-console"
          element={
            <RequireRunList>
              <RunConsolePage />
            </RequireRunList>
          }
        />
        <Route
          path="schedule"
          element={
            <RequireRunConsole>
              <SchedulePage />
            </RequireRunConsole>
          }
        />
        <Route path="settings" element={<SettingsPage />} />
        <Route path="gates-inbox" element={<GatesInboxPage />} />
        <Route path="gate-input" element={<HumanGatePage />} />
        <Route path="gate-approval" element={<HumanGatePage />} />
        <Route path="gate-clarification" element={<HumanGatePage />} />
        <Route path="human-gate" element={<HumanGatePage />} />
        <Route path="audit-runtime" element={<AuditRuntimePage />} />
        <Route path="audit-agent" element={<AuditAgentPage />} />
        <Route path="audit-review" element={<AuditReviewPage />} />
        <Route path="prompt-package" element={<PromptPackagePage />} />
        <Route path="artifacts" element={<ArtifactsPage />} />
        <Route path="delta-summary" element={<DeltaSummaryPage />} />
        <Route
          path="product-pipeline"
          element={
            <RequireProductLaunch>
              <ProductPipelinePage />
            </RequireProductLaunch>
          }
        />
        <Route
          path="flow-debug"
          element={
            <RequirePermission permission="flow_debug">
              <FlowDebuggerPage />
            </RequirePermission>
          }
        />
        <Route
          path="users"
          element={
            <RequirePermission permission="users_manage">
              <UsersPage />
            </RequirePermission>
          }
        />
        <Route
          path="benchmark"
          element={
            <RequireBenchmark>
              <BenchmarkRegistryPage />
            </RequireBenchmark>
          }
        />
        <Route
          path="benchmark/new"
          element={
            <RequireBenchmark>
              <BenchmarkWizardPage />
            </RequireBenchmark>
          }
        />
        <Route
          path="benchmark/:benchmarkId"
          element={
            <RequireBenchmark>
              <BenchmarkDefinitionPage />
            </RequireBenchmark>
          }
        />
        <Route
          path="benchmark/runs/:runId"
          element={
            <RequireBenchmark>
              <BenchmarkRunPage />
            </RequireBenchmark>
          }
        />
        <Route
          path="benchmark/runs/:runId/cases/:caseId"
          element={
            <RequireBenchmark>
              <BenchmarkCasePage />
            </RequireBenchmark>
          }
        />
        <Route path="publication-queue" element={<Navigate to="/requests" replace />} />
      </Route>
      <Route path="*" element={<LandingRedirect />} />
    </Routes>
  );
}
