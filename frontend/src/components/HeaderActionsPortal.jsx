import React, { useEffect, useState } from 'react';
import { createPortal } from 'react-dom';

const HEADER_ACTIONS_ROOT_ID = 'hg-header-actions-root';

export default function HeaderActionsPortal({ children }) {
  const [container, setContainer] = useState(null);

  useEffect(() => {
    setContainer(document.getElementById(HEADER_ACTIONS_ROOT_ID));
  }, []);

  if (!container || !children) {
    return null;
  }

  return createPortal(children, container);
}
