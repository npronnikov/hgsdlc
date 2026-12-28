import { useCallback, useRef, type ReactNode, type SyntheticEvent } from 'react';
import { Navigate } from 'react-router-dom';
import { ConfigProvider, Spin } from 'antd';
import { useAuth } from '@shared/auth/AuthContext';
import type { PermissionKey } from '@shared/auth/types';
import { AccessDenied } from './AccessDenied';
import { hasPermission, landingPath } from './roleModel';
import { PermissionVisibilityContext, usePermissionVisibility } from './PermissionVisibility';
import { PermissionModalProvider } from './PermissionModal';

export function RequireAuth({ children }: { children: ReactNode }): ReactNode {
  const { user, loading } = useAuth();
  if (loading) return <div style={{ minHeight: '100vh', display: 'grid', placeItems: 'center' }}><Spin size="large" /></div>;
  if (!user) return <Navigate to="/login" replace />;
  return children;
}

export function RequirePermission({ permission, children }: { permission: PermissionKey; children: ReactNode }): ReactNode {
  const { user } = useAuth();
  // Ключ — актёр (id/username), НЕ токен: access-токен ротируется каждые ~4 минуты
  // в SSO-режиме, и key с токеном перемонтировал бы всё поддерево, теряя
  // несохранённые правки редакторов. Смена пользователя ключ всё равно меняет.
  const userId = typeof user?.id === 'string' ? user.id : undefined;
  const actorKey = userId || user?.username || '';
  const parentVisible = usePermissionVisibility();
  const { componentDisabled } = ConfigProvider.useConfig();
  const granted = parentVisible && hasPermission(user, permission);
  const popupContainer = useRef<HTMLDivElement>(null);
  const getPopupContainer = useCallback(() => popupContainer.current!, []);
  const blockDeniedEvent = (event: SyntheticEvent) => {
    if (!granted) { event.preventDefault(); event.stopPropagation(); }
  };
  const retained = useRef({ actorKey, granted: false });
  if (retained.current.actorKey !== actorKey) retained.current = { actorKey, granted: false };
  if (granted) retained.current.granted = true;
  return <>
    {retained.current.granted && <PermissionVisibilityContext.Provider value={granted}>
      <div key={actorKey} ref={popupContainer} style={{ display: granted ? 'contents' : 'none' }}
        aria-hidden={!granted || undefined} onClickCapture={blockDeniedEvent} onSubmitCapture={blockDeniedEvent} onKeyDownCapture={blockDeniedEvent}>
        <ConfigProvider getPopupContainer={getPopupContainer} componentDisabled={!granted || Boolean(componentDisabled)}>
          <PermissionModalProvider>{children}</PermissionModalProvider>
        </ConfigProvider>
      </div>
    </PermissionVisibilityContext.Provider>}
    {!granted && <AccessDenied />}
  </>;
}

export function RequireRunLaunch({ children }: { children: ReactNode }): ReactNode {
  const { user } = useAuth();
  const permission = hasPermission(user, 'run_console') ? 'run_console' : 'product_launch';
  return <RequirePermission permission={permission}>{children}</RequirePermission>;
}

export function RequireRunConsole({ children }: { children: ReactNode }): ReactNode {
  return <RequirePermission permission="run_console">{children}</RequirePermission>;
}

export function RequireRunList({ children }: { children: ReactNode }): ReactNode {
  return <RequirePermission permission="run_list">{children}</RequirePermission>;
}

export function RequireBenchmark({ children }: { children: ReactNode }): ReactNode {
  return <RequirePermission permission="benchmark">{children}</RequirePermission>;
}

/** Стартовая страница: аудитор попадает в журнал действий, остальные — в обзор. */
export function LandingRedirect(): ReactNode {
  const { user } = useAuth();
  return <Navigate to={landingPath(user)} replace />;
}
