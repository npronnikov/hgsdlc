import { lazy } from 'react';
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

// Code-splitting: каждая страница в свой чанк (Monaco/Mermaid/ReactFlow едут
// только в чанки тех страниц, которые их используют). Паритет с v1, где все
// 25 страниц были обёрнуты React.lazy (App.jsx:21-48). Lazy-обёртка над barrel
// re-export: Rollup при lazy создаёт отдельный чанк на каждый named import.
const LoginPage = lazy(() => import('@domains/auth').then((m) => ({ default: m.LoginPage })));
const OverviewPage = lazy(() => import('@domains/overview').then((m) => ({ default: m.OverviewPage })));
const FlowsPage = lazy(() => import('@domains/catalog').then((m) => ({ default: m.FlowsPage })));
const SkillsPage = lazy(() => import('@domains/catalog').then((m) => ({ default: m.SkillsPage })));
const SubagentsPage = lazy(() => import('@domains/catalog').then((m) => ({ default: m.SubagentsPage })));
const SkillEditorPage = lazy(() => import('@domains/catalog').then((m) => ({ default: m.SkillEditorPage })));
const SubagentEditorPage = lazy(() => import('@domains/catalog').then((m) => ({ default: m.SubagentEditorPage })));
const RequestsPage = lazy(() => import('@domains/catalog').then((m) => ({ default: m.RequestsPage })));
const FlowEditorPage = lazy(() => import('@domains/flow-editor').then((m) => ({ default: m.FlowEditorPage })));
const FlowDebuggerPage = lazy(() => import('@domains/flow-editor').then((m) => ({ default: m.FlowDebuggerPage })));
const RunConsolePage = lazy(() => import('@domains/runtime').then((m) => ({ default: m.RunConsolePage })));
const RunLaunchPage = lazy(() => import('@domains/runtime').then((m) => ({ default: m.RunLaunchPage })));
const SchedulePage = lazy(() => import('@domains/runtime').then((m) => ({ default: m.SchedulePage })));
const GatesInboxPage = lazy(() => import('@domains/runtime').then((m) => ({ default: m.GatesInboxPage })));
const AuditRuntimePage = lazy(() => import('@domains/runtime').then((m) => ({ default: m.AuditRuntimePage })));
const AuditAgentPage = lazy(() => import('@domains/runtime').then((m) => ({ default: m.AuditAgentPage })));
const AuditReviewPage = lazy(() => import('@domains/runtime').then((m) => ({ default: m.AuditReviewPage })));
const ArtifactsPage = lazy(() => import('@domains/runtime').then((m) => ({ default: m.ArtifactsPage })));
const DeltaSummaryPage = lazy(() => import('@domains/runtime').then((m) => ({ default: m.DeltaSummaryPage })));
const PromptPackagePage = lazy(() => import('@domains/runtime').then((m) => ({ default: m.PromptPackagePage })));
const HumanGatePage = lazy(() => import('@domains/runtime').then((m) => ({ default: m.HumanGatePage })));
const BenchmarkPage = lazy(() => import('@domains/benchmark').then((m) => ({ default: m.BenchmarkPage })));
const BenchmarkLabPage = lazy(() => import('@domains/benchmark').then((m) => ({ default: m.BenchmarkLabPage })));
const ProjectsPage = lazy(() => import('@domains/project').then((m) => ({ default: m.ProjectsPage })));
const ProjectSettingsPage = lazy(() => import('@domains/project').then((m) => ({ default: m.ProjectSettingsPage })));
const UsersPage = lazy(() => import('@domains/project').then((m) => ({ default: m.UsersPage })));
const ProductPipelinePage = lazy(() => import('@domains/project').then((m) => ({ default: m.ProductPipelinePage })));
const AutonomyPage = lazy(() => import('@domains/project').then((m) => ({ default: m.AutonomyPage })));
const SettingsPage = lazy(() => import('@domains/platform').then((m) => ({ default: m.SettingsPage })));

const CATALOG_EDITOR_ROLES = ['ADMIN', 'FLOW_CONFIGURATOR'] as const;
const CATALOG_VIEWER_ROLES = [...CATALOG_EDITOR_ROLES, 'PRODUCT_OWNER'] as const;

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
        <Route path="flows" element={<FlowsPage />} />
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
        <Route path="skills" element={<SkillsPage />} />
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
        <Route path="subagents" element={<SubagentsPage />} />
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
        <Route path="flow-debug" element={<FlowDebuggerPage />} />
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
