import { useEffect, useState, type ReactNode } from 'react';
import { createPortal } from 'react-dom';

/**
 * Перенос frontend/src/components/HeaderBreadcrumbChipsPortal.jsx: портал для breadcrumb
 * chips страницы. Контейнер монтируется AppShell с фиксированным DOM-ID (R9).
 */

const HEADER_BREADCRUMB_CHIPS_ROOT_ID = 'hg-header-breadcrumb-chips-root';

export interface HeaderBreadcrumbChipsPortalProps {
  children?: ReactNode;
}

export function HeaderBreadcrumbChipsPortal({ children }: HeaderBreadcrumbChipsPortalProps): ReactNode {
  const [container, setContainer] = useState<HTMLElement | null>(null);

  useEffect(() => {
    setContainer(document.getElementById(HEADER_BREADCRUMB_CHIPS_ROOT_ID));
  }, []);

  if (!container || !children) {
    return null;
  }

  return createPortal(children, container);
}
