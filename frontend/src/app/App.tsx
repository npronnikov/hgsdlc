import { Suspense } from 'react';
import { createHashRouter, RouterProvider } from 'react-router-dom';
import { Spin } from 'antd';
import { AuthProvider } from '@shared/index';
import { ErrorBoundary } from './ErrorBoundary';
import { AppRoutes } from './routes';

const router = createHashRouter([{
  path: '*',
  element: <ErrorBoundary><AppRoutes /></ErrorBoundary>,
}], { future: { v7_relativeSplatPath: true } });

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
