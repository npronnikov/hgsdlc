import type { ReactNode } from 'react';
import { Navigate } from 'react-router-dom';
import { Spin } from 'antd';
import { useAuth, type Role } from '@shared/auth/AuthContext';
import {
  hasAnyRole,
  canUseProductLaunch,
  canUseRunConsole,
  canUseRunList,
  canUseBenchmark,
  canEditProjectSettings,
} from '@shared/rbac/roleModel';

/**
 * Маршрутные guard'ы — порт frontend/src/App.jsx. Поведение сохранено дословно:
 *   loading  → центрированный Spin;
 *   no user  → /login;
 *   no permission → /overview (или /projects для RequireProjectSettings, дословно).
 *
 * 5 guard'ов сверх исходных (RequireProductLaunch/RunConsole/RunList/Benchmark/ProjectSettings)
 * добавлены здесь. Долгосрочно они могут быть упразднены в пользу декларативной таблицы
 * маршрутов {path, roles} (§2.9) — routes.tsx уже использует её для общего потока.
 */

const loadingStyle: React.CSSProperties = {
  minHeight: '100vh',
  display: 'grid',
  placeItems: 'center',
};

export function RequireAuth({ children }: { children: ReactNode }): ReactNode {
  const { user, loading } = useAuth();
  if (loading) {
    return (
      <div style={loadingStyle}>
        <Spin size="large" />
      </div>
    );
  }
  if (!user) {
    return <Navigate to="/login" replace />;
  }
  return children;
}

export function RequireRole({ role, children }: { role: Role; children: ReactNode }): ReactNode {
  const { user } = useAuth();
  if (!hasAnyRole(user, [role])) {
    return <Navigate to="/overview" replace />;
  }
  return children;
}

export function RequireAnyRole({ roles, children }: { roles: Role[]; children: ReactNode }): ReactNode {
  const { user } = useAuth();
  if (!hasAnyRole(user, roles)) {
    return <Navigate to="/overview" replace />;
  }
  return children;
}

export function RequireProductLaunch({ children }: { children: ReactNode }): ReactNode {
  const { user } = useAuth();
  if (!canUseProductLaunch(user)) {
    return <Navigate to="/overview" replace />;
  }
  return children;
}

export function RequireRunConsole({ children }: { children: ReactNode }): ReactNode {
  const { user } = useAuth();
  if (!canUseRunConsole(user)) {
    return <Navigate to="/overview" replace />;
  }
  return children;
}

export function RequireRunList({ children }: { children: ReactNode }): ReactNode {
  const { user } = useAuth();
  if (!canUseRunList(user)) {
    return <Navigate to="/overview" replace />;
  }
  return children;
}

export function RequireBenchmark({ children }: { children: ReactNode }): ReactNode {
  const { user } = useAuth();
  if (!canUseBenchmark(user)) {
    return <Navigate to="/overview" replace />;
  }
  return children;
}

export function RequireProjectSettings({ children }: { children: ReactNode }): ReactNode {
  const { user } = useAuth();
  if (!canEditProjectSettings(user)) {
    return <Navigate to="/projects" replace />;
  }
  return children;
}
