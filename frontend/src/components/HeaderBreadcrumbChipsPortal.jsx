import React, { useEffect, useState } from 'react';
import { createPortal } from 'react-dom';

const HEADER_BREADCRUMB_CHIPS_ROOT_ID = 'hg-header-breadcrumb-chips-root';

export default function HeaderBreadcrumbChipsPortal({ children }) {
  const [container, setContainer] = useState(null);

  useEffect(() => {
    setContainer(document.getElementById(HEADER_BREADCRUMB_CHIPS_ROOT_ID));
  }, []);

  if (!container || !children) {
    return null;
  }

  return createPortal(children, container);
}
