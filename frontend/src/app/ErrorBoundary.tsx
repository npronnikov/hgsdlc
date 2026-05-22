import { Component, type ErrorInfo, type ReactNode } from 'react';
import { Button, Result } from 'antd';
import { i18n } from '@shared/index';

/**
 * Перенос frontend/src/components/ErrorBoundary.jsx: корневой error boundary.
 * Ловит ошибки рендера, показывает fallback вместо белого экрана, сброс = reload.
 */

interface Props {
  children: ReactNode;
}

interface State {
  hasError: boolean;
  error: Error | null;
}

export class ErrorBoundary extends Component<Props, State> {
  override state: State = { hasError: false, error: null };

  static getDerivedStateFromError(error: Error): State {
    return { hasError: true, error };
  }

  override componentDidCatch(error: Error, info: ErrorInfo): void {
    // Точка для будущего внешнего логгера; пока — консоль для диагностики.
    console.error('Unhandled UI error:', error, info?.componentStack);
  }

  handleReload = (): void => {
    window.location.reload();
  };

  override render(): ReactNode {
    if (this.state.hasError) {
      return (
        <div style={{ minHeight: '100vh', display: 'grid', placeItems: 'center', padding: 24 }}>
          <Result
            status="error"
            title={i18n.t('errors.boundaryTitle')}
            subTitle={this.state.error?.message || i18n.t('errors.boundaryBody')}
            extra={(
              <Button type="primary" onClick={this.handleReload}>
                {i18n.t('errors.reload')}
              </Button>
            )}
          />
        </div>
      );
    }
    return this.props.children;
  }
}
