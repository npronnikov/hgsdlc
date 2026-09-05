import { lazy, type ComponentType } from 'react';
import { Navigate, Route, Routes, useParams, useLocation } from 'react-router-dom';
import {
  RequireAuth,
  RequireRole,
  RequireAnyRole,
  RequireProductLaunch,
  RequireRunConsole,
  RequireRunList,
  RequireBenchmark,
  RequireProjectSettings,
} from '@shared/index';
import { AppShell } from '@app/shell';
import { AssistantOverlay } from '@domains/assistant';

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
const BenchmarkPage = lazyWithRetry(() => import('@domains/benchmark').then((m) => ({ default: m.BenchmarkPage })));
const BenchmarkLabPage = lazyWithRetry(() => import('@domains/benchmark').then((m) => ({ default: m.BenchmarkLabPage })));
const ProjectsPage = lazyWithRetry(() => import('@domains/project').then((m) => ({ default: m.ProjectsPage })));
const ProjectSettingsPage = lazyWithRetry(() => import('@domains/project').then((m) => ({ default: m.ProjectSettingsPage })));
const UsersPage = lazyWithRetry(() => import('@domains/project').then((m) => ({ default: m.UsersPage })));
const ProductPipelinePage = lazyWithRetry(() => import('@domains/project').then((m) => ({ default: m.ProductPipelinePage })));
const AutonomyPage = lazyWithRetry(() => import('@domains/project').then((m) => ({ default: m.AutonomyPage })));
const SettingsPage = lazyWithRetry(() => import('@domains/platform').then((m) => ({ default: m.SettingsPage })));

// Держать в соответствии с canEditCatalog/canViewCatalog из @shared/rbac/roleModel —
// оттуда же гейтятся пункты меню в AppShell. Расхождение этих двух списков и приводило
// к «пункт видно, а карточка выкидывает».
const CATALOG_EDITOR_ROLES = ['ADMIN', 'FLOW_CONFIGURATOR'] as const;
const CATALOG_VIEWER_ROLES = [...CATALOG_EDITOR_ROLES, 'PRODUCT_OWNER', 'TEAM_MEMBER'] as const;

/**
 * Декларативные редиректы из App.jsx. Контракт сохранён дословно.
 */
function LegacyBenchmarkLabRedirect(): JSX.Element {
  const { caseId } = useParams<{ caseId: string }>();
  const location = useLocation();
  return <Navigate to={`/benchmark/${caseId}${location.search || ''}`} replace />;
}

function LegacyProjectRulesRedirect(): JSX.Element {
  const { projectId } = useParams<{ projectId: string }>();
  return <Navigate to={`/projects/${projectId}/settings`} replace />;
}

export function AppRoutes(): JSX.Element {
  return (
    <Routes>
      <Route path="/login" element={<LoginPage />} />
      <Route
        path="/"
        element={
          <RequireAuth>
            <AppShell />
            <AssistantOverlay />
          </RequireAuth>
        }
      >
        <Route index element={<Navigate to="/overview" replace />} />
        <Route path="overview" element={<OverviewPage />} />
        <Route path="projects" element={<ProjectsPage />} />
        <Route path="projects/:projectId/rules" element={<LegacyProjectRulesRedirect />} />
        <Route
          path="projects/:projectId/settings"
          element={
            <RequireProjectSettings>
              <ProjectSettingsPage />
            </RequireProjectSettings>
          }
        />
        <Route
          path="flows"
          element={
            <RequireAnyRole roles={[...CATALOG_VIEWER_ROLES]}>
              <FlowsPage />
            </RequireAnyRole>
          }
        />
        <Route
          path="flows/create"
          element={
            <RequireAnyRole roles={[...CATALOG_EDITOR_ROLES]}>
              <FlowEditorPage />
            </RequireAnyRole>
          }
        />
        <Route
          path="flows/:flowId"
          element={
            <RequireAnyRole roles={[...CATALOG_VIEWER_ROLES]}>
              <FlowEditorPage />
            </RequireAnyRole>
          }
        />
        <Route
          path="flow-editor"
          element={
            <RequireAnyRole roles={[...CATALOG_EDITOR_ROLES]}>
              <FlowEditorPage />
            </RequireAnyRole>
          }
        />
        <Route path="rules/*" element={<Navigate to="/overview" replace />} />
        <Route path="rule-editor" element={<Navigate to="/overview" replace />} />
        <Route
          path="skills"
          element={
            <RequireAnyRole roles={[...CATALOG_VIEWER_ROLES]}>
              <SkillsPage />
            </RequireAnyRole>
          }
        />
        <Route
          path="skills/create"
          element={
            <RequireAnyRole roles={[...CATALOG_EDITOR_ROLES]}>
              <SkillEditorPage />
            </RequireAnyRole>
          }
        />
        <Route
          path="skills/:skillId"
          element={
            <RequireAnyRole roles={[...CATALOG_VIEWER_ROLES]}>
              <SkillEditorPage />
            </RequireAnyRole>
          }
        />
        <Route
          path="skill-editor"
          element={
            <RequireAnyRole roles={[...CATALOG_EDITOR_ROLES]}>
              <SkillEditorPage />
            </RequireAnyRole>
          }
        />
        <Route
          path="subagents"
          element={
            <RequireAnyRole roles={[...CATALOG_VIEWER_ROLES]}>
              <SubagentsPage />
            </RequireAnyRole>
          }
        />
        <Route
          path="subagents/create"
          element={
            <RequireAnyRole roles={[...CATALOG_EDITOR_ROLES]}>
              <SubagentEditorPage />
            </RequireAnyRole>
          }
        />
        <Route
          path="subagents/:subagentId"
          element={
            <RequireAnyRole roles={[...CATALOG_VIEWER_ROLES]}>
              <SubagentEditorPage />
            </RequireAnyRole>
          }
        />
        <Route
          path="subagent-editor"
          element={
            <RequireAnyRole roles={[...CATALOG_EDITOR_ROLES]}>
              <SubagentEditorPage />
            </RequireAnyRole>
          }
        />
        <Route
          path="requests"
          element={
            <RequireAnyRole roles={[...CATALOG_EDITOR_ROLES]}>
              <RequestsPage />
            </RequireAnyRole>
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
        <Route path="human-gate" element={<HumanGatePage />} />
        <Route path="audit-runtime" element={<AuditRuntimePage />} />
        <Route path="audit-agent" element={<AuditAgentPage />} />
        <Route path="audit-review" element={<AuditReviewPage />} />
        <Route path="prompt-package" element={<PromptPackagePage />} />
        <Route path="artifacts" element={<ArtifactsPage />} />
        <Route path="autonomy" element={<Navigate to="/projects" replace />} />
        <Route path="projects/:projectId/autonomy" element={<AutonomyPage />} />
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
          path="benchmark"
          element={
            <RequireBenchmark>
              <BenchmarkPage />
            </RequireBenchmark>
          }
        />
        <Route
          path="benchmark/:caseId"
          element={
            <RequireBenchmark>
              <BenchmarkLabPage />
            </RequireBenchmark>
          }
        />
        <Route
          path="benchmark/lab/:caseId"
          element={
            <RequireBenchmark>
              <LegacyBenchmarkLabRedirect />
            </RequireBenchmark>
          }
        />
        <Route
          path="flow-debug"
          element={
            <RequireAnyRole roles={[...CATALOG_EDITOR_ROLES]}>
              <FlowDebuggerPage />
            </RequireAnyRole>
          }
        />
        <Route
          path="users"
          element={
            <RequireRole role="ADMIN">
              <UsersPage />
            </RequireRole>
          }
        />
        <Route path="publication-queue" element={<Navigate to="/requests" replace />} />
      </Route>
      <Route path="*" element={<Navigate to="/overview" replace />} />
    </Routes>
  );
}
