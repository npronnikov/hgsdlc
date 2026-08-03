import { Suspense } from 'react';
import { HashRouter } from 'react-router-dom';
import { Spin } from 'antd';
import { AuthProvider } from '@shared/index';
import { ErrorBoundary } from './ErrorBoundary';
import { AppRoutes } from './routes';

/**
 * Корневой компонент приложения. Перенос frontend/src/App.jsx с заменой inline guard'ов
 * на декларативную таблицу в routes.tsx. Провайдеры сохранены дословно:
 * ErrorBoundary > AuthProvider > HashRouter (future-флаги включены как в v1).
 *
 * Suspense оборачивает AppRoutes, т.к. все страницы загружаются через React.lazy
 * (code-splitting Monaco/Mermaid/ReactFlow по чанкам страниц) — паритет с v1.
 */
export function App(): JSX.Element {
  return (
    <ErrorBoundary>
      <AuthProvider>
        <HashRouter future={{ v7_startTransition: true, v7_relativeSplatPath: true }}>
          <Suspense fallback={<div className="page-suspense-fallback"><Spin /></div>}>
            <AppRoutes />
          </Suspense>
        </HashRouter>
      </AuthProvider>
    </ErrorBoundary>
  );
}
