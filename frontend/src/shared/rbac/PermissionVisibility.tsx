import { createContext, useContext, type ReactNode } from 'react';

/** Portals preserve React context even when mounted outside a protected page. */
export const PermissionVisibilityContext = createContext(true);

export function usePermissionVisibility(): boolean {
  return useContext(PermissionVisibilityContext);
}

export function PermissionPortalSurface({ children }: { children: ReactNode }): JSX.Element {
  const visible = usePermissionVisibility();
  return <div style={{ display: visible ? 'contents' : 'none' }} aria-hidden={!visible || undefined}>{children}</div>;
}
