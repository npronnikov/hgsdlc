import { Suspense } from 'react';
import { createHashRouter, RouterProvider } from 'react-router-dom';
import { Spin } from 'antd';
import { AuthProvider } from '@shared/index';
import { ErrorBoundary } from './ErrorBoundary';
import { AppRoutes } from './routes';

// The hash router uses history.state.idx to undo and replay blocked navigation.
// Address-bar fragment changes create an entry without that index. Let the
// browser finish the native navigation before notifying the router of the entry.
let historyIndex: number = window.history.state?.idx ?? 0;
window.addEventListener('popstate', event => {
  if (event.state?.idx != null) {
    historyIndex = event.state.idx;
    return;
  }
  event.stopImmediatePropagation();
  const href = window.location.href;
  const state = { ...event.state, idx: historyIndex + 1 };
  window.setTimeout(() => {
    if (window.location.href !== href) return;
    window.history.replaceState(state, '', href);
    window.dispatchEvent(new PopStateEvent('popstate', { state }));
  });
});

const router = createHashRouter([{
  path: '*',
  element: <ErrorBoundary><AppRoutes /></ErrorBoundary>,
}], { future: { v7_relativeSplatPath: true } });
router.subscribe(() => { historyIndex = window.history.state?.idx ?? historyIndex; });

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
