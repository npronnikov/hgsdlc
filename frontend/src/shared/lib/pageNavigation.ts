import type { KeyboardEvent, MouseEvent } from 'react';
import { createPath, resolvePath, useHref, useLocation, useNavigate, type NavigateFunction, type To } from 'react-router-dom';

const INTERACTIVE = 'a,button,input,select,textarea,summary,[contenteditable]:not([contenteditable="false"]),[role="button"],[role="link"],[role="menuitem"],[role="checkbox"],[role="switch"],[role="tab"],[data-navigation-ignore]';

function ownsEvent(event: MouseEvent<HTMLElement>): boolean {
  if (event.defaultPrevented) return false;
  const target = event.target instanceof Element ? event.target : null;
  // React portal events bubble through the component tree, outside the card's DOM.
  if (!target || !event.currentTarget.contains(target)) return false;
  const control = target.closest(INTERACTIVE);
  return !control || control === event.currentTarget;
}

/** Row/card background navigation. Nested controls keep their native behavior. */
export function usePageNavigation(navigateOverride?: NavigateFunction) {
  const navigate = useNavigate();
  const rootHref = useHref('/');
  const { pathname } = useLocation();
  return (to: To) => {
    const href = rootHref.replace(/\/$/, '') + createPath(resolvePath(to, pathname));
    const open = () => window.open(href, '_blank', 'noopener');
    return {
      onClick(event: MouseEvent<HTMLElement>) {
        if (!ownsEvent(event) || event.button !== 0) return;
        if (event.ctrlKey || event.metaKey) {
          event.preventDefault();
          open();
        } else if (!event.shiftKey && !event.altKey) {
          (navigateOverride ?? navigate)(to);
        }
      },
      onAuxClick(event: MouseEvent<HTMLElement>) {
        if (!ownsEvent(event) || event.button !== 1) return;
        event.preventDefault();
        open();
      },
      onMouseDown(event: MouseEvent<HTMLElement>) {
        if (ownsEvent(event) && event.button === 1) event.preventDefault();
      },
    };
  };
}

/** rc-menu initially focuses the menuitem itself rather than its child anchor. */
export function followMenuLinkOnEnter({ domEvent }: {
  domEvent: KeyboardEvent<HTMLElement> | MouseEvent<HTMLElement>;
}) {
  if (domEvent.type !== 'keydown' || !('key' in domEvent) || domEvent.key !== 'Enter') return;
  const target = domEvent.target instanceof Element ? domEvent.target : null;
  if (!target || target.closest('a')) return;
  const item = target.closest('[role="menuitem"]');
  if (item?.getAttribute('aria-disabled') === 'true') return;
  const link = item?.querySelector<HTMLAnchorElement>('a[href]');
  if (link) {
    domEvent.preventDefault();
    link.click();
  }
}
