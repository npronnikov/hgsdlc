import { Suspense } from 'react';
import { createHashRouter, RouterProvider } from 'react-router-dom';
import { Spin } from 'antd';
import { AuthProvider } from '@shared/index';
import { ErrorBoundary } from './ErrorBoundary';
import { AppRoutes } from './routes';

// Native fragment changes omit the history index React Router needs for a blocked POP.
// A replacement has no previous editor entry to go back to. Restore it in place
// and let the router perform the requested REPLACE after confirmation.
function readHistoryEntry() {
  const navigation = (window as Window & {
    navigation?: { currentEntry?: { key: string } };
  }).navigation;
  return {
    href: window.location.href,
    state: window.history.state,
    key: navigation?.currentEntry?.key,
    length: window.history.length,
  };
}

let currentEntry = readHistoryEntry();
window.addEventListener('popstate', event => {
  if (event.state?.idx != null) {
    currentEntry = readHistoryEntry();
    return;
  }
  event.stopImmediatePropagation();
  const previous = currentEntry;
  const nativeEntry = readHistoryEntry();
  // The Navigation API keeps the entry key on replace, even with forward history.
  const replaced = nativeEntry.key !== undefined
    ? nativeEntry.key === previous.key
    : nativeEntry.length === previous.length;
  window.setTimeout(() => {
    if (window.location.href !== nativeEntry.href) return;
    if (replaced) {
      const destination = window.location.hash.slice(1);
      window.history.replaceState(previous.state, '', previous.href);
      void router.navigate(destination.startsWith('/') ? destination : '/' + destination, { replace: true });
      return;
    }
    const state = { ...event.state, idx: (previous.state?.idx ?? 0) + 1 };
    window.history.replaceState(state, '', nativeEntry.href);
    window.dispatchEvent(new PopStateEvent('popstate', { state }));
  });
});

const router = createHashRouter([{
  path: '*',
  element: <ErrorBoundary><AppRoutes /></ErrorBoundary>,
}], { future: { v7_relativeSplatPath: true } });
currentEntry = readHistoryEntry();
router.subscribe(() => {
  if (window.history.state?.idx != null) currentEntry = readHistoryEntry();
});

export function App(): JSX.Element {
  return (
    <ErrorBoundary>
      <AuthProvider>
        <Suspense fallback={<div className="page-suspense-fallback"><Spin /></div>}>
          <RouterProvider router={router} future={{ v7_startTransition: true }} />
        </Suspense>
      </AuthProvider>
    </ErrorBoundary>
  );
}
