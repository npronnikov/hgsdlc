import React from 'react';
import { Button, Result } from 'antd';

// Корневой Error Boundary: ловит ошибки рендера в поддереве и показывает fallback
// вместо «белого экрана» всего SPA. Сбросить состояние можно перезагрузкой.
export default class ErrorBoundary extends React.Component {
  constructor(props) {
    super(props);
    this.state = { hasError: false, error: null };
  }

  static getDerivedStateFromError(error) {
    return { hasError: true, error };
  }

  componentDidCatch(error, info) {
    // Точка для будущего внешнего логгера; пока — консоль для диагностики.
    // eslint-disable-next-line no-console
    console.error('Unhandled UI error:', error, info?.componentStack);
  }

  handleReload = () => {
    window.location.reload();
  };

  render() {
    if (this.state.hasError) {
      return (
        <div style={{ minHeight: '100vh', display: 'grid', placeItems: 'center', padding: 24 }}>
          <Result
            status="error"
            title="Что-то пошло не так"
            subTitle={this.state.error?.message || 'Произошла непредвиденная ошибка интерфейса.'}
            extra={(
              <Button type="primary" onClick={this.handleReload}>
                Перезагрузить
              </Button>
            )}
          />
        </div>
      );
    }
    return this.props.children;
  }
}
