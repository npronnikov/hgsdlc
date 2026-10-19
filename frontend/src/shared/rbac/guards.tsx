import { useCallback, useRef, type ReactNode, type SyntheticEvent } from 'react';
import { Navigate } from 'react-router-dom';
import { ConfigProvider, Spin } from 'antd';
import { useAuth } from '@shared/auth/AuthContext';
import type { PermissionKey } from '@shared/auth/types';
import { AccessDenied } from './AccessDenied';
import { hasPermission } from './roleModel';
import { PermissionVisibilityContext, usePermissionVisibility } from './PermissionVisibility';
import { PermissionModalProvider } from './PermissionModal';

export function RequireAuth({ children }: { children: ReactNode }): ReactNode {
  const { user, loading } = useAuth();
  if (loading) return <div style={{ minHeight: '100vh', display: 'grid', placeItems: 'center' }}><Spin size="large" /></div>;
  if (!user) return <Navigate to="/login" replace />;
  return children;
}

export function RequirePermission({ permission, children }: { permission: PermissionKey; children: ReactNode }): ReactNode {
  const { user, token } = useAuth();
  const actorKey = `${token || ''}:${user?.id || user?.username || ''}`;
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

export function RequireProductLaunch({ children }: { children: ReactNode }): ReactNode {
  return <RequirePermission permission="product_launch">{children}</RequirePermission>;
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

export function RequireProjectSettings({ children }: { children: ReactNode }): ReactNode {
  return <RequirePermission permission="project_settings_edit">{children}</RequirePermission>;
}
