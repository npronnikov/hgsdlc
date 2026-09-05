import type { ReactNode } from 'react';
import { Navigate } from 'react-router-dom';
import { Spin } from 'antd';
import { useAuth, type Role } from '@shared/auth/AuthContext';
import { AccessDenied } from '@shared/rbac/AccessDenied';
import {
  hasAnyRole,
  canUseProductLaunch,
  canUseRunConsole,
  canUseRunList,
  canUseBenchmark,
  canEditProjectSettings,
  projectSettingsDenialRoles,
  BENCHMARK_ROLES,
  PRODUCT_LAUNCH_ROLES,
  RUN_CONSOLE_ROLES,
  RUN_LIST_ROLES,
} from '@shared/rbac/roleModel';

/**
 * Маршрутные guard'ы — порт frontend/src/App.jsx.
 *   loading  → центрированный Spin;
 *   no user  → /login;
 *   no permission → экран AccessDenied.
 *
 * Раньше отказ по правам делал молчаливый redirect на /overview (для RequireProjectSettings —
 * на /projects). Это было неотличимо от бага: пользователь кликал по элементу, который ему
 * показали, и без объяснений оказывался на другой странице. Теперь отказ виден и назван.
 * Скрывать недоступное нужно на уровне навигации и списков, а не редиректом из детали.
 *
 * Списки ролей для сообщения об отказе берутся из roleModel — рядом с предикатами,
 * которыми guard'ы и гейтят. Хардкодить их здесь нельзя: разъедутся с правилом.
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
    return <AccessDenied requiredRoles={[role]} />;
  }
  return children;
}

export function RequireAnyRole({ roles, children }: { roles: Role[]; children: ReactNode }): ReactNode {
  const { user } = useAuth();
  if (!hasAnyRole(user, roles)) {
    return <AccessDenied requiredRoles={roles} />;
  }
  return children;
}

export function RequireProductLaunch({ children }: { children: ReactNode }): ReactNode {
  const { user } = useAuth();
  if (!canUseProductLaunch(user)) {
    return <AccessDenied requiredRoles={PRODUCT_LAUNCH_ROLES} />;
  }
  return children;
}

export function RequireRunConsole({ children }: { children: ReactNode }): ReactNode {
  const { user } = useAuth();
  if (!canUseRunConsole(user)) {
    return <AccessDenied requiredRoles={RUN_CONSOLE_ROLES} />;
  }
  return children;
}

export function RequireRunList({ children }: { children: ReactNode }): ReactNode {
  const { user } = useAuth();
  if (!canUseRunList(user)) {
    return <AccessDenied requiredRoles={RUN_LIST_ROLES} />;
  }
  return children;
}

export function RequireBenchmark({ children }: { children: ReactNode }): ReactNode {
  const { user } = useAuth();
  if (!canUseBenchmark(user)) {
    return <AccessDenied requiredRoles={BENCHMARK_ROLES} />;
  }
  return children;
}

export function RequireProjectSettings({ children }: { children: ReactNode }): ReactNode {
  const { user } = useAuth();
  if (!canEditProjectSettings(user)) {
    return <AccessDenied requiredRoles={projectSettingsDenialRoles(user)} />;
  }
  return children;
}
