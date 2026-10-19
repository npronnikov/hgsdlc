import { useEffect, useState, type ReactNode } from 'react';
import { createPortal } from 'react-dom';
import { PermissionPortalSurface } from '@shared/rbac/PermissionVisibility';

/**
 * Перенос frontend/src/components/HeaderActionsPortal.jsx: портал в хедер для кнопок
 * страницы. Контейнер монтируется AppShell с фиксированным DOM-ID (R9: testids и
 * DOM-структура сохранены). 18 строк источника — 1:1.
 */

const HEADER_ACTIONS_ROOT_ID = 'hg-header-actions-root';

export interface HeaderActionsPortalProps {
  children?: ReactNode;
}

export function HeaderActionsPortal({ children }: HeaderActionsPortalProps): ReactNode {
  const [container, setContainer] = useState<HTMLElement | null>(null);

  useEffect(() => {
    setContainer(document.getElementById(HEADER_ACTIONS_ROOT_ID));
  }, []);

  if (!container || !children) {
    return null;
  }

  return createPortal(<PermissionPortalSurface>{children}</PermissionPortalSurface>, container);
}
