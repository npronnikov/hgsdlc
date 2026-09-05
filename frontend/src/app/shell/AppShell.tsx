import { Suspense, useEffect, useState, type ReactNode } from 'react';
import { Layout, Menu, Space, Avatar, Typography, Dropdown, Spin, type MenuProps } from 'antd';
import {
  ApartmentOutlined,
  BulbOutlined,
  CalendarOutlined,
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
import { Outlet, useLocation, useNavigate } from 'react-router-dom';
import { useTranslation } from 'react-i18next';
import {
  apiRequest,
  consumeJustLoggedIn,
  canManageUsers,
  canUseBenchmark,
  canUseProductLaunch,
  canUseRunList,
  canUseRunConsole,
  canViewCatalog,
  canViewPublicationQueue,
  getUserRoles,
  useAuth,
  useThemeMode,
  type Role,
} from '@shared/index';
import { routeMeta } from './routeMeta';
import { VersionModal } from './versionModal';

const { Header, Sider, Content } = Layout;
const { Text } = Typography;

interface NavItem {
  key: string;
  icon: ReactNode;
  label: string;
}

// Разделитель блоков меню (AntD рисует inset-линию, не на всю ширину).
interface NavDivider {
  key: string;
  type: 'divider';
}

interface NavT {
  (key: string, options?: Record<string, unknown>): string;
}

function buildNavItems(userRoles: Role[], t: NavT): (NavItem | NavDivider)[] {
  const items: (NavItem | NavDivider)[] = [];
  if (canUseRunConsole({ roles: userRoles })) {
    items.push({ key: '/run-launch', icon: <PlayCircleOutlined />, label: t('nav.runLaunch') });
  }
  if (canUseRunList({ roles: userRoles })) {
    items.push({ key: '/run-console', icon: <DeploymentUnitOutlined />, label: t('nav.runs') });
  }
  if (canUseRunConsole({ roles: userRoles })) {
    items.push({ key: '/schedule', icon: <CalendarOutlined />, label: t('nav.scheduleRun') });
  }
  if (canUseProductLaunch({ roles: userRoles })) {
    items.push({ key: '/product-pipeline', icon: <BulbOutlined />, label: t('nav.ideaToDev') });
  }
  if (items.length > 0) {
    items.push({ key: 'nav-run-section-divider', type: 'divider' });
  }
  items.push({ key: '/projects', icon: <ProjectOutlined />, label: t('nav.projects') });
  // Пункты каталога показываем только тем, кто может открыть карточку: иначе пользователь
  // кликает по видимому пункту и упирается в отказ по правам.
  if (canViewCatalog({ roles: userRoles })) {
    items.push(
      { key: '/flows', icon: <ApartmentOutlined />, label: t('nav.flows') },
      { key: '/skills', icon: <RobotOutlined />, label: t('nav.skills') },
      { key: '/subagents', icon: <UserSwitchOutlined />, label: t('nav.subagents') },
    );
  }
  if (canUseBenchmark({ roles: userRoles })) {
    items.push({ key: '/benchmark', icon: <ExperimentOutlined />, label: t('nav.benchmark') });
  }
  if (canViewPublicationQueue({ roles: userRoles })) {
    items.push({ key: '/requests', icon: <GithubOutlined />, label: t('nav.catalogRequests') });
  }
  return items;
}

const LOGO_GRADIENT_CYCLE_MS = 42000;
const LOGO_GRADIENT_RESET_MS = 41900;

// Breadcrumb-хелперы для benchmark-lab роута импортируются из домена (порт
// frontend/src/utils/benchmarkRoutes.js). Раньше здесь была упрощённая inline-заглушка,
// располагавшая только базовую форму /benchmark/:caseId и не учитывавшая fallback'и
// project_name/case_name/artifact'ов — теперь полный паритет с v1.
import {
  parseBenchmarkLabLocation,
  resolveBenchmarkLabProjectLabel,
} from '@domains/benchmark/lib';

function shortRunId(runId: string | null | undefined): string {
  const value = String(runId || '').trim();
  if (!value) {
    return '—';
  }
  if (value.length <= 8) {
    return value;
  }
  return `${value.slice(0, 8)}...`;
}

export function AppShell(): JSX.Element {
  const location = useLocation();
  const navigate = useNavigate();
  const { user, logout } = useAuth();
  const { isDark, toggleMode } = useThemeMode();
  const { t } = useTranslation();
  const [collapsed, setCollapsed] = useState(true);
  const [benchmarkLabProjectLabel, setBenchmarkLabProjectLabel] = useState<string | null>(null);
  const [autonomyProjectLabel, setAutonomyProjectLabel] = useState<string | null>(null);
  const [settingsProjectLabel, setSettingsProjectLabel] = useState<string | null>(null);
  const [logoAnimation, setLogoAnimation] = useState<'fill' | null>(null);
  const [entering, setEntering] = useState<boolean>(() => consumeJustLoggedIn());
  const [versionModalOpen, setVersionModalOpen] = useState(false);

  const userRoles = getUserRoles(user);
  const navItems = buildNavItems(userRoles, t);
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
    ? t('route.humanApprovalGate')
    : gateKindFromQuery === 'human_input'
      ? t('route.humanInputGate')
      : location.pathname === '/gate-approval'
        ? t('route.humanApprovalGate')
        : location.pathname === '/gate-input'
          ? t('route.humanInputGate')
          : t('route.humanGate');
  const meta = routeMeta[location.pathname]
    || (isProjectAutonomyRoute ? { title: 'route.projectAutonomy', menuKey: '/projects' } : null)
    || (isProjectSettingsRoute ? { title: 'route.projectSettings', menuKey: '/projects' } : null)
    || (isSkillEditorRoute ? { title: 'route.skills', menuKey: '/skills' } : null)
    || (isSubagentEditorRoute ? { title: 'route.subagents', menuKey: '/subagents' } : null)
    || (isFlowEditorRoute ? { title: 'route.flows', menuKey: '/flows' } : null)
    || (isBenchmarkLabRoute ? { title: 'route.benchmarkLab', menuKey: '/benchmark' } : null)
    || { title: 'route.overview', menuKey: '/overview' };
  const selectedKey = meta.menuKey;
  const title = t(meta.title);
  const initials = user?.username ? user.username.slice(0, 2).toUpperCase() : t('brand.logoFallback');
  const showSkillIdCrumb = isSkillEditorRoute && skillIdFromPath && skillIdFromPath !== 'create';
  const showSubagentIdCrumb = isSubagentEditorRoute && subagentIdFromPath && subagentIdFromPath !== 'create';
  const showFlowIdCrumb = isFlowEditorRoute && flowIdFromPath && flowIdFromPath !== 'create';
  const displayName = user?.username || t('user.fallbackName');
  const bottomNavItems: NavItem[] = [
    { key: '/settings', icon: <SettingOutlined />, label: t('nav.settings') },
    ...(canManageUsers(user) ? [{ key: '/users', icon: <TeamOutlined />, label: t('nav.users') }] : []),
  ];
  const userMenuItems = [
    {
      key: 'toggle-theme',
      icon: isDark ? <SunOutlined /> : <MoonOutlined />,
      label: isDark ? t('theme.toggleToLight') : t('theme.toggleToDark'),
    },
    { key: 'logout', icon: <LogoutOutlined />, label: t('user.menu.logout') },
    { key: 'divider', type: 'divider' as const },
    { key: 'version', icon: <InfoCircleOutlined />, label: t('user.menu.version') },
  ];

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
    const loadBenchmarkCaseProject = async (): Promise<void> => {
      try {
        const [cases, projects] = await Promise.all([
          apiRequest<unknown[]>('/benchmark/cases'),
          apiRequest<unknown[]>('/projects').catch(() => []),
        ]);
        if (!active) {
          return;
        }
        const benchmarkCase = Array.isArray(cases)
          ? cases.find((item) => (item as { id?: string } | null)?.id === benchmarkCaseIdFromPath) as
            { id?: string; project_id?: string; project_name?: string; name?: string; artifact_id?: string; artifact_id_b?: string } | null
          : null;
        // Полный резолвер из domains/benchmark/lib/benchmarkRoutes.ts — учитывает
        // project_name, case name, artifact-ids как fallback'и (паритет с v1).
        const label = resolveBenchmarkLabProjectLabel(
          benchmarkCase,
          (Array.isArray(projects) ? projects : []) as { id?: string; name?: string }[],
        );
        setBenchmarkLabProjectLabel(label);
      } catch {
        if (!active) return;
        setBenchmarkLabProjectLabel(null);
      }
    };
    void loadBenchmarkCaseProject();
    return () => { active = false; };
  }, [isBenchmarkLabRoute, benchmarkCaseIdFromPath]);

  useEffect(() => {
    if (!isProjectAutonomyRoute || !projectIdFromAutonomyPath) {
      setAutonomyProjectLabel(null);
      return;
    }
    let active = true;
    const loadProjectLabel = async (): Promise<void> => {
      try {
        const projects = await apiRequest<Array<{ id?: string; name?: string }>>('/projects');
        if (!active) return;
        const project = Array.isArray(projects)
          ? projects.find((item) => item?.id === projectIdFromAutonomyPath)
          : null;
        setAutonomyProjectLabel(project?.name || projectIdFromAutonomyPath);
      } catch {
        if (!active) return;
        setAutonomyProjectLabel(projectIdFromAutonomyPath);
      }
    };
    void loadProjectLabel();
    return () => { active = false; };
  }, [isProjectAutonomyRoute, projectIdFromAutonomyPath]);

  useEffect(() => {
    if (!isProjectSettingsRoute || !projectIdFromSettingsPath) {
      setSettingsProjectLabel(null);
      return;
    }
    let active = true;
    const loadProjectLabel = async (): Promise<void> => {
      try {
        const projects = await apiRequest<Array<{ id?: string; name?: string }>>('/projects');
        if (!active) return;
        const project = Array.isArray(projects)
          ? projects.find((item) => item?.id === projectIdFromSettingsPath)
          : null;
        setSettingsProjectLabel(project?.name || projectIdFromSettingsPath);
      } catch {
        if (!active) return;
        setSettingsProjectLabel(projectIdFromSettingsPath);
      }
    };
    void loadProjectLabel();
    return () => { active = false; };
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
    let intervalId: number | null = null;

    const triggerLogoAnimation = (): void => {
      setLogoAnimation('fill');
    };

    const startLoop = (): void => {
      if (motionQuery.matches) {
        setLogoAnimation(null);
        return;
      }
      triggerLogoAnimation();
      intervalId = window.setInterval(triggerLogoAnimation, LOGO_GRADIENT_CYCLE_MS);
    };

    const stopLoop = (): void => {
      if (intervalId !== null) {
        window.clearInterval(intervalId);
        intervalId = null;
      }
    };

    const handleMotionPreferenceChange = (): void => {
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
  }, [user]);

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
              <div className={`brand-mark ${logoAnimation ? `logo-anim-${logoAnimation}` : ''}`}>{t('brand.logoFallback')}</div>
              {!collapsed && (
                <div>
                  <Text strong>{t('brand.name')}</Text>
                  <div className="muted">{t('brand.tagline')}</div>
                </div>
              )}
            </button>
          </div>
          <Menu
            mode="inline"
            selectedKeys={[selectedKey]}
            items={navItems as unknown as MenuProps['items']}
            onClick={({ key }) => navigate(key)}
            inlineCollapsed={collapsed}
          />
          <Menu
            mode="inline"
            selectedKeys={[selectedKey]}
            items={bottomNavItems as unknown as MenuProps['items']}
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
                    void logout();
                  } else if (key === 'toggle-theme') {
                    toggleMode();
                  } else if (key === 'version') {
                    setVersionModalOpen(true);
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
                aria-label={collapsed ? t('shell.expandSidebar') : t('shell.collapseSidebar')}
              >
                {collapsed ? <MenuUnfoldOutlined /> : <MenuFoldOutlined />}
              </button>
              <div className="hg-breadcrumbs">
                <button type="button" onClick={() => navigate('/overview')}>{t('brand.name')}</button>
                <span>/</span>
                {isBenchmarkLabRoute ? (
                  <>
                    <button type="button" onClick={() => navigate('/benchmark')}>{t('route.benchmarkLab')}</button>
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
                    <button type="button" onClick={() => navigate('/flows')}>{t('route.flows')}</button>
                    <span>/</span>
                    {flowDebugId ? (
                      <>
                        <button type="button" onClick={() => navigate(`/flows/${flowDebugId}`)}>
                          {flowDebugId}
                        </button>
                        <span>/</span>
                      </>
                    ) : null}
                    <button type="button" onClick={() => navigate(location.pathname + location.search)}>{t('nav.debug')}</button>
                  </>
                ) : isHumanGateRoute ? (
                  <>
                    <button
                      type="button"
                      onClick={() => navigate(runIdFromQuery ? `/run-console?runId=${runIdFromQuery}` : '/run-console')}
                    >
                      {t('route.runConsoleBreadcrumb')}
                    </button>
                    <span>/</span>
                    <button type="button" onClick={() => navigate(location.pathname + location.search)}>
                      {humanGateTitle}
                    </button>
                  </>
                ) : isProjectAutonomyRoute ? (
                  <>
                    <button type="button" onClick={() => navigate('/projects')}>
                      {autonomyProjectLabel || projectIdFromAutonomyPath || t('route.projectFallback')}
                    </button>
                    <span>/</span>
                    <button type="button" onClick={() => navigate(location.pathname + location.search)}>
                      {t('route.autonomyDashboard')}
                    </button>
                  </>
                ) : isProjectSettingsRoute ? (
                  <>
                    <button type="button" onClick={() => navigate('/projects')}>
                      {settingsProjectLabel || projectIdFromSettingsPath || t('route.projectFallback')}
                    </button>
                    <span>/</span>
                    <button type="button" onClick={() => navigate(location.pathname + location.search)}>
                      {t('nav.settings')}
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
      <VersionModal open={versionModalOpen} onClose={() => setVersionModalOpen(false)} />
    </>
  );
}
