/**
 * ALink — «слово-ссылка» (<a> без href): таб-порядок и активация Enter/Space,
 * чтобы интерактив был доступен с клавиатуры.
 */

import type { ReactNode } from 'react';

export function ALink({ onClick, children }: { onClick: () => void; children: ReactNode }): JSX.Element {
  return (
    <a
      role="button"
      tabIndex={0}
      onClick={onClick}
      onKeyDown={(event) => {
        if (event.key === 'Enter' || event.key === ' ') {
          event.preventDefault();
          onClick();
        }
      }}
    >
      {children}
    </a>
  );
}
