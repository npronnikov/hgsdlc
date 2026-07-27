import { Suspense, useEffect, useState } from 'react';
import { Layout, Menu, Space, Avatar, Typography, Dropdown, Spin, Modal, Button, Alert } from 'antd';
import {
  ApartmentOutlined,
  BulbOutlined,
  CalendarOutlined,
  CopyOutlined,
  DeploymentUnitOutlined,
  ExperimentOutlined,
  GithubOutlined,
  InfoCircleOutlined,
  MenuFoldOutlined,
  MenuUnfoldOutlined,
  MoonOutlined,
  LogoutOutlined,
  PlayCircleOutlined,
  ProjectOutlined,
  RobotOutlined,
  SettingOutlined,
  SunOutlined,
  TeamOutlined,
  UserSwitchOutlined,
} from '@ant-design/icons';
import ReactMarkdown from 'react-markdown';
import { Outlet, useLocation, useNavigate } from 'react-router-dom';
import { useAuth } from '../auth/AuthContext.jsx';
import {
  canManageUsers,
  canUseBenchmark,
  canUseProductLaunch,
  canUseRunList,
  canUseRunConsole,
  canViewPublicationQueue,
  getUserRoles,
} from '../auth/roleModel.js';
import { useThemeMode } from '../theme/ThemeContext.jsx';
import { apiRequest } from '../api/request.js';
import { message } from '../ui/notifications.js';
import { consumeJustLoggedIn } from '../loginTransition.js';
import { VersionSwitcher } from './VersionSwitcher.jsx';
import {
  buildBenchmarkLabBreadcrumbLabels,
  parseBenchmarkLabLocation,
} from '../utils/benchmarkRoutes.js';

const { Header, Sider, Content } = Layout;
const { Text } = Typography;

function buildNavItems(userRoles) {
  const items = [
    { key: '/projects', icon: <ProjectOutlined />, label: 'Projects' },
    { key: '/flows', icon: <ApartmentOutlined />, label: 'Flows' },
    { key: '/skills', icon: <RobotOutlined />, label: 'Skills' },
    { key: '/subagents', icon: <UserSwitchOutlined />, label: 'Subagents' },
  ];
  if (canUseBenchmark({ roles: userRoles })) {
    items.push({ key: '/benchmark', icon: <ExperimentOutlined />, label: 'Benchmark' });
  }
  if (canViewPublicationQueue({ roles: userRoles })) {
    items.push({ key: '/requests', icon: <GithubOutlined />, label: 'Catalog Requests' });
  }
  if (canUseProductLaunch({ roles: userRoles })) {
    items.push({ key: '/product-pipeline', icon: <BulbOutlined />, label: 'Idea to Dev' });
  }
  if (canUseRunConsole({ roles: userRoles })) {
    items.push({ key: '/run-launch', icon: <PlayCircleOutlined />, label: 'Run Launch' });
    items.push({ key: '/schedule', icon: <CalendarOutlined />, label: 'Schedule Run' });
  }
  if (canUseRunList({ roles: userRoles })) {
    items.push({ key: '/run-console', icon: <DeploymentUnitOutlined />, label: 'Runs' });
  }
  return items;
}

const routeMeta = {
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

function shortRunId(runId) {
  const value = String(runId || '').trim();
  if (!value) {
    return '—';
  }
  if (value.length <= 8) {
    return value;
  }
  return `${value.slice(0, 8)}...`;
}

const LOGO_GRADIENT_CYCLE_MS = 42000;
const LOGO_GRADIENT_RESET_MS = 41900;

export default function AppShell() {
  const location = useLocation();
  const navigate = useNavigate();
  const { user, logout } = useAuth();
  const { isDark, toggleMode } = useThemeMode();
  const [collapsed, setCollapsed] = useState(true);
  const [benchmarkLabProjectLabel, setBenchmarkLabProjectLabel] = useState(null);
  const [autonomyProjectLabel, setAutonomyProjectLabel] = useState(null);
  const [settingsProjectLabel, setSettingsProjectLabel] = useState(null);
  const [logoAnimation, setLogoAnimation] = useState(null);
  const [entering, setEntering] = useState(() => consumeJustLoggedIn());
  const [versionModalOpen, setVersionModalOpen] = useState(false);
  const [appVersion, setAppVersion] = useState(null);
  const [appVersionLoading, setAppVersionLoading] = useState(false);
  const [appVersionError, setAppVersionError] = useState(null);
  const [commitCopied, setCommitCopied] = useState(false);
  const userRoles = getUserRoles(user);
  const navItems = buildNavItems(userRoles);
  const skillIdFromPath = location.pathname.startsWith('/skills/') ? location.pathname.split('/')[2] : null;
  const subagentIdFromPath = location.pathname.startsWith('/subagents/') ? location.pathname.split('/')[2] : null;
  const flowIdFromPath = location.pathname.startsWith('/flows/') ? location.pathname.split('/')[2] : null;
  const {
    isBenchmarkLabRoute,
    benchmarkCaseId: benchmarkCaseIdFromPath,
    isLegacyBenchmarkLabRoute,
    canonicalPath: benchmarkLabCanonicalPath,
  } = parseBenchmarkLabLocation(location.pathname);
  const isSkillEditorRoute = location.pathname.startsWith('/skills/');
  const isSubagentEditorRoute = location.pathname.startsWith('/subagents/');
  const isFlowEditorRoute = location.pathname.startsWith('/flows/');
  const isHumanGateRoute = ['/human-gate', '/gate-approval', '/gate-input'].includes(location.pathname);
  const isProjectAutonomyRoute = /^\/projects\/[^/]+\/autonomy$/.test(location.pathname);
  const isProjectSettingsRoute = /^\/projects\/[^/]+\/settings$/.test(location.pathname);
  const projectIdFromAutonomyPath = isProjectAutonomyRoute ? location.pathname.split('/')[2] : null;
  const projectIdFromSettingsPath = isProjectSettingsRoute ? location.pathname.split('/')[2] : null;
  const searchParams = new URLSearchParams(location.search || '');
  const isFlowDebugRoute = location.pathname === '/flow-debug';
  const flowDebugId = isFlowDebugRoute ? (searchParams.get('flowId') || '').split('@')[0] : null;
  const runIdFromQuery = searchParams.get('runId');
  const isRunConsoleRoute = location.pathname === '/run-console';
  const gateKindFromQuery = (searchParams.get('gateKind') || '').toLowerCase();
  const humanGateTitle = gateKindFromQuery === 'human_approval'
    ? 'Human Approval Gate'
    : gateKindFromQuery === 'human_input'
      ? 'Human Input Gate'
      : location.pathname === '/gate-approval'
        ? 'Human Approval Gate'
        : location.pathname === '/gate-input'
          ? 'Human Input Gate'
          : 'Human Gate';
  const meta = routeMeta[location.pathname]
    || (isProjectAutonomyRoute ? { title: 'Project Autonomy', menuKey: '/projects' } : null)
    || (isProjectSettingsRoute ? { title: 'Project Settings', menuKey: '/projects' } : null)
    || (isSkillEditorRoute ? { title: 'Skills', menuKey: '/skills' } : null)
    || (isSubagentEditorRoute ? { title: 'Subagents', menuKey: '/subagents' } : null)
    || (isFlowEditorRoute ? { title: 'Flows', menuKey: '/flows' } : null)
    || (isBenchmarkLabRoute ? { title: 'Benchmark Lab', menuKey: '/benchmark' } : null)
    || { title: 'Overview', menuKey: '/overview' };
  const selectedKey = meta.menuKey;
  const title = meta.title;
  const initials = user?.username ? user.username.slice(0, 2).toUpperCase() : 'HG';
  const showSkillIdCrumb = isSkillEditorRoute && skillIdFromPath && skillIdFromPath !== 'create';
  const showSubagentIdCrumb = isSubagentEditorRoute && subagentIdFromPath && subagentIdFromPath !== 'create';
  const showFlowIdCrumb = isFlowEditorRoute && flowIdFromPath && flowIdFromPath !== 'create';
  const displayName = user?.username || 'User';
  const bottomNavItems = [
    { key: '/settings', icon: <SettingOutlined />, label: 'Settings' },
    ...(canManageUsers(user) ? [{ key: '/users', icon: <TeamOutlined />, label: 'Users' }] : []),
  ];
  const userMenuItems = [
    {
      key: 'toggle-theme',
      icon: isDark ? <SunOutlined /> : <MoonOutlined />,
      label: isDark ? 'Light theme' : 'Dark theme',
    },
    { key: 'logout', icon: <LogoutOutlined />, label: 'Logout' },
    { type: 'divider' },
    { key: 'version', icon: <InfoCircleOutlined />, label: 'Version' },
  ];

  const loadAppVersion = async () => {
    setAppVersionLoading(true);
    setAppVersionError(null);
    try {
      const data = await apiRequest('/system/version');
      setAppVersion(data);
    } catch (err) {
      setAppVersion(null);
      setAppVersionError(err);
      message.errorFrom(err, 'Failed to load application version');
    } finally {
      setAppVersionLoading(false);
    }
  };

  const openVersionModal = () => {
    setVersionModalOpen(true);
    setCommitCopied(false);
    if (!appVersion && !appVersionLoading) {
      loadAppVersion();
    }
  };

  const copyCommitHash = async () => {
    const commitSha = appVersion?.commit_sha;
    if (!commitSha || commitSha === 'unknown') {
      return;
    }
    try {
      await navigator.clipboard.writeText(commitSha);
      setCommitCopied(true);
      message.success('Commit hash copied');
    } catch (err) {
      message.errorFrom(err, 'Failed to copy commit hash');
    }
  };

  useEffect(() => {
    if (!entering) return undefined;
    const t = setTimeout(() => setEntering(false), 500);
    return () => clearTimeout(t);
  }, [entering]);

  useEffect(() => {
    if (!isBenchmarkLabRoute || !benchmarkCaseIdFromPath) {
      setBenchmarkLabProjectLabel(null);
      return;
    }
    let active = true;
    const loadBenchmarkCaseProject = async () => {
      try {
        const [cases, projects] = await Promise.all([
          apiRequest('/benchmark/cases'),
          apiRequest('/projects').catch(() => []),
        ]);
        if (!active) {
          return;
        }
        const benchmarkCase = Array.isArray(cases)
          ? cases.find((item) => item?.id === benchmarkCaseIdFromPath)
          : null;
        const labels = buildBenchmarkLabBreadcrumbLabels(
          benchmarkCase,
          Array.isArray(projects) ? projects : [],
        );
        setBenchmarkLabProjectLabel(labels[1] || null);
      } catch (_) {
        if (!active) {
          return;
        }
        setBenchmarkLabProjectLabel(null);
      }
    };
    loadBenchmarkCaseProject();
    return () => {
      active = false;
    };
  }, [isBenchmarkLabRoute, benchmarkCaseIdFromPath]);

  useEffect(() => {
    if (!isProjectAutonomyRoute || !projectIdFromAutonomyPath) {
      setAutonomyProjectLabel(null);
      return;
    }
    let active = true;
    const loadProjectLabel = async () => {
      try {
        const projects = await apiRequest('/projects');
        if (!active) {
          return;
        }
        const project = Array.isArray(projects)
          ? projects.find((item) => item?.id === projectIdFromAutonomyPath)
          : null;
        setAutonomyProjectLabel(project?.name || projectIdFromAutonomyPath);
      } catch (_) {
        if (!active) {
          return;
        }
        setAutonomyProjectLabel(projectIdFromAutonomyPath);
      }
    };
    loadProjectLabel();
    return () => {
      active = false;
    };
  }, [isProjectAutonomyRoute, projectIdFromAutonomyPath]);

  useEffect(() => {
    if (!isProjectSettingsRoute || !projectIdFromSettingsPath) {
      setSettingsProjectLabel(null);
      return;
    }
    let active = true;
    const loadProjectLabel = async () => {
      try {
        const projects = await apiRequest('/projects');
        if (!active) {
          return;
        }
        const project = Array.isArray(projects)
          ? projects.find((item) => item?.id === projectIdFromSettingsPath)
          : null;
        setSettingsProjectLabel(project?.name || projectIdFromSettingsPath);
      } catch (_) {
        if (!active) {
          return;
        }
        setSettingsProjectLabel(projectIdFromSettingsPath);
      }
    };
    loadProjectLabel();
    return () => {
      active = false;
    };
  }, [isProjectSettingsRoute, projectIdFromSettingsPath]);

  useEffect(() => {
    if (isLegacyBenchmarkLabRoute && benchmarkLabCanonicalPath) {
      navigate(`${benchmarkLabCanonicalPath}${location.search || ''}`, { replace: true });
    }
  }, [isLegacyBenchmarkLabRoute, benchmarkLabCanonicalPath, location.search, navigate]);

  useEffect(() => {
    if (!user || typeof window === 'undefined') {
      setLogoAnimation(null);
      return undefined;
    }

    const motionQuery = window.matchMedia('(prefers-reduced-motion: reduce)');
    let intervalId = null;

    const triggerLogoAnimation = () => {
      setLogoAnimation('fill');
    };

    const startLoop = () => {
      if (motionQuery.matches) {
        setLogoAnimation(null);
        return;
      }
      triggerLogoAnimation();
      intervalId = window.setInterval(triggerLogoAnimation, LOGO_GRADIENT_CYCLE_MS);
    };

    const stopLoop = () => {
      if (intervalId !== null) {
        window.clearInterval(intervalId);
        intervalId = null;
      }
    };

    const handleMotionPreferenceChange = () => {
      stopLoop();
      startLoop();
    };

    startLoop();

    if (typeof motionQuery.addEventListener === 'function') {
      motionQuery.addEventListener('change', handleMotionPreferenceChange);
    } else {
      motionQuery.addListener(handleMotionPreferenceChange);
    }

    return () => {
      stopLoop();
      if (typeof motionQuery.removeEventListener === 'function') {
        motionQuery.removeEventListener('change', handleMotionPreferenceChange);
      } else {
        motionQuery.removeListener(handleMotionPreferenceChange);
      }
    };
  }, [user?.username]);

  useEffect(() => {
    if (!logoAnimation || typeof window === 'undefined') {
      return undefined;
    }
    const timeoutId = window.setTimeout(() => {
      setLogoAnimation(null);
    }, LOGO_GRADIENT_RESET_MS);
    return () => {
      window.clearTimeout(timeoutId);
    };
  }, [logoAnimation]);

  return (
    <>
    <Layout className={`hg-layout${entering ? ' entering' : ''}`}>
      <Sider
        width={240}
        collapsedWidth={72}
        collapsible
        collapsed={collapsed}
        onCollapse={setCollapsed}
        trigger={null}
        className="hg-sider"
      >
        <div className={`brand ${collapsed ? 'brand-collapsed' : ''}`}>
          <button
            className="sider-brand-link"
            type="button"
            onClick={() => navigate('/overview')}
          >
            <div className={`brand-mark ${logoAnimation ? `logo-anim-${logoAnimation}` : ''}`}>HG</div>
            {!collapsed && (
            <div>
              <Text strong>SDLC</Text>
              <div className="muted">Control Tower</div>
            </div>
            )}
          </button>
        </div>
        <Menu
          mode="inline"
          selectedKeys={[selectedKey]}
          items={navItems}
          onClick={({ key }) => navigate(key)}
          inlineCollapsed={collapsed}
        />
        <Menu
          mode="inline"
          selectedKeys={[selectedKey]}
          items={bottomNavItems}
          onClick={({ key }) => navigate(key)}
          inlineCollapsed={collapsed}
          className="hg-sider-bottom-menu"
        />
        <div className={`sider-controls ${collapsed ? 'is-collapsed' : ''}`}>
          <Dropdown
            trigger={['hover', 'click']}
            menu={{
              items: userMenuItems,
              onClick: ({ key }) => {
                if (key === 'logout') {
                  logout();
                } else if (key === 'toggle-theme') {
                  toggleMode();
                } else if (key === 'version') {
                  openVersionModal();
                } else {
                  navigate(key);
                }
              },
            }}
          >
            <div className={`profile-menu-trigger ${collapsed ? 'is-collapsed' : ''}`}>
              <Avatar size={24} style={{ backgroundColor: '#4f46e5', flexShrink: 0 }}>{initials}</Avatar>
              {!collapsed && <span>{displayName}</span>}
            </div>
          </Dropdown>
        </div>
      </Sider>
      <Layout>
        <Header className="hg-header">
          <Space size="middle" className="hg-header-main">
            <button
              className="header-drawer-toggle"
              type="button"
              onClick={() => setCollapsed((value) => !value)}
              aria-label={collapsed ? 'Expand sidebar' : 'Collapse sidebar'}
            >
              {collapsed ? <MenuUnfoldOutlined /> : <MenuFoldOutlined />}
            </button>
            <div className="hg-breadcrumbs">
              <button type="button" onClick={() => navigate('/overview')}>SDLC</button>
              <span>/</span>
                {isBenchmarkLabRoute ? (
                  <>
                    <button type="button" onClick={() => navigate('/benchmark')}>Benchmark Lab</button>
                    {benchmarkLabProjectLabel ? (
                      <>
                        <span>/</span>
                        <button type="button" onClick={() => navigate(location.pathname)}>
                          {benchmarkLabProjectLabel}
                        </button>
                      </>
                    ) : null}
                  </>
                ) : isFlowDebugRoute ? (
                <>
                  <button type="button" onClick={() => navigate('/flows')}>Flows</button>
                  <span>/</span>
                  {flowDebugId ? (
                    <>
                      <button type="button" onClick={() => navigate(`/flows/${flowDebugId}`)}>
                        {flowDebugId}
                      </button>
                      <span>/</span>
                    </>
                  ) : null}
                  <button type="button" onClick={() => navigate(location.pathname + location.search)}>debug</button>
                </>
                ) : isHumanGateRoute ? (
                <>
                  <button
                    type="button"
                    onClick={() => navigate(runIdFromQuery ? `/run-console?runId=${runIdFromQuery}` : '/run-console')}
                  >
                    Run Console
                  </button>
                  <span>/</span>
                  <button type="button" onClick={() => navigate(location.pathname + location.search)}>
                    {humanGateTitle}
                  </button>
                </>
              ) : isProjectAutonomyRoute ? (
                <>
                  <button type="button" onClick={() => navigate('/projects')}>
                    {autonomyProjectLabel || projectIdFromAutonomyPath || 'Project'}
                  </button>
                  <span>/</span>
                  <button type="button" onClick={() => navigate(location.pathname + location.search)}>
                    Autonomy Dashboard
                  </button>
                </>
              ) : isProjectSettingsRoute ? (
                <>
                  <button type="button" onClick={() => navigate('/projects')}>
                    {settingsProjectLabel || projectIdFromSettingsPath || 'Project'}
                  </button>
                  <span>/</span>
                  <button type="button" onClick={() => navigate(location.pathname + location.search)}>
                    Settings
                  </button>
                </>
              ) : (
                <>
                  <button type="button" onClick={() => navigate(selectedKey)}>{title}</button>
                  {showSkillIdCrumb && (
                    <>
                      <span>/</span>
                      <button type="button" onClick={() => navigate(location.pathname)}>{skillIdFromPath}</button>
                    </>
                  )}
                  {showSubagentIdCrumb && (
                    <>
                      <span>/</span>
                      <button type="button" onClick={() => navigate(location.pathname)}>{subagentIdFromPath}</button>
                    </>
                  )}
                  {showFlowIdCrumb && (
                    <>
                      <span>/</span>
                      <button type="button" onClick={() => navigate(location.pathname)}>{flowIdFromPath}</button>
                    </>
                  )}
                    {isRunConsoleRoute && runIdFromQuery && (
                      <>
                        <span>/</span>
                        <button type="button" onClick={() => navigate(location.pathname + location.search)}>
                          {shortRunId(runIdFromQuery)}
                        </button>
                      </>
                    )}
                  </>
                )}
              <span id="hg-header-breadcrumb-chips-root" className="hg-breadcrumb-chips" />
            </div>
          </Space>
          <div className="hg-header-right">
            <div id="hg-header-actions-root" className="hg-header-actions" />
            <VersionSwitcher />
          </div>
        </Header>
        <Content className="hg-content">
          {/* Suspense ограничен областью контента: при ленивой загрузке страницы
              сам каркас (Sider/Header) остаётся смонтированным, поэтому страницы
              монтируются один раз (иначе boundary над AppShell перемонтировал
              весь каркас и эффекты страниц срабатывали дважды). */}
          <Suspense
            fallback={(
              <div style={{ minHeight: '60vh', display: 'grid', placeItems: 'center' }}>
                <Spin size="large" />
              </div>
            )}
          >
            <Outlet />
          </Suspense>
        </Content>
      </Layout>
    </Layout>
    <Modal
      title="HG SDLC Version"
      open={versionModalOpen}
      onCancel={() => setVersionModalOpen(false)}
      footer={null}
      width={720}
      className="app-version-modal"
    >
      {appVersionLoading ? (
        <div className="app-version-loading">
          <Spin />
        </div>
      ) : appVersionError ? (
        <Alert
          type="error"
          showIcon
          message="Failed to load application version"
          action={(
            <Button size="small" onClick={loadAppVersion}>
              Retry
            </Button>
          )}
        />
      ) : appVersion ? (
        <div className="app-version-content">
          <section className="app-version-summary" aria-label="Application version">
            <div className="app-version-field">
              <span className="app-version-label">Application</span>
              <strong>{appVersion.version || 'unknown'}</strong>
            </div>
            <div className="app-version-field">
              <span className="app-version-label">Nightly</span>
              <strong>{appVersion.nightly ? 'Yes' : 'No'}</strong>
            </div>
            <div className="app-version-field app-version-commit">
              <span className="app-version-label">Build commit</span>
              <div className="app-version-commit-line">
                <code>{appVersion.commit_sha_short || 'unknown'}</code>
                <Button
                  type="text"
                  size="small"
                  icon={<CopyOutlined />}
                  aria-label="Copy commit hash"
                  onClick={copyCommitHash}
                  disabled={!appVersion.commit_sha || appVersion.commit_sha === 'unknown'}
                >
                  {commitCopied ? 'Copied' : 'Copy'}
                </Button>
              </div>
            </div>
          </section>
          <section className="app-version-release-notes" aria-label="Release notes">
            <Typography.Title level={5}>Release notes</Typography.Title>
            <div className="app-version-markdown">
              <ReactMarkdown>{appVersion.release_notes || 'No release notes available.'}</ReactMarkdown>
            </div>
          </section>
        </div>
      ) : null}
    </Modal>
    </>
  );
}
