import { Suspense, useEffect, useRef, useState, type MutableRefObject, type ReactNode } from 'react';
import { Alert, Button, Layout, Menu, Space, Avatar, Typography, Dropdown, Spin, type MenuProps } from 'antd';
import {
  ApartmentOutlined,
  AlignLeftOutlined,
  AppstoreOutlined,
  AuditOutlined,
  BarChartOutlined,
  CalendarOutlined,
  DeploymentUnitOutlined,
  ExperimentOutlined,
  GithubOutlined,
  GlobalOutlined,
  InfoCircleOutlined,
  MenuFoldOutlined,
  MenuUnfoldOutlined,
  MoonOutlined,
  LogoutOutlined,
  PlayCircleOutlined,
  RobotOutlined,
  SettingOutlined,
  SunOutlined,
  TeamOutlined,
  UserSwitchOutlined,
} from '@ant-design/icons';
import { Link, Navigate, Outlet, useLocation, useMatch } from 'react-router-dom';
import { useTranslation } from 'react-i18next';
import {
  apiRequest,
  followMenuLinkOnEnter,
  consumeJustLoggedIn,
  canManageUsers,
  canUseBenchmark,
  canUseProductLaunch,
  canUseRunList,
  canUseRunConsole,
  canViewCatalog,
  canViewPublicationQueue,
  canViewUserActivity,
  getCurrentLocale,
  isAuditor,
  setLocale,
  useAuth,
  useThemeMode,
  type PermissionHaver,
} from '@shared/index';
import { AssistantOverlay } from '@domains/assistant';
import { hasCompletePermissions } from '@shared/auth/types';
import { RunViewContext, useRunViewPreference } from '@shared/lib/runView';
import { getGateReturnDestination } from '@shared/lib/runRoutes';
import { routeMeta } from './routeMeta';
import { VersionModal } from './versionModal';

const { Header, Sider, Content } = Layout;
const { Text } = Typography;

export interface ShellOutletContext {
  confirmLogout: MutableRefObject<((logout: () => Promise<void>) => void) | null>;
}

interface NavItem {
  key: string;
  icon: ReactNode;
  label: string;
}

// AntD stretches anchor hit areas across each menu item, including its icon.
function linkNavItem(item: NavItem) {
  return { ...item, onClick: followMenuLinkOnEnter, label: <Link to={item.key}>{item.label}</Link> };
}

interface NavGroup {
  key: string;
  type: 'group';
  label: string;
  children: NavItem[];
}

interface NavT {
  (key: string, options?: Record<string, unknown>): string;
}

export function buildNavItems(user: PermissionHaver, t: NavT): NavGroup[] {
  const execution: NavItem[] = [];
  if (canUseRunConsole(user) || canUseProductLaunch(user)) {
    execution.push({ key: '/run-launch', icon: <PlayCircleOutlined />, label: t('nav.runLaunch') });
  }
  if (canUseRunList(user)) {
    execution.push({ key: '/run-console', icon: <DeploymentUnitOutlined />, label: t('nav.runs') });
  }
  if (canUseRunConsole(user)) {
    execution.push({ key: '/schedule', icon: <CalendarOutlined />, label: t('nav.scheduleRun') });
  }
  if (canUseBenchmark(user)) {
    execution.push({ key: '/benchmark', icon: <ExperimentOutlined />, label: t('nav.benchmark') });
  }
  // Журнал действий — только администратору и аудитору; остальным он закрыт и в меню, и маршрутом
  const journal: NavItem = { key: '/user-activity', icon: <AuditOutlined />, label: t('nav.userActivity') };
  // Аудитору открыты только журнал и вход: остальные разделы закрывает и меню, и API
  const management: NavItem[] = isAuditor(user) ? [journal] : [
    { key: '/projects', icon: <AppstoreOutlined />, label: t('nav.projects') },
    { key: '/analytics', icon: <BarChartOutlined />, label: t('nav.analytics') },
    ...(canViewUserActivity(user) ? [journal] : []),
  ];
  const catalog: NavItem[] = [];
  // Пункты каталога показываем только тем, кто может открыть карточку: иначе пользователь
  // кликает по видимому пункту и упирается в отказ по правам.
  if (canViewCatalog(user)) {
    catalog.push(
      { key: '/flows', icon: <ApartmentOutlined />, label: t('nav.flows') },
      { key: '/skills', icon: <RobotOutlined />, label: t('nav.skills') },
      { key: '/subagents', icon: <UserSwitchOutlined />, label: t('nav.subagents') },
    );
  }
  if (canViewPublicationQueue(user)) {
    catalog.push({ key: '/requests', icon: <GithubOutlined />, label: t('nav.catalogRequests') });
  }
  return [
    ...(execution.length > 0 ? [{ key: 'execution', type: 'group' as const, label: t('navGroups.execution'), children: execution }] : []),
    { key: 'management', type: 'group', label: t('navGroups.management'), children: management },
    ...(catalog.length > 0 ? [{ key: 'catalog', type: 'group' as const, label: t('navGroups.catalog'), children: catalog }] : []),
  ];
}

const LOGO_GRADIENT_CYCLE_MS = 42000;
const LOGO_GRADIENT_RESET_MS = 41900;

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
  const clarificationRoute = useMatch('/gate-clarification');
  const confirmLogout: ShellOutletContext['confirmLogout'] = useRef(null);
  const { user, logout, refreshUser, permissionsLoading, permissionsError } = useAuth();
  const showRunView = canUseRunConsole(user);
  const runView = useRunViewPreference(user?.username, showRunView);
  const { isDark, toggleMode } = useThemeMode();
  const { t } = useTranslation();
  const [collapsed, setCollapsed] = useState(true);
  const [profileOpen, setProfileOpen] = useState(false);
  const profileButton = useRef<HTMLButtonElement>(null);

  useEffect(() => {
    // Cancel pending menu focus on Escape, and leave the editor focused on hover.
    if (!profileOpen || document.activeElement !== profileButton.current) return;
    const frame = requestAnimationFrame(() => {
      document.querySelector<HTMLElement>('#profile-actions [role="menuitem"]')?.focus();
    });
    return () => cancelAnimationFrame(frame);
  }, [profileOpen]);
  const [settingsProjectLabel, setSettingsProjectLabel] = useState<string | null>(null);
  const [benchmarkRunContext, setBenchmarkRunContext] = useState<{
    runId: string; benchmarkId: string | null; caseOrdinal: number | null;
  } | null>(null);
  const [logoAnimation, setLogoAnimation] = useState<'fill' | null>(null);
  const [entering, setEntering] = useState<boolean>(() => consumeJustLoggedIn());
  const [versionModalOpen, setVersionModalOpen] = useState(false);

  const navItems = buildNavItems(user, t);
  const skillIdFromPath = location.pathname.startsWith('/skills/') ? location.pathname.split('/')[2] : null;
  const subagentIdFromPath = location.pathname.startsWith('/subagents/') ? location.pathname.split('/')[2] : null;
  const flowIdFromPath = location.pathname.startsWith('/flows/') ? location.pathname.split('/')[2] : null;
  const isSkillEditorRoute = location.pathname.startsWith('/skills/');
  const isSubagentEditorRoute = location.pathname.startsWith('/subagents/');
  const isFlowEditorRoute = location.pathname.startsWith('/flows/');
  const isHumanGateRoute = ['/human-gate', '/gate-approval', '/gate-input', '/gate-clarification'].includes(location.pathname);
  const isProjectSettingsRoute = /^\/projects\/[^/]+\/settings$/.test(location.pathname);
  const projectIdFromSettingsPath = isProjectSettingsRoute ? location.pathname.split('/')[2] : null;
  const isBenchmarkRoute = location.pathname === '/benchmark' || location.pathname.startsWith('/benchmark/');
  const isBenchmarkWizardRoute = location.pathname === '/benchmark/new';
  const isBenchmarkDefinitionRoute = /^\/benchmark\/[^/]+$/.test(location.pathname) && !isBenchmarkWizardRoute;
  const isBenchmarkRunRoute = /^\/benchmark\/runs\/[^/]+$/.test(location.pathname);
  const benchmarkCaseMatch = /^\/benchmark\/runs\/([^/]+)\/cases\/([^/]+)$/.exec(location.pathname);
  const benchmarkDefinitionId = isBenchmarkDefinitionRoute ? location.pathname.split('/').at(-1) : null;
  const benchmarkRunId = isBenchmarkRunRoute ? location.pathname.split('/').at(-1) : benchmarkCaseMatch?.[1];
  const benchmarkCaseId = benchmarkCaseMatch?.[2];
  const searchParams = new URLSearchParams(location.search || '');
  const isFlowDebugRoute = location.pathname === '/flow-debug';
  const flowDebugId = isFlowDebugRoute ? (searchParams.get('flowId') || '').split('@')[0] : null;
  const runIdFromQuery = searchParams.get('runId');
  const isRunConsoleRoute = location.pathname === '/run-console';
  const gateKindFromQuery = (searchParams.get('gateKind') || '').toLowerCase();
  const gateReturn = getGateReturnDestination(user, runIdFromQuery, searchParams.get('returnTo'));
  const humanGateTitles: Record<string, string> = {
    ai_clarification: 'clarification.title',
    human_approval: 'route.humanApprovalGate',
    human_input: 'route.humanInputGate',
    '/gate-clarification': 'clarification.title',
    '/gate-approval': 'route.humanApprovalGate',
    '/gate-input': 'route.humanInputGate',
  };
  const humanGateTitle = t(humanGateTitles[gateKindFromQuery] ?? humanGateTitles[location.pathname] ?? 'route.humanGate');
  const meta = routeMeta[location.pathname]
    || (isProjectSettingsRoute ? { title: 'route.projectSettings', menuKey: '/projects' } : null)
    || (isBenchmarkRoute ? { title: 'route.benchmark', menuKey: '/benchmark' } : null)
    || (isSkillEditorRoute ? { title: 'route.skills', menuKey: '/skills' } : null)
    || (isSubagentEditorRoute ? { title: 'route.subagents', menuKey: '/subagents' } : null)
    || (isFlowEditorRoute ? { title: 'route.flows', menuKey: '/flows' } : null)
    || { title: 'route.overview', menuKey: '/overview' };
  const selectedKey = isHumanGateRoute ? gateReturn.pathname : meta.menuKey;
  const title = t(meta.title);
  const initials = user?.username ? user.username.slice(0, 2).toUpperCase() : t('brand.logoFallback');
  const showSkillIdCrumb = isSkillEditorRoute && skillIdFromPath && skillIdFromPath !== 'create';
  const showSubagentIdCrumb = isSubagentEditorRoute && subagentIdFromPath && subagentIdFromPath !== 'create';
  const showFlowIdCrumb = isFlowEditorRoute && flowIdFromPath && flowIdFromPath !== 'create';
  const displayName = user?.username || t('user.fallbackName');
  const auditorOnly = isAuditor(user);
  const bottomNavItems: NavItem[] = [
    ...(auditorOnly ? [] : [{ key: '/settings', icon: <SettingOutlined />, label: t('nav.settings') }]),
    ...(canManageUsers(user) ? [{ key: '/users', icon: <TeamOutlined />, label: t('nav.users') }] : []),
  ];
  const currentLocale = getCurrentLocale();
  const userMenuItems: MenuProps['items'] = [
    {
      key: 'toggle-theme',
      icon: isDark ? <SunOutlined /> : <MoonOutlined />,
      label: isDark ? t('theme.toggleToLight') : t('theme.toggleToDark'),
    },
    {
      key: 'language',
      icon: <GlobalOutlined />,
      label: t('language.menuLabel'),
      children: [
        { key: 'language-ru', label: t('language.ruFull') },
        { key: 'language-en', label: t('language.enFull') },
      ],
    },
    ...(showRunView ? [{
      key: 'toggle-run-view',
      icon: runView.mode === 'simple' ? <ApartmentOutlined /> : <AlignLeftOutlined />,
      label: <span data-testid="toggle-run-view">{t(runView.mode === 'simple' ? 'runView.classic' : 'runView.simple')}</span>,
    }] : []),
    { key: 'logout', icon: <LogoutOutlined />, label: t('user.menu.logout') },
    { key: 'divider', type: 'divider' },
    { key: 'version', icon: <InfoCircleOutlined />, label: t('user.menu.version') },
  ];

  useEffect(() => {
    if (!entering) return undefined;
    const t = setTimeout(() => setEntering(false), 500);
    return () => clearTimeout(t);
  }, [entering]);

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
    if (!benchmarkRunId) {
      setBenchmarkRunContext(null);
      return;
    }
    let active = true;
    const loadRunContext = async (): Promise<void> => {
      try {
        const run = await apiRequest<{ benchmarkId?: string; cases?: Array<{ id: string; ordinal: number }> }>(
          `/benchmark/runs/${encodeURIComponent(benchmarkRunId)}`,
        );
        if (!active) return;
        setBenchmarkRunContext({ runId: benchmarkRunId, benchmarkId: run?.benchmarkId || null,
          caseOrdinal: run?.cases?.find((item) => item.id === benchmarkCaseId)?.ordinal ?? null });
      } catch {
        if (!active) return;
        setBenchmarkRunContext({ runId: benchmarkRunId, benchmarkId: null, caseOrdinal: null });
      }
    };
    void loadRunContext();
    return () => { active = false; };
  }, [benchmarkRunId, benchmarkCaseId]);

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

  const content = (
    <Content className="hg-content">
      {(!hasCompletePermissions(user?.permissions) || permissionsLoading || permissionsError) && <Alert type={permissionsLoading ? 'info' : 'error'} showIcon message={permissionsError || t('auth.permissionsUnavailable')}
        action={<Button loading={permissionsLoading} onClick={() => void refreshUser()}>{t('common.retry')}</Button>} />}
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
        <RunViewContext.Provider value={runView.mode}>
          {auditorOnly && !location.pathname.startsWith('/user-activity')
            ? <Navigate to="/user-activity" replace />
            : <Outlet key={user?.username} context={{ confirmLogout } satisfies ShellOutletContext} />}
        </RunViewContext.Provider>
      </Suspense>
    </Content>
  );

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
            <Link
              className="sider-brand-link"
              to="/overview"
            >
              <div className={`brand-mark ${logoAnimation ? `logo-anim-${logoAnimation}` : ''}`}>{t('brand.logoFallback')}</div>
              {!collapsed && (
                <div>
                  <Text strong>{t('brand.name')}</Text>
                  <div className="muted">{t('brand.tagline')}</div>
                </div>
              )}
            </Link>
          </div>
          <Menu
            mode="inline"
            selectedKeys={[selectedKey]}
            items={navItems.map((group) => ({ ...group, children: group.children.map(linkNavItem) }))}
            inlineCollapsed={collapsed}
          />
          <Menu
            mode="inline"
            selectedKeys={[selectedKey]}
            items={bottomNavItems.map(linkNavItem)}
            inlineCollapsed={collapsed}
            className="hg-sider-bottom-menu"
          />
          <div className={`sider-controls ${collapsed ? 'is-collapsed' : ''}`}>
            <Dropdown
              onOpenChange={setProfileOpen}
              trigger={['hover', 'click']}
              menu={{
                id: 'profile-actions',
                items: userMenuItems,
                selectable: true,
                selectedKeys: [`language-${currentLocale}`],
                onClick: ({ key }) => {
                  if (key === 'language-ru' || key === 'language-en') {
                    void setLocale(key === 'language-ru' ? 'ru' : 'en');
                  } else if (key === 'toggle-run-view') {
                    runView.toggle();
                  } else if (key === 'logout') {
                    if (confirmLogout.current) confirmLogout.current(logout);
                    else void logout();
                  } else if (key === 'toggle-theme') {
                    toggleMode();
                  } else if (key === 'version') {
                    setVersionModalOpen(true);
                  }
                },
              }}
            >
              <button ref={profileButton} type="button" aria-label={displayName} aria-haspopup="menu"
                aria-expanded={profileOpen} data-testid="profile-menu"
                className={`profile-menu-trigger ${collapsed ? 'is-collapsed' : ''}`}>
                <Avatar size={24} style={{ backgroundColor: '#4f46e5', flexShrink: 0 }}>{initials}</Avatar>
                {!collapsed && <span>{displayName}</span>}
              </button>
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
              <div className={location.pathname === '/first-run-setup' ? 'hg-breadcrumbs first-run-brand-only' : 'hg-breadcrumbs'}>
                <Link to="/overview">{t('brand.name')}</Link>
                <span>/</span>
                {isFlowDebugRoute ? (
                  <>
                    <Link to="/flows">{t('route.flows')}</Link>
                    <span>/</span>
                    {flowDebugId ? (
                      <>
                        <Link to={`/flows/${flowDebugId}`}>
                          {flowDebugId}
                        </Link>
                        <span>/</span>
                      </>
                    ) : null}
                    <Link to={location.pathname + location.search}>{t('nav.debug')}</Link>
                  </>
                ) : isHumanGateRoute ? (
                  <>
                    <Link to={gateReturn.path}>
                      {t(gateReturn.pathname === '/gates-inbox' ? 'route.gatesInbox' : 'route.runConsoleBreadcrumb')}
                    </Link>
                    <span>/</span>
                    <Link to={location.pathname + location.search}>
                      {humanGateTitle}
                    </Link>
                  </>
                ) : isProjectSettingsRoute ? (
                  <>
                    <Link to="/projects">
                      {settingsProjectLabel || projectIdFromSettingsPath || t('route.projectFallback')}
                    </Link>
                    <span>/</span>
                    <Link to={location.pathname + location.search}>
                      {t('nav.settings')}
                    </Link>
                  </>
                ) : (
                  <>
                    <Link to={selectedKey}>{title}</Link>
                    {showSkillIdCrumb && (
                      <>
                        <span>/</span>
                        <Link to={location.pathname}>{skillIdFromPath}</Link>
                      </>
                    )}
                    {showSubagentIdCrumb && (
                      <>
                        <span>/</span>
                        <Link to={location.pathname}>{subagentIdFromPath}</Link>
                      </>
                    )}
                    {showFlowIdCrumb && (
                      <>
                        <span>/</span>
                        <Link to={location.pathname}>{flowIdFromPath}</Link>
                      </>
                    )}
                    {isRunConsoleRoute && runIdFromQuery && (
                      <>
                        <span>/</span>
                        <Link to={location.pathname + location.search}>
                          {shortRunId(runIdFromQuery)}
                        </Link>
                      </>
                    )}
                    {isBenchmarkWizardRoute && (
                      <>
                        <span>/</span>
                        <Link to={location.pathname}>
                          {t('route.benchmarkWizard')}
                        </Link>
                      </>
                    )}
                    {benchmarkDefinitionId && (
                      <>
                        <span>/</span>
                        <Link to={location.pathname}>
                          BM-{benchmarkDefinitionId.slice(0, 8).toUpperCase()}
                        </Link>
                      </>
                    )}
                    {benchmarkRunId && (
                      <>
                        {benchmarkRunContext?.runId === benchmarkRunId && benchmarkRunContext.benchmarkId && (
                          <>
                            <span>/</span>
                            <Link to={`/benchmark/${benchmarkRunContext.benchmarkId}`}>
                              BM-{benchmarkRunContext.benchmarkId.slice(0, 8).toUpperCase()}
                            </Link>
                          </>
                        )}
                        <span>/</span>
                        <Link to={`/benchmark/runs/${benchmarkRunId}`}>
                          {t('benchRebuild.run')} BM-{benchmarkRunId.slice(0, 8).toUpperCase()}
                        </Link>
                        {benchmarkCaseId && (
                          <>
                            <span>/</span>
                            <Link to={location.pathname}>
                              {t('benchRebuild.case')} {benchmarkRunContext?.runId === benchmarkRunId
                                ? benchmarkRunContext.caseOrdinal ?? benchmarkCaseId.slice(0, 8)
                                : benchmarkCaseId.slice(0, 8)}
                            </Link>
                          </>
                        )}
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
          {auditorOnly ? content : (
            <AssistantOverlay username={user?.username} hidden={Boolean(clarificationRoute)}>
              {content}
            </AssistantOverlay>
          )}
        </Layout>
      </Layout>
      <VersionModal open={versionModalOpen} onClose={() => setVersionModalOpen(false)} />
    </>
  );
}
