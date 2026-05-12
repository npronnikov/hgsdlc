import React, { useEffect, useState } from 'react';
import { Layout, Menu, Space, Avatar, Typography, Button, Dropdown } from 'antd';
import {
  ApartmentOutlined,
  AuditOutlined,
  DeploymentUnitOutlined,
  ExperimentOutlined,
  GithubOutlined,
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
} from '@ant-design/icons';
import { Outlet, useLocation, useNavigate } from 'react-router-dom';
import { useAuth } from '../auth/AuthContext.jsx';
import { useThemeMode } from '../theme/ThemeContext.jsx';
import { apiRequest } from '../api/request.js';

const { Header, Sider, Content } = Layout;
const { Text } = Typography;

function buildNavItems(userRoles) {
  const isProductOwnerOnly = userRoles.includes('PRODUCT_OWNER') && !userRoles.includes('ADMIN');
  return [
    { key: '/projects', icon: <ProjectOutlined />, label: 'Projects' },
    { key: '/flows', icon: <ApartmentOutlined />, label: 'Flows' },
    { key: '/rules', icon: <AuditOutlined />, label: 'Rules' },
    { key: '/skills', icon: <RobotOutlined />, label: 'Skills' },
    { key: '/benchmark', icon: <ExperimentOutlined />, label: 'Benchmark' },
    { key: '/requests', icon: <GithubOutlined />, label: 'Requests' },
    { key: isProductOwnerOnly ? '/product-pipeline' : '/run-launch', icon: <PlayCircleOutlined />, label: 'Run Launch' },
    { key: '/run-console', icon: <DeploymentUnitOutlined />, label: 'Runs' },
  ];
}

const NAV_ITEM_ALLOWED_ROLES = {
  '/rules': ['ADMIN', 'FLOW_CONFIGURATOR', 'TECH_APPROVER'],
  '/skills': ['ADMIN', 'FLOW_CONFIGURATOR', 'TECH_APPROVER'],
  '/requests': ['ADMIN', 'FLOW_CONFIGURATOR', 'TECH_APPROVER'],
};

const routeMeta = {
  '/overview': { title: 'Overview', menuKey: '/overview' },
  '/projects': { title: 'Projects', menuKey: '/projects' },
  '/flows': { title: 'Flows', menuKey: '/flows' },
  '/flow-editor': { title: 'Flow Editor', menuKey: '/flows' },
  '/rules': { title: 'Rules', menuKey: '/rules' },
  '/rule-editor': { title: 'Rule Editor', menuKey: '/rules' },
  '/skills': { title: 'Skills', menuKey: '/skills' },
  '/skill-editor': { title: 'Skill Editor', menuKey: '/skills' },
  '/benchmark': { title: 'Benchmark', menuKey: '/benchmark' },
  '/benchmark/lab': { title: 'Benchmark', menuKey: '/benchmark' },
  '/requests': { title: 'Requests', menuKey: '/requests' },
  '/product-pipeline': { title: 'Idea to Dev', menuKey: '/product-pipeline' },
  '/run-launch': { title: 'Run Launch', menuKey: '/run-launch' },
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
  '/delta-summary': { title: 'Delta Summary', menuKey: '/run-console' },
  '/users': { title: 'Users', menuKey: '/users' },
  '/flow-debug': { title: 'Debug', menuKey: '/flows' },
};

function resolveBenchmarkCaseLabel(benchmarkCase) {
  const name = String(benchmarkCase?.name || '').trim();
  if (name) {
    return name;
  }
  const artifactA = String(benchmarkCase?.artifact_id || '').trim();
  const artifactB = String(benchmarkCase?.artifact_id_b || '').trim();
  return `${artifactA || 'Artifact A'} vs ${artifactB || 'Control'}`;
}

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

export default function AppShell() {
  const location = useLocation();
  const navigate = useNavigate();
  const { user, logout } = useAuth();
  const { isDark, toggleMode } = useThemeMode();
  const [collapsed, setCollapsed] = useState(true);
  const [benchmarkLabCaseName, setBenchmarkLabCaseName] = useState(null);
  const userRoles = user?.roles || [];
  const navItems = buildNavItems(userRoles).filter((item) => {
    const allowedRoles = NAV_ITEM_ALLOWED_ROLES[item.key];
    if (!allowedRoles) return true;
    return allowedRoles.some((role) => userRoles.includes(role));
  });
  const ruleIdFromPath = location.pathname.startsWith('/rules/') ? location.pathname.split('/')[2] : null;
  const skillIdFromPath = location.pathname.startsWith('/skills/') ? location.pathname.split('/')[2] : null;
  const flowIdFromPath = location.pathname.startsWith('/flows/') ? location.pathname.split('/')[2] : null;
  const benchmarkPathParts = location.pathname.startsWith('/benchmark/') ? location.pathname.split('/') : [];
  const isBenchmarkLabRoute = benchmarkPathParts[2] === 'lab';
  const benchmarkCaseIdFromPath = isBenchmarkLabRoute ? benchmarkPathParts[3] : null;
  const isRuleEditorRoute = location.pathname.startsWith('/rules/');
  const isSkillEditorRoute = location.pathname.startsWith('/skills/');
  const isFlowEditorRoute = location.pathname.startsWith('/flows/');
  const isHumanGateRoute = ['/human-gate', '/gate-approval', '/gate-input'].includes(location.pathname);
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
    || (isRuleEditorRoute ? { title: 'Rules', menuKey: '/rules' } : null)
    || (isSkillEditorRoute ? { title: 'Skills', menuKey: '/skills' } : null)
    || (isFlowEditorRoute ? { title: 'Flows', menuKey: '/flows' } : null)
    || { title: 'Overview', menuKey: '/overview' };
  const selectedKey = meta.menuKey;
  const title = meta.title;
  const initials = user?.username ? user.username.slice(0, 2).toUpperCase() : 'HG';
  const showRuleIdCrumb = isRuleEditorRoute && ruleIdFromPath && ruleIdFromPath !== 'create';
  const showSkillIdCrumb = isSkillEditorRoute && skillIdFromPath && skillIdFromPath !== 'create';
  const showFlowIdCrumb = isFlowEditorRoute && flowIdFromPath && flowIdFromPath !== 'create';
  const displayName = user?.username || 'User';
  const bottomNavItems = [
    { key: '/settings', icon: <SettingOutlined />, label: 'Settings' },
    ...(userRoles.includes('ADMIN') ? [{ key: '/users', icon: <TeamOutlined />, label: 'Users' }] : []),
  ];
  const userMenuItems = [
    { key: 'logout', icon: <LogoutOutlined />, label: 'Logout' },
  ];

  useEffect(() => {
    if (!isBenchmarkLabRoute || !benchmarkCaseIdFromPath) {
      setBenchmarkLabCaseName(null);
      return;
    }
    let active = true;
    const loadBenchmarkCaseName = async () => {
      try {
        const cases = await apiRequest('/benchmark/cases');
        if (!active) {
          return;
        }
        const benchmarkCase = Array.isArray(cases)
          ? cases.find((item) => item?.id === benchmarkCaseIdFromPath)
          : null;
        setBenchmarkLabCaseName(benchmarkCase ? resolveBenchmarkCaseLabel(benchmarkCase) : null);
      } catch (_) {
        if (!active) {
          return;
        }
        setBenchmarkLabCaseName(null);
      }
    };
    loadBenchmarkCaseName();
    return () => {
      active = false;
    };
  }, [isBenchmarkLabRoute, benchmarkCaseIdFromPath]);

  return (
    <Layout className="hg-layout">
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
            <div className="brand-mark">HG</div>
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
            trigger={['hover']}
            menu={{
              items: userMenuItems,
              onClick: ({ key }) => {
                if (key === 'logout') {
                  logout();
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
                    <button type="button" onClick={() => navigate('/benchmark')}>Benchmark</button>
                    <span>/</span>
                    <button type="button" onClick={() => navigate(location.pathname)}>Lab</button>
                    {benchmarkLabCaseName ? (
                      <>
                        <span>/</span>
                        <button type="button" onClick={() => navigate(location.pathname)}>
                          {benchmarkLabCaseName}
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
              ) : (
                <>
                  <button type="button" onClick={() => navigate(selectedKey)}>{title}</button>
                  {showRuleIdCrumb && (
                    <>
                      <span>/</span>
                      <button type="button" onClick={() => navigate(location.pathname)}>{ruleIdFromPath}</button>
                    </>
                  )}
                  {showSkillIdCrumb && (
                    <>
                      <span>/</span>
                      <button type="button" onClick={() => navigate(location.pathname)}>{skillIdFromPath}</button>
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
            <span className="hg-header-vdivider" aria-hidden="true" />
            <span className="theme-toggle-wrap theme-toggle-wrap-header">
              <Button
                type="text"
                shape="circle"
                className="theme-toggle-btn"
                icon={isDark ? <SunOutlined /> : <MoonOutlined />}
                onClick={toggleMode}
                aria-label={isDark ? 'Switch to light theme' : 'Switch to dark theme'}
                title={isDark ? 'Switch to light theme' : 'Switch to dark theme'}
              />
            </span>
          </div>
        </Header>
        <Content className="hg-content">
          <Outlet />
        </Content>
      </Layout>
    </Layout>
  );
}
