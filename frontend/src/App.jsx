import { lazy } from 'react';
import {
  HashRouter, Navigate, Route, Routes, useLocation, useParams,
} from 'react-router-dom';
import { Spin } from 'antd';
import AppShell from './components/AppShell.jsx';
import ErrorBoundary from './components/ErrorBoundary.jsx';
import Login from './pages/Login.jsx';
import {
  canManageUsers,
  canUseBenchmark,
  canUseProductLaunch,
  canUseRunList,
  canUseRunConsole,
  canEditProjectSettings,
  hasAnyRole,
} from './auth/roleModel.js';
// Code-splitting (H5): страницы грузятся лениво, чтобы не тянуть весь UI
// (monaco/mermaid/reactflow + 2200-строчные страницы) в стартовый бандл.
// Login оставлен eager — он нужен на первом рендере.
const Overview = lazy(() => import('./pages/Overview.jsx'));
const Projects = lazy(() => import('./pages/Projects.jsx'));
const ProjectSettings = lazy(() => import('./pages/ProjectSettings.jsx'));
const Flows = lazy(() => import('./pages/Flows.jsx'));
const FlowEditor = lazy(() => import('./pages/FlowEditor.jsx'));
const Skills = lazy(() => import('./pages/Skills.jsx'));
const SkillEditor = lazy(() => import('./pages/SkillEditor.jsx'));
const Subagents = lazy(() => import('./pages/Subagents.jsx'));
const SubagentEditor = lazy(() => import('./pages/SubagentEditor.jsx'));
const Requests = lazy(() => import('./pages/Requests.jsx'));
const RunLaunch = lazy(() => import('./pages/RunLaunch.jsx'));
const RunConsole = lazy(() => import('./pages/RunConsole.jsx'));
const GatesInbox = lazy(() => import('./pages/GatesInbox.jsx'));
const HumanGate = lazy(() => import('./pages/HumanGate.jsx'));
const Settings = lazy(() => import('./pages/Settings.jsx'));
const AuditRuntime = lazy(() => import('./pages/AuditRuntime.jsx'));
const AuditAgent = lazy(() => import('./pages/AuditAgent.jsx'));
const AuditReview = lazy(() => import('./pages/AuditReview.jsx'));
const Autonomy = lazy(() => import('./pages/Autonomy.jsx'));
const PromptPackage = lazy(() => import('./pages/PromptPackage.jsx'));
const Artifacts = lazy(() => import('./pages/Artifacts.jsx'));
const DeltaSummary = lazy(() => import('./pages/DeltaSummary.jsx'));
const Users = lazy(() => import('./pages/Users.jsx'));
const ProductPipeline = lazy(() => import('./pages/ProductPipelineMvp.jsx'));
const Benchmark = lazy(() => import('./pages/Benchmark.jsx'));
const BenchmarkLab = lazy(() => import('./pages/BenchmarkLab.jsx'));
const FlowDebugger = lazy(() => import('./pages/FlowDebugger.jsx'));
const Schedule = lazy(() => import('./pages/Schedule.jsx'));
import { AuthProvider, useAuth } from './auth/AuthContext.jsx';

const CATALOG_EDITOR_ROLES = ['ADMIN', 'FLOW_CONFIGURATOR'];
const CATALOG_VIEWER_ROLES = [...CATALOG_EDITOR_ROLES, 'PRODUCT_OWNER'];

function RequireAuth({ children }) {
  const { user, loading } = useAuth();
  if (loading) {
    return (
      <div style={{ minHeight: '100vh', display: 'grid', placeItems: 'center' }}>
        <Spin size="large" />
      </div>
    );
  }
  if (!user) {
    return <Navigate to="/login" replace />;
  }
  return children;
}

function RequireRole({ role, children }) {
  const { user } = useAuth();
  if (!hasAnyRole(user, [role])) {
    return <Navigate to="/overview" replace />;
  }
  return children;
}

function RequireAnyRole({ roles, children }) {
  const { user } = useAuth();
  const hasAllowedRole = hasAnyRole(user, roles);
  if (!hasAllowedRole) {
    return <Navigate to="/overview" replace />;
  }
  return children;
}

function RequireProductLaunch({ children }) {
  const { user } = useAuth();
  if (!canUseProductLaunch(user)) {
    return <Navigate to="/overview" replace />;
  }
  return children;
}

function RequireRunConsole({ children }) {
  const { user } = useAuth();
  if (!canUseRunConsole(user)) {
    return <Navigate to="/overview" replace />;
  }
  return children;
}

function RequireRunList({ children }) {
  const { user } = useAuth();
  if (!canUseRunList(user)) {
    return <Navigate to="/overview" replace />;
  }
  return children;
}

function RequireBenchmark({ children }) {
  const { user } = useAuth();
  if (!canUseBenchmark(user)) {
    return <Navigate to="/overview" replace />;
  }
  return children;
}

function RequireProjectSettings({ children }) {
  const { user } = useAuth();
  if (!canEditProjectSettings(user)) {
    return <Navigate to="/projects" replace />;
  }
  return children;
}

function LegacyBenchmarkLabRedirect() {
  const { caseId } = useParams();
  const location = useLocation();
  return <Navigate to={`/benchmark/${caseId}${location.search || ''}`} replace />;
}

function LegacyProjectRulesRedirect() {
  const { projectId } = useParams();
  return <Navigate to={`/projects/${projectId}/settings`} replace />;
}

export default function App() {
  return (
    <ErrorBoundary>
      <AuthProvider>
        <HashRouter future={{ v7_startTransition: true, v7_relativeSplatPath: true }}>
          <Routes>
          <Route path="/login" element={<Login />} />
          <Route
            path="/"
            element={
              <RequireAuth>
                <AppShell />
              </RequireAuth>
            }
          >
            <Route index element={<Navigate to="/overview" replace />} />
            <Route path="overview" element={<Overview />} />
            <Route path="projects" element={<Projects />} />
            <Route
              path="projects/:projectId/rules"
              element={<LegacyProjectRulesRedirect />}
            />
            <Route
              path="projects/:projectId/settings"
              element={(
                <RequireProjectSettings>
                  <ProjectSettings />
                </RequireProjectSettings>
              )}
            />
            <Route path="flows" element={<Flows />} />
            <Route
              path="flows/create"
              element={(
                <RequireAnyRole roles={['ADMIN', 'FLOW_CONFIGURATOR']}>
                  <FlowEditor />
                </RequireAnyRole>
              )}
            />
            <Route
              path="flows/:flowId"
              element={(
                <RequireAnyRole roles={CATALOG_VIEWER_ROLES}>
                  <FlowEditor />
                </RequireAnyRole>
              )}
            />
            <Route
              path="flow-editor"
              element={(
                <RequireAnyRole roles={CATALOG_EDITOR_ROLES}>
                  <FlowEditor />
                </RequireAnyRole>
              )}
            />
            <Route path="rules/*" element={<Navigate to="/overview" replace />} />
            <Route path="rule-editor" element={<Navigate to="/overview" replace />} />
            <Route path="skills" element={<Skills />} />
            <Route
              path="skills/create"
              element={(
                <RequireAnyRole roles={['ADMIN', 'FLOW_CONFIGURATOR']}>
                  <SkillEditor />
                </RequireAnyRole>
              )}
            />
            <Route
              path="skills/:skillId"
              element={(
                <RequireAnyRole roles={CATALOG_VIEWER_ROLES}>
                  <SkillEditor />
                </RequireAnyRole>
              )}
            />
            <Route
              path="skill-editor"
              element={(
                <RequireAnyRole roles={CATALOG_EDITOR_ROLES}>
                  <SkillEditor />
                </RequireAnyRole>
              )}
            />
            <Route path="subagents" element={<Subagents />} />
            <Route
              path="subagents/create"
              element={(
                <RequireAnyRole roles={['ADMIN', 'FLOW_CONFIGURATOR']}>
                  <SubagentEditor />
                </RequireAnyRole>
              )}
            />
            <Route
              path="subagents/:subagentId"
              element={(
                <RequireAnyRole roles={CATALOG_VIEWER_ROLES}>
                  <SubagentEditor />
                </RequireAnyRole>
              )}
            />
            <Route
              path="subagent-editor"
              element={(
                <RequireAnyRole roles={CATALOG_EDITOR_ROLES}>
                  <SubagentEditor />
                </RequireAnyRole>
              )}
            />
            <Route
              path="requests"
              element={(
                <RequireAnyRole roles={CATALOG_EDITOR_ROLES}>
                  <Requests />
                </RequireAnyRole>
              )}
            />
            <Route
              path="run-launch"
              element={(
                <RequireRunConsole>
                  <RunLaunch />
                </RequireRunConsole>
              )}
            />
            <Route
              path="run-console"
              element={(
                <RequireRunList>
                  <RunConsole />
                </RequireRunList>
              )}
            />
            <Route
              path="schedule"
              element={(
                <RequireRunConsole>
                  <Schedule />
                </RequireRunConsole>
              )}
            />
            <Route path="settings" element={<Settings />} />
            <Route path="gates-inbox" element={<GatesInbox />} />
            <Route path="gate-input" element={<HumanGate />} />
            <Route path="gate-approval" element={<HumanGate />} />
            <Route path="human-gate" element={<HumanGate />} />
            <Route path="audit-runtime" element={<AuditRuntime />} />
            <Route path="audit-agent" element={<AuditAgent />} />
            <Route path="audit-review" element={<AuditReview />} />
            <Route path="prompt-package" element={<PromptPackage />} />
            <Route path="artifacts" element={<Artifacts />} />
            <Route path="autonomy" element={<Navigate to="/projects" replace />} />
            <Route path="projects/:projectId/autonomy" element={<Autonomy />} />
            <Route path="delta-summary" element={<DeltaSummary />} />
            <Route
              path="product-pipeline"
              element={(
                <RequireProductLaunch>
                  <ProductPipeline />
                </RequireProductLaunch>
              )}
            />
            <Route
              path="benchmark"
              element={(
                <RequireBenchmark>
                  <Benchmark />
                </RequireBenchmark>
              )}
            />
            <Route
              path="benchmark/:caseId"
              element={(
                <RequireBenchmark>
                  <BenchmarkLab />
                </RequireBenchmark>
              )}
            />
            <Route
              path="benchmark/lab/:caseId"
              element={(
                <RequireBenchmark>
                  <LegacyBenchmarkLabRedirect />
                </RequireBenchmark>
              )}
            />
            <Route path="flow-debug" element={<FlowDebugger />} />
            <Route
              path="users"
              element={
                <RequireRole role="ADMIN">
                  <Users />
                </RequireRole>
              }
            />
            <Route path="publication-queue" element={<Navigate to="/requests" replace />} />
          </Route>
          <Route path="*" element={<Navigate to="/overview" replace />} />
          </Routes>
        </HashRouter>
      </AuthProvider>
    </ErrorBoundary>
  );
}
